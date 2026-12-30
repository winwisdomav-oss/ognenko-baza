package ru.ognenko.pbase

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

class UpdateManager(
    private val context: Context,
    private val store: LocalVaultStore
) {
    companion object {
        const val GITHUB_OWNER = "winwisdomav-oss"
        const val GITHUB_REPO = "ognenko-baza"
        const val GITHUB_LATEST_URL = "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
    }

    fun getCurrentVersion(): JSONObject {
        return JSONObject()
            .put("versionName", BuildConfig.VERSION_NAME)
            .put("versionCode", BuildConfig.VERSION_CODE)
            .put("repo", "$GITHUB_OWNER/$GITHUB_REPO")
    }

    fun checkForUpdate(): JSONObject {
        val current = BuildConfig.VERSION_NAME
        // 1. Try GitHub Releases API (public, works anywhere over internet)
        val gh = fetchGithubLatest(current)
        if (gh != null) return gh

        // 2. Fallback to paired PC server (/api/mobile/version) over Wi-Fi / VPN
        val pc = fetchPcLatest(current)
        if (pc != null) return pc

        return JSONObject()
            .put("ok", false)
            .put("current_version", current)
            .put("has_update", false)
            .put("error", "Нет связи с GitHub и ПК")
    }

    private fun fetchGithubLatest(current: String): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(GITHUB_LATEST_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 10000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "OgnenkoBaza/$current")
            }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "").trim().removePrefix("v").removePrefix("V")
            if (tag.isEmpty()) return null

            var apkUrl = ""
            var apkSize = 0L
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = a.optString("browser_download_url", "")
                        apkSize = a.optLong("size", 0L)
                        if (name.equals("OgnenkoBaza.apk", ignoreCase = true)) break
                    }
                }
            }
            if (apkUrl.isEmpty()) return null

            val hasUpdate = compareSemver(tag, current) > 0
            JSONObject()
                .put("ok", true)
                .put("source", "github")
                .put("current_version", current)
                .put("latest_version", tag)
                .put("has_update", hasUpdate)
                .put("download_url", apkUrl)
                .put("size", apkSize)
                .put("notes", json.optString("body", "").take(600))
                .put("html_url", json.optString("html_url", ""))
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun fetchPcLatest(current: String): JSONObject? {
        val base = store.serverUrl.trimEnd('/')
        if (base.isEmpty()) return null
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("$base/api/mobile/version").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 8000
                setRequestProperty("User-Agent", "OgnenkoBaza/$current")
            }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)
            val latest = json.optString("version", "").trim().removePrefix("v").removePrefix("V")
            if (latest.isEmpty()) return null
            val apkUrl = "$base/api/mobile/apk"
            val hasUpdate = compareSemver(latest, current) > 0
            JSONObject()
                .put("ok", true)
                .put("source", "pc")
                .put("current_version", current)
                .put("latest_version", latest)
                .put("has_update", hasUpdate)
                .put("download_url", apkUrl)
                .put("size", json.optLong("apk_size", 0L))
                .put("notes", json.optString("notes", "Обновление с локального ПК"))
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    fun downloadAndInstall(
        downloadUrl: String,
        onProgress: (percent: Int) -> Unit
    ): Pair<Boolean, String?> {
        var conn: HttpURLConnection? = null
        return try {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val outFile = File(dir, "OgnenkoBaza-update.apk")
            if (outFile.exists()) outFile.delete()

            conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 12000
                readTimeout = 60000
                setRequestProperty("User-Agent", "OgnenkoBaza/${BuildConfig.VERSION_NAME}")
            }
            if (conn.responseCode !in 200..299) {
                return Pair(false, "HTTP ${conn.responseCode}")
            }

            val total = conn.contentLengthLong
            var downloaded = 0L
            var lastPct = -1
            BufferedInputStream(conn.inputStream).use { input ->
                FileOutputStream(outFile).use { output ->
                    val buf = ByteArray(32768)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        downloaded += n
                        if (total > 0) {
                            val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
            onProgress(100)

            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            Pair(true, null)
        } catch (e: Exception) {
            Pair(false, e.message ?: "Ошибка загрузки обновления")
        } finally {
            conn?.disconnect()
        }
    }

    private fun compareSemver(a: String, b: String): Int {
        val pa = a.split(".").map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val pb = b.split(".").map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val maxLen = maxOf(pa.size, pb.size)
        for (i in 0 until maxLen) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }
}
