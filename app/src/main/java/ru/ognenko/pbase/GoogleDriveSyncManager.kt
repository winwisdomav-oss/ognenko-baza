package ru.ognenko.pbase

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class GoogleDriveSyncManager(private val store: LocalVaultStore) {

    companion object {
        private const val TOKEN_URL = "https://oauth2.googleapis.com/token"
        private const val DRIVE_API = "https://www.googleapis.com/drive/v3/files"
        private const val DRIVE_UPLOAD = "https://www.googleapis.com/upload/drive/v3/files"
        private const val MANIFEST_NAME = "_ognenko_sync_manifest.json"
        private const val BUNDLE_NAME = "_ognenko_mobile_bundle.json"
    }

    @Volatile private var accessToken: String = ""
    @Volatile private var accessTokenExpiresAt: Long = 0L

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun getAccessToken(forceRefresh: Boolean = false): String {
        val now = System.currentTimeMillis()
        if (!forceRefresh && accessToken.isNotEmpty() && now < accessTokenExpiresAt - 60_000L) {
            return accessToken
        }
        val cfg = store.getGDriveConfig()
            ?: throw IllegalStateException("Google Диск не настроен — подключитесь к ПК 1 раз")
        val cid = cfg.optString("client_id", "")
        val csec = cfg.optString("client_secret", "")
        val rtok = cfg.optString("refresh_token", "")
        if (cid.isEmpty() || csec.isEmpty() || rtok.isEmpty()) {
            throw IllegalStateException("Неполная конфигурация Google Диска")
        }

        val form = "client_id=${enc(cid)}&client_secret=${enc(csec)}&refresh_token=${enc(rtok)}&grant_type=refresh_token"
        val conn = (URL(TOKEN_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10000
            readTimeout = 15000
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        try {
            conn.outputStream.use { it.write(form.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                throw IllegalStateException("Ошибка авторизации Google Диска ($code)")
            }
            val obj = JSONObject(body)
            val tok = obj.optString("access_token", "")
            if (tok.isEmpty()) throw IllegalStateException("Пустой токен Google Диска")
            accessToken = tok
            accessTokenExpiresAt = now + obj.optLong("expires_in", 3500L) * 1000L
            return tok
        } finally {
            conn.disconnect()
        }
    }

    private fun driveRequest(
        method: String,
        url: String,
        body: ByteArray? = null,
        contentType: String? = null,
        retryAuth: Boolean = true
    ): ByteArray {
        val tok = getAccessToken(forceRefresh = !retryAuth)
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 12000
            readTimeout = 45000
            doInput = true
            setRequestProperty("Authorization", "Bearer $tok")
            if (contentType != null) setRequestProperty("Content-Type", contentType)
            if (body != null) doOutput = true
        }
        try {
            if (body != null) {
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            if (code == 401 && retryAuth) {
                conn.disconnect()
                return driveRequest(method, url, body, contentType, retryAuth = false)
            }
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val data = stream?.use { it.readBytes() } ?: ByteArray(0)
            if (code !in 200..299) {
                throw IllegalStateException("Google Drive HTTP $code")
            }
            return data
        } finally {
            conn.disconnect()
        }
    }

    private fun findFileId(name: String, parentId: String): String {
        val safeName = name.replace("'", "\\'")
        val q = "name = '$safeName' and '$parentId' in parents and trashed = false"
        val raw = driveRequest("GET", "$DRIVE_API?q=${enc(q)}&fields=files(id,name)&pageSize=5")
        val arr = JSONObject(raw.toString(Charsets.UTF_8)).optJSONArray("files") ?: return ""
        return if (arr.length() > 0) arr.getJSONObject(0).optString("id", "") else ""
    }

    private fun uploadBytes(
        name: String,
        parentId: String,
        content: ByteArray,
        mime: String,
        existingFileId: String = ""
    ): String {
        if (existingFileId.isNotEmpty()) {
            val raw = driveRequest(
                "PATCH",
                "$DRIVE_UPLOAD/${enc(existingFileId)}?uploadType=media&fields=id",
                content,
                mime
            )
            return JSONObject(raw.toString(Charsets.UTF_8)).optString("id", existingFileId)
        }
        val boundary = "ognenko_${UUID.randomUUID().toString().replace("-", "")}"
        val meta = JSONObject().put("name", name).put("parents", JSONArray().put(parentId)).toString()
        val head = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n--$boundary\r\nContent-Type: $mime\r\n\r\n"
        val tail = "\r\n--$boundary--\r\n"
        val headBytes = head.toByteArray(Charsets.UTF_8)
        val tailBytes = tail.toByteArray(Charsets.UTF_8)
        val payload = ByteArray(headBytes.size + content.size + tailBytes.size)
        System.arraycopy(headBytes, 0, payload, 0, headBytes.size)
        System.arraycopy(content, 0, payload, headBytes.size, content.size)
        System.arraycopy(tailBytes, 0, payload, headBytes.size + content.size, tailBytes.size)
        val raw = driveRequest(
            "POST",
            "$DRIVE_UPLOAD?uploadType=multipart&fields=id",
            payload,
            "multipart/related; boundary=$boundary"
        )
        return JSONObject(raw.toString(Charsets.UTF_8)).optString("id", "")
    }

    private fun flatDriveName(relPath: String): String {
        val md = MessageDigest.getInstance("SHA-1")
        val h = md.digest(relPath.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(10)
        val base = relPath.substringAfterLast('/').replace(Regex("[^a-zA-Z0-9а-яА-ЯёЁ._ -]"), "_").take(80)
        return "${h}__$base"
    }

    private fun guessMime(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "md", "txt" -> "text/markdown"
        "json", "jsonl" -> "application/json"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "m4a" -> "audio/mp4"
        "pdf" -> "application/pdf"
        else -> "application/octet-stream"
    }

    fun syncVault(
        vault: String,
        onProgress: (phase: String, done: Int, total: Int) -> Unit = { _, _, _ -> }
    ): JSONObject {
        val cfg = store.getGDriveConfig()
            ?: return JSONObject().put("ok", false).put("error", "Google Диск не подключён")
        val vaultsObj = cfg.optJSONObject("vaults") ?: JSONObject()
        val vCfg = vaultsObj.optJSONObject(vault)
            ?: return JSONObject().put("ok", false).put("error", "Папка базы на Google Диске не настроена")

        val folderId = vCfg.optString("folder_id", "")
        if (folderId.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Не указан folder_id на Google Диске")
        }

        var downloaded = 0
        var uploaded = 0
        var inboxSent = 0

        return try {
            onProgress("☁️ Подключение к Google Диску...", 0, 1)
            var manifestId = vCfg.optString("manifest_file_id", "")
            if (manifestId.isEmpty()) {
                manifestId = findFileId(MANIFEST_NAME, folderId)
            }
            if (manifestId.isEmpty()) {
                return JSONObject().put("ok", false).put("error", "Манифест на Google Диске ещё не создан — нажмите «Синхр.» на ПК")
            }

            // 1. Download remote manifest
            onProgress("☁️ Чтение манифеста...", 0, 1)
            val mRaw = driveRequest("GET", "$DRIVE_API/${enc(manifestId)}?alt=media")
            val manifest = JSONObject(mRaw.toString(Charsets.UTF_8))
            val remoteFiles = manifest.optJSONObject("files") ?: JSONObject()
            val filesFolderId = manifest.optString("files_folder_id", vCfg.optString("files_folder_id", ""))
            var bundleId = manifest.optString("bundle_file_id", vCfg.optString("bundle_file_id", ""))
            if (bundleId.isEmpty()) bundleId = findFileId(BUNDLE_NAME, folderId)

            // 2. Push local outbox (Inbox captures & edited notes) directly to Google Drive!
            val outbox = store.loadOutbox(vault)
            var manifestDirty = false
            if (outbox.length() > 0 && filesFolderId.isNotEmpty()) {
                onProgress("☁️ Отправка на Google Диск...", 0, outbox.length())
                val remaining = JSONArray()
                val devSafe = store.deviceName.replace(Regex("[^a-zA-Z0-9_-]"), "").ifEmpty { "android" }.take(16)
                val tsFmt = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US)

                for (i in 0 until outbox.length()) {
                    val item = outbox.optJSONObject(i) ?: continue
                    val type = item.optString("type", "")
                    try {
                        if (type == "inbox") {
                            val localRel = item.optString("local_path", "")
                            val localFile = if (localRel.isNotEmpty()) {
                                store.resolveLocalFile(vault, localRel)
                            } else {
                                File(item.optString("localFile", ""))
                            }
                            if (!localFile.exists()) continue
                            val origName = item.optString("filename", localFile.name)
                            val safeName = origName.replace(Regex("[^a-zA-Z0-9а-яА-ЯёЁ._ -]"), "_")
                            val relPath = if (localRel.isNotEmpty()) localRel else "00_Входящие/${tsFmt.format(Date())}_${devSafe}_$safeName"
                            val bytes = localFile.readBytes()
                            val fid = uploadBytes(flatDriveName(relPath), filesFolderId, bytes, guessMime(relPath))
                            remoteFiles.put(relPath, JSONObject().apply {
                                put("fileId", fid)
                                put("sha256", store.sha256(bytes))
                                put("size", bytes.size)
                                put("mtime", System.currentTimeMillis() / 1000.0)
                                put("heavy", false)
                                put("mime", guessMime(relPath))
                            })
                            val caption = item.optString("caption", "").trim()
                            if (caption.isNotEmpty() && !relPath.endsWith(".md")) {
                                val capRel = relPath.substringBeforeLast('.') + ".md"
                                val capMd = "# Входящее (${origName})\n\n$caption\n\nФайл: `$origName`\n".toByteArray(Charsets.UTF_8)
                                val cfid = uploadBytes(flatDriveName(capRel), filesFolderId, capMd, "text/markdown")
                                remoteFiles.put(capRel, JSONObject().apply {
                                    put("fileId", cfid)
                                    put("sha256", store.sha256(capMd))
                                    put("size", capMd.size)
                                    put("mtime", System.currentTimeMillis() / 1000.0)
                                    put("heavy", false)
                                    put("mime", "text/markdown")
                                })
                            }
                            localFile.delete()
                            inboxSent++
                            uploaded++
                            manifestDirty = true
                        } else if (type == "file") {
                            val relPath = item.optString("path", "")
                            val f = store.resolveLocalFile(vault, relPath)
                            if (!f.exists()) continue
                            val bytes = f.readBytes()
                            val existingId = remoteFiles.optJSONObject(relPath)?.optString("fileId", "") ?: ""
                            val fid = uploadBytes(flatDriveName(relPath), filesFolderId, bytes, guessMime(relPath), existingId)
                            remoteFiles.put(relPath, JSONObject().apply {
                                put("fileId", fid)
                                put("sha256", store.sha256(bytes))
                                put("size", bytes.size)
                                put("mtime", System.currentTimeMillis() / 1000.0)
                                put("heavy", false)
                                put("mime", guessMime(relPath))
                            })
                            uploaded++
                            manifestDirty = true
                        } else if (type == "delete") {
                            val relPath = item.optString("path", "").replace('\\', '/').trim().trimStart('/')
                            if (relPath.isNotEmpty()) {
                                val existingId = remoteFiles.optJSONObject(relPath)?.optString("fileId", "") ?: ""
                                if (existingId.isNotEmpty()) {
                                    runCatching {
                                        driveRequest(
                                            "PATCH",
                                            "$DRIVE_API/${enc(existingId)}",
                                            """{"trashed":true}""".toByteArray(Charsets.UTF_8),
                                            "application/json"
                                        )
                                    }
                                }
                                remoteFiles.remove(relPath)
                                uploaded++
                                manifestDirty = true
                            }
                        } else {
                            remaining.put(item)
                        }
                    } catch (_: Exception) {
                        remaining.put(item)
                    }
                }
                store.saveOutbox(vault, remaining)

                if (manifestDirty) {
                    manifest.put("files", remoteFiles)
                    manifest.put("updated_ts", System.currentTimeMillis() / 1000.0)
                    manifest.put("updated_by", store.deviceName)
                    uploadBytes(
                        MANIFEST_NAME,
                        folderId,
                        manifest.toString().toByteArray(Charsets.UTF_8),
                        "application/json",
                        manifestId
                    )
                }
            }

            // 3. Save manifest locally (so UI sees all files & heavy fileIds)
            store.saveCachedManifest(vault, manifest)

            // 4. Download light files that are missing or changed locally
            val toDownload = mutableListOf<Pair<String, JSONObject>>()
            val keys = remoteFiles.keys()
            while (keys.hasNext()) {
                val rel = keys.next()
                val meta = remoteFiles.optJSONObject(rel) ?: continue
                if (meta.optBoolean("heavy", false)) continue
                val fid = meta.optString("fileId", "")
                if (fid.isEmpty()) continue
                val remSha = meta.optString("sha256", "")
                val localFile = store.resolveLocalFile(vault, rel)
                if (!localFile.exists() || store.sha256File(localFile) != remSha) {
                    toDownload.add(Pair(rel, meta))
                }
            }

            val totalDl = toDownload.size
            for ((idx, pair) in toDownload.withIndex()) {
                val (rel, meta) = pair
                onProgress("☁️ Загрузка заметок (${idx + 1}/$totalDl)...", idx + 1, totalDl)
                try {
                    val fid = meta.optString("fileId", "")
                    val bytes = driveRequest("GET", "$DRIVE_API/${enc(fid)}?alt=media")
                    val mtimeMs = (meta.optDouble("mtime", 0.0) * 1000.0).toLong()
                    store.writeLocalBytes(vault, rel, bytes, if (mtimeMs > 0) mtimeMs else null)
                    downloaded++
                } catch (_: Exception) {
                }
            }

            // 5. Download mobile bundle snapshot
            if (bundleId.isNotEmpty()) {
                onProgress("☁️ Обновление задач и проектов...", 1, 1)
                try {
                    val bRaw = driveRequest("GET", "$DRIVE_API/${enc(bundleId)}?alt=media")
                    store.saveCachedBundle(vault, JSONObject(bRaw.toString(Charsets.UTF_8)))
                } catch (_: Exception) {
                }
            }

            store.setLastSyncTs(vault, System.currentTimeMillis())
            val summary = buildString {
                append("☁️ Google Диск: ")
                if (downloaded == 0 && uploaded == 0) {
                    append("без изменений")
                } else {
                    val parts = mutableListOf<String>()
                    if (downloaded > 0) parts.add("↓ $downloaded")
                    if (uploaded > 0) parts.add("↑ $uploaded")
                    if (inboxSent > 0) parts.add("входящие: $inboxSent")
                    append(parts.joinToString(" · "))
                }
            }
            store.appendSyncLog("ok", summary)
            JSONObject().apply {
                put("ok", true)
                put("channel", "gdrive")
                put("downloaded", downloaded)
                put("uploaded", uploaded)
                put("summary", summary)
            }
        } catch (e: Exception) {
            val msg = "Google Диск: ${e.message ?: "ошибка сети"}"
            store.appendSyncLog("error", msg)
            JSONObject().put("ok", false).put("error", msg)
        }
    }

    fun downloadHeavyBlob(vault: String, relPath: String): Pair<File?, String?> {
        val manifest = store.loadCachedManifest(vault)
        val files = manifest.optJSONObject("files") ?: return Pair(null, "Манифест пуст")
        val meta = files.optJSONObject(relPath) ?: return Pair(null, "Файл не найден в манифесте")
        val fileId = meta.optString("fileId", "")
        if (fileId.isEmpty()) {
            return Pair(null, "Файл ещё выгружается на Google Диск")
        }

        val safeName = relPath.substringAfterLast('/').replace(Regex("[^a-zA-Z0-9а-яА-ЯёЁ._ -]"), "_")
        val keyHash = store.sha256("$vault:$relPath".toByteArray()).take(12)
        val outFile = File(store.blobCacheDir, "${keyHash}_$safeName")

        return try {
            val tok = getAccessToken()
            val conn = (URL("$DRIVE_API/${enc(fileId)}?alt=media").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12000
                readTimeout = 60000
                setRequestProperty("Authorization", "Bearer $tok")
            }
            try {
                if (conn.responseCode !in 200..299) {
                    return Pair(null, "Ошибка скачивания с Диска (${conn.responseCode})")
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
            if (outFile.exists() && outFile.length() > 0) Pair(outFile, null)
            else Pair(null, "Google Диск: ${e.message ?: "ошибка загрузки"}")
        }
    }
}
