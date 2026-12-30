package ru.ognenko.pbase

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean

class SyncManager(private val store: LocalVaultStore) {

    private val syncing = AtomicBoolean(false)
    private val gdrive = GoogleDriveSyncManager(store)

    data class HttpResult(
        val code: Int,
        val body: ByteArray,
        val headers: Map<String, String>
    ) {
        val text: String get() = body.toString(Charsets.UTF_8)
        val ok: Boolean get() = code in 200..299
    }

    private fun buildUrl(path: String): String {
        val base = store.serverUrl.trimEnd('/')
        return if (path.startsWith("/")) "$base$path" else "$base/$path"
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun request(
        method: String,
        path: String,
        jsonBody: JSONObject? = null,
        useAuth: Boolean = true,
        connectTimeoutMs: Int = 8000,
        readTimeoutMs: Int = 25000
    ): HttpResult {
        val url = URL(buildUrl(path))
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            doInput = true
            setRequestProperty("Accept", "application/json, */*")
            if (useAuth && store.authToken.isNotEmpty()) {
                setRequestProperty("Authorization", "Bearer ${store.authToken}")
                setRequestProperty("X-Ognenko-Token", store.authToken)
            }
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (jsonBody != null) {
                val bytes = jsonBody.toString().toByteArray(Charsets.UTF_8)
                conn.outputStream.use { it.write(bytes) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val data = stream?.use { it.readBytes() } ?: ByteArray(0)
            val hdrs = mutableMapOf<String, String>()
            conn.headerFields.forEach { (k, v) ->
                if (k != null && !v.isNullOrEmpty()) hdrs[k.lowercase()] = v.first()
            }
            return HttpResult(code, data, hdrs)
        } finally {
            conn.disconnect()
        }
    }

    // ---- Pairing ----

    fun pair(serverUrl: String, code: String, deviceName: String): JSONObject {
        val cleanUrl = serverUrl.trim().trimEnd('/').let {
            if (it.startsWith("http://") || it.startsWith("https://")) it else "http://$it"
        }
        store.serverUrl = cleanUrl
        if (deviceName.isNotBlank()) store.deviceName = deviceName

        return try {
            val payload = JSONObject().apply {
                put("code", code.trim())
                put("device_name", store.deviceName)
                put("device", store.deviceName)
                put("platform", "android")
            }
            val res = request("POST", "/api/sync/pair", payload, useAuth = false)
            if (!res.ok) {
                val err = runCatching { JSONObject(res.text).optString("error", "Код не подошёл (${res.code})") }
                    .getOrDefault("Ошибка подключения (${res.code})")
                store.appendSyncLog("error", "Привязка не удалась: $err")
                JSONObject().put("ok", false).put("error", err)
            } else {
                val obj = JSONObject(res.text)
                val token = obj.optString("token", obj.optString("bearer_token", ""))
                if (token.isEmpty()) {
                    JSONObject().put("ok", false).put("error", "Сервер не вернул токен доступа")
                } else {
                    store.authToken = token
                    val gd = obj.optJSONObject("gdrive")
                    var gdOk = false
                    if (gd != null && gd.optBoolean("ok", false)) {
                        store.saveGDriveConfig(gd)
                        store.syncMode = "gdrive"
                        gdOk = true
                    }
                    store.appendSyncLog("ok", if (gdOk) "Привязано к ПК и Google Диску" else "Устройство привязано к $cleanUrl")
                    JSONObject().apply {
                        put("ok", true)
                        put("serverUrl", cleanUrl)
                        put("deviceName", store.deviceName)
                        put("gdriveConfigured", gdOk)
                    }
                }
            }
        } catch (e: Exception) {
            val msg = "Нет связи с ПК: ${e.message ?: "проверьте Wi-Fi или VPN"}"
            store.appendSyncLog("error", msg)
            JSONObject().put("ok", false).put("error", msg)
        }
    }

    fun pullGDriveConfigFromPc(): JSONObject {
        if (store.serverUrl.isEmpty() || store.authToken.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Сначала подключитесь к ПК по Wi-Fi")
        }
        return try {
            val res = request("GET", "/api/sync/gdrive/config")
            if (!res.ok) return JSONObject().put("ok", false).put("error", "Ошибка ПК (${res.code})")
            val obj = JSONObject(res.text)
            if (obj.optBoolean("ok", false)) {
                store.saveGDriveConfig(obj)
                store.syncMode = "gdrive"
                store.appendSyncLog("ok", "Конфигурация Google Диска получена с ПК")
                JSONObject().put("ok", true).put("gdriveConfigured", true)
            } else {
                JSONObject().put("ok", false).put("error", obj.optString("error", "Google Диск не настроен на ПК"))
            }
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", "Нет связи с ПК: ${e.message ?: ""}")
        }
    }

    // ---- Full / Fast 3-Way Sync (modeled on zwork-sync) ----

    fun syncVault(
        vault: String,
        allowBulkDelete: Boolean = false,
        onProgress: (phase: String, done: Int, total: Int) -> Unit = { _, _, _ -> }
    ): JSONObject {
        if (store.syncMode == "gdrive" && store.hasGDriveConfig()) {
            if (!syncing.compareAndSet(false, true)) {
                return JSONObject().put("ok", false).put("error", "Синхронизация уже выполняется")
            }
            return try {
                gdrive.syncVault(vault, onProgress)
            } finally {
                syncing.set(false)
            }
        }
        if (store.serverUrl.isEmpty() || store.authToken.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Сначала подключите ПК во вкладке «Синхронизация»")
        }
        if (!syncing.compareAndSet(false, true)) {
            return JSONObject().put("ok", false).put("error", "Синхронизация уже выполняется")
        }

        val stats = JSONObject().apply {
            put("uploaded", 0)
            put("downloaded", 0)
            put("deleted", 0)
            put("conflicts", 0)
            put("inboxSent", 0)
        }

        try {
            onProgress("Отправка локальных изменений...", 0, 1)
            // 1. Flush outbox (Quick Capture photos/audio/notes & edited files)
            flushOutbox(vault, stats)

            // 2. Fetch server manifest
            onProgress("Проверка списка файлов...", 0, 1)
            val manRes = request("GET", "/api/sync/manifest?vault=${enc(vault)}")
            if (!manRes.ok) {
                val err = if (manRes.code == 401 || manRes.code == 403) {
                    "Требуется повторная привязка к ПК"
                } else {
                    "Ошибка манифеста (${manRes.code})"
                }
                store.appendSyncLog("error", err)
                return JSONObject().put("ok", false).put("error", err)
            }
            val manifest = JSONObject(manRes.text)
            store.saveCachedManifest(vault, manifest)

            // 3. Compute 3-way diff
            val localFiles = store.scanLocalFiles(vault)
            val prevState = store.loadSyncState(vault)
            val diffPayload = JSONObject().apply {
                put("vault", vault)
                put("client_files", localFiles)
                put("prev_files", prevState)
            }
            val diffRes = request("POST", "/api/sync/diff", diffPayload)
            val toDownload = mutableListOf<String>()
            val toUpload = mutableListOf<String>()
            val toDeleteLocal = mutableListOf<String>()
            val serverConflicts = mutableListOf<String>()
            var bulkGuard = false

            if (diffRes.ok) {
                val d = JSONObject(diffRes.text)
                bulkGuard = d.optBoolean("bulk_guard_triggered", false)
                d.optJSONArray("download")?.let { arr ->
                    for (i in 0 until arr.length()) toDownload.add(arr.getString(i))
                }
                d.optJSONArray("upload")?.let { arr ->
                    for (i in 0 until arr.length()) toUpload.add(arr.getString(i))
                }
                d.optJSONArray("delete_local")?.let { arr ->
                    for (i in 0 until arr.length()) toDeleteLocal.add(arr.getString(i))
                }
                d.optJSONArray("conflicts")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val c = arr.optJSONObject(i)
                        if (c != null) serverConflicts.add(c.optString("path"))
                    }
                }
            } else {
                // Fallback local diff against manifest if /api/sync/diff unavailable
                val serverFiles = manifest.optJSONObject("files") ?: JSONObject()
                val keys = serverFiles.keys()
                while (keys.hasNext()) {
                    val p = keys.next()
                    val sm = serverFiles.optJSONObject(p) ?: continue
                    if (sm.optBoolean("heavy", false)) continue
                    val lm = localFiles.optJSONObject(p)
                    if (lm == null || lm.optString("sha256") != sm.optString("sha256")) {
                        toDownload.add(p)
                    }
                }
            }

            if (bulkGuard && !allowBulkDelete) {
                val msg = "Защита от массового удаления: требуется подтверждение (${toDeleteLocal.size} файлов)"
                store.appendSyncLog("warn", msg)
                return JSONObject().apply {
                    put("ok", false)
                    put("bulk_guard_triggered", true)
                    put("delete_count", toDeleteLocal.size)
                    put("error", msg)
                }
            }

            // 4. Download light files
            val totalOps = toDownload.size + toUpload.size + serverConflicts.size
            var doneOps = 0
            val newState = store.loadSyncState(vault)

            for (path in toDownload) {
                doneOps++
                onProgress("↓ $doneOps/$totalOps", doneOps, maxOf(1, totalOps))
                val fileRes = request("GET", "/api/sync/file?vault=${enc(vault)}&path=${enc(path)}")
                if (fileRes.ok) {
                    val mtimeSec = fileRes.headers["x-file-mtime"]?.toDoubleOrNull() ?: 0.0
                    val meta = store.writeLocalBytes(
                        vault,
                        path,
                        fileRes.body,
                        if (mtimeSec > 0) (mtimeSec * 1000).toLong() else null
                    )
                    newState.put(path, meta)
                    stats.put("downloaded", stats.getInt("downloaded") + 1)
                }
            }

            // 5. Upload locally changed files (including conflicts which server saves as .sync-conflict-*)
            for (path in (toUpload + serverConflicts).distinct()) {
                doneOps++
                onProgress("↑ $doneOps/$totalOps", doneOps, maxOf(1, totalOps))
                val f = store.resolveLocalFile(vault, path)
                if (!f.exists() || !f.isFile) continue
                val baseSha = prevState.optJSONObject(path)?.optString("sha256", "") ?: ""
                val isText = path.endsWith(".md", true) || path.endsWith(".jsonl", true) ||
                        path.endsWith(".json", true) || path.endsWith(".txt", true)
                val pushBody = JSONObject().apply {
                    put("vault", vault)
                    put("device", store.deviceName)
                    put("path", path)
                    put("base_sha256", baseSha)
                    if (isText) {
                        put("encoding", "utf-8")
                        put("content", f.readText(Charsets.UTF_8))
                    } else {
                        put("encoding", "base64")
                        put("content", store.encodeFileBase64(f))
                    }
                }
                val pRes = request("POST", "/api/sync/push", pushBody)
                if (pRes.ok) {
                    val pr = JSONObject(pRes.text)
                    val st = pr.optString("status")
                    if (st == "conflict") {
                        stats.put("conflicts", stats.getInt("conflicts") + 1)
                        store.appendSyncLog("warn", "Конфликт сохранён отдельно: ${pr.optString("conflict_path", path)}")
                    } else {
                        stats.put("uploaded", stats.getInt("uploaded") + 1)
                        newState.put(path, JSONObject().apply {
                            put("size", f.length())
                            put("mtime", pr.optDouble("mtime", f.lastModified() / 1000.0))
                            put("sha256", pr.optString("sha256", store.sha256File(f)))
                        })
                    }
                }
            }

            // 6. Apply safe local deletions
            for (path in toDeleteLocal) {
                if (store.deleteLocalFile(vault, path)) {
                    newState.remove(path)
                    stats.put("deleted", stats.getInt("deleted") + 1)
                }
            }

            store.saveSyncState(vault, newState)

            // 7. Refresh compact mobile bundle for instant offline UI
            onProgress("Обновление сводки...", totalOps, maxOf(1, totalOps))
            val bundleRes = request("GET", "/api/mobile/bundle?vault=${enc(vault)}")
            if (bundleRes.ok) {
                val bundleJson = JSONObject(bundleRes.text)
                store.saveCachedBundle(vault, bundleJson)
            }

            val now = System.currentTimeMillis()
            store.setLastSyncTs(vault, now)

            val summary = "Синхронизация ($vault): ↓${stats.getInt("downloaded")} ↑${stats.getInt("uploaded")} 📥${stats.getInt("inboxSent")}" +
                    if (stats.getInt("conflicts") > 0) " ⚠${stats.getInt("conflicts")}" else ""
            store.appendSyncLog("ok", summary)

            return JSONObject().apply {
                put("ok", true)
                put("vault", vault)
                put("ts", now)
                put("stats", stats)
                put("summary", summary)
            }
        } catch (e: Exception) {
            val msg = "Ошибка сети: ${e.message ?: "нет соединения"}"
            store.appendSyncLog("error", msg)
            return JSONObject().put("ok", false).put("error", msg)
        } finally {
            syncing.set(false)
        }
    }

    private fun flushOutbox(vault: String, stats: JSONObject) {
        val outbox = store.loadOutbox(vault)
        if (outbox.length() == 0) return
        val remaining = JSONArray()
        val state = store.loadSyncState(vault)

        for (i in 0 until outbox.length()) {
            val item = outbox.optJSONObject(i) ?: continue
            val type = item.optString("type")
            try {
                if (type == "inbox") {
                    val localPath = item.optString("local_path")
                    val f = store.resolveLocalFile(vault, localPath)
                    if (!f.exists()) continue
                    val isText = localPath.endsWith(".md", true) || localPath.endsWith(".txt", true)
                    val payload = JSONObject().apply {
                        put("vault", vault)
                        put("device", store.deviceName)
                        put("inbox", true)
                        put("filename", item.optString("filename", f.name))
                        put("caption", item.optString("caption", ""))
                        if (isText) {
                            put("encoding", "utf-8")
                            put("content", f.readText(Charsets.UTF_8))
                        } else {
                            put("encoding", "base64")
                            put("content", store.encodeFileBase64(f))
                        }
                    }
                    val res = request("POST", "/api/sync/push", payload)
                    if (res.ok) {
                        stats.put("inboxSent", stats.getInt("inboxSent") + 1)
                    } else {
                        remaining.put(item)
                    }
                } else if (type == "edit") {
                    val relPath = item.optString("path")
                    val f = store.resolveLocalFile(vault, relPath)
                    if (!f.exists()) continue
                    val payload = JSONObject().apply {
                        put("vault", vault)
                        put("device", store.deviceName)
                        put("path", relPath)
                        put("base_sha256", item.optString("base_sha256", ""))
                        put("encoding", "utf-8")
                        put("content", f.readText(Charsets.UTF_8))
                    }
                    val res = request("POST", "/api/sync/push", payload)
                    if (res.ok) {
                        val pr = JSONObject(res.text)
                        if (pr.optString("status") == "conflict") {
                            stats.put("conflicts", stats.getInt("conflicts") + 1)
                            store.appendSyncLog("warn", "Конфликт правки: ${pr.optString("conflict_path", relPath)}")
                        } else {
                            stats.put("uploaded", stats.getInt("uploaded") + 1)
                            state.put(relPath, JSONObject().apply {
                                put("size", f.length())
                                put("mtime", pr.optDouble("mtime", f.lastModified() / 1000.0))
                                put("sha256", pr.optString("sha256", store.sha256File(f)))
                            })
                        }
                    } else {
                        remaining.put(item)
                    }
                } else if (type == "task_action") {
                    val actionEndpoint = item.optString("endpoint", "/api/sync/push")
                    val body = item.optJSONObject("payload") ?: continue
                    val res = request("POST", actionEndpoint, body)
                    if (res.ok) {
                        stats.put("uploaded", stats.getInt("uploaded") + 1)
                    } else {
                        remaining.put(item)
                    }
                }
            } catch (_: Exception) {
                remaining.put(item)
            }
        }
        store.saveSyncState(vault, state)
        store.saveOutbox(vault, remaining)
    }

    // ---- On-Demand Heavy File Download (/api/blob) ----

    fun downloadBlobToCache(vault: String, relPath: String): Pair<File?, String?> {
        if (store.syncMode == "gdrive" && store.hasGDriveConfig()) {
            val (f, err) = gdrive.downloadHeavyBlob(vault, relPath)
            if (f != null) return Pair(f, null)
            // Fallback to PC if reachable
            if (store.serverUrl.isEmpty() || store.authToken.isEmpty()) {
                return Pair(null, err)
            }
        }
        if (store.serverUrl.isEmpty() || store.authToken.isEmpty()) {
            return Pair(null, "Подключитесь к ПК или Google Диску для открытия тяжёлых файлов")
        }
        val safeName = relPath.substringAfterLast('/').replace(Regex("[^a-zA-Z0-9а-яА-ЯёЁ._ -]"), "_")
        val keyHash = store.sha256("$vault:$relPath".toByteArray()).take(12)
        val outFile = File(store.blobCacheDir, "${keyHash}_$safeName")

        return try {
            val url = URL(buildUrl("/api/blob?vault=${enc(vault)}&path=${enc(relPath)}"))
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10000
                readTimeout = 45000
                setRequestProperty("Authorization", "Bearer ${store.authToken}")
                setRequestProperty("X-Ognenko-Token", store.authToken)
            }
            try {
                if (conn.responseCode !in 200..299) {
                    return Pair(null, "Не удалось скачать файл (${conn.responseCode})")
                }
                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(outFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val r = input.read(buf)
                            if (r == -1) break
                            output.write(buf, 0, r)
                        }
                    }
                }
                store.trimBlobCache()
                Pair(outFile, null)
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            if (outFile.exists() && outFile.length() > 0) {
                Pair(outFile, null) // Use cached version if offline
            } else {
                Pair(null, "Нет связи с ПК: ${e.message ?: "ошибка загрузки"}")
            }
        }
    }
}
