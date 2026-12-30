package ru.ognenko.pbase

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LocalVaultStore(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("ognenko_prefs", Context.MODE_PRIVATE)

    val vaultsRoot: File = File(context.filesDir, "vaults").apply { mkdirs() }
    val metaRoot: File = File(context.filesDir, "meta").apply { mkdirs() }
    val blobCacheDir: File = File(context.cacheDir, "blobs").apply { mkdirs() }

    fun vaultDir(vault: String): File {
        val safe = if (vault == "ognenko") "ognenko" else "pbase"
        return File(vaultsRoot, safe).apply { mkdirs() }
    }

    // ---- Preferences / Config ----

    var serverUrl: String
        get() = prefs.getString("server_url", "") ?: ""
        set(value) = prefs.edit().putString("server_url", value.trim().trimEnd('/')).apply()

    var authToken: String
        get() = prefs.getString("auth_token", "") ?: ""
        set(value) = prefs.edit().putString("auth_token", value.trim()).apply()

    var deviceName: String
        get() = prefs.getString("device_name", android.os.Build.MODEL ?: "android") ?: "android"
        set(value) = prefs.edit().putString("device_name", value.trim()).apply()

    var activeVault: String
        get() = prefs.getString("active_vault", "pbase") ?: "pbase"
        set(value) = prefs.edit().putString("active_vault", if (value == "ognenko") "ognenko" else "pbase").apply()

    var theme: String
        get() = prefs.getString("theme", "light") ?: "light"
        set(value) = prefs.edit().putString("theme", value).apply()

    var autoSyncOnOpen: Boolean
        get() = prefs.getBoolean("auto_sync_open", true)
        set(value) = prefs.edit().putBoolean("auto_sync_open", value).apply()

    var syncMode: String
        get() = prefs.getString("sync_mode", if (hasGDriveConfig()) "gdrive" else "pc") ?: "pc"
        set(value) = prefs.edit().putString("sync_mode", if (value == "gdrive") "gdrive" else "pc").apply()

    fun hasGDriveConfig(): Boolean {
        val raw = prefs.getString("gdrive_config", "") ?: ""
        return raw.contains("refresh_token") && raw.contains("client_id")
    }

    fun saveGDriveConfig(obj: JSONObject) {
        prefs.edit().putString("gdrive_config", obj.toString()).apply()
    }

    fun getGDriveConfig(): JSONObject? {
        val raw = prefs.getString("gdrive_config", "") ?: ""
        if (raw.isBlank()) return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    fun clearGDriveConfig() {
        prefs.edit().remove("gdrive_config").apply()
    }

    fun applyCompactQrPayload(rawText: String): JSONObject {
        return try {
            val obj = JSONObject(rawText.trim())
            val cid = obj.optString("c", obj.optString("client_id", "")).trim()
            val csec = obj.optString("s", obj.optString("client_secret", "")).trim()
            val rtok = obj.optString("r", obj.optString("refresh_token", "")).trim()
            val pFolder = obj.optString("p", obj.optJSONObject("vaults")?.optJSONObject("pbase")?.optString("folder_id", "") ?: "").trim()
            val oFolder = obj.optString("o", obj.optJSONObject("vaults")?.optJSONObject("ognenko")?.optString("folder_id", "") ?: "").trim()
            if (cid.isEmpty() || csec.isEmpty() || rtok.isEmpty() || pFolder.isEmpty()) {
                return JSONObject().put("ok", false).put("error", "Неверный QR-код (нужен QR из окна «Телефон» на ПК)")
            }
            val full = JSONObject().apply {
                put("ok", true)
                put("client_id", cid)
                put("client_secret", csec)
                put("refresh_token", rtok)
                put("vaults", JSONObject().apply {
                    put("pbase", JSONObject().put("folder_id", pFolder).put("folder_name", "Ognenko_PBase_Sync"))
                    put("ognenko", JSONObject().put("folder_id", oFolder).put("folder_name", "Ognenko_Personal_Sync"))
                })
            }
            saveGDriveConfig(full)
            syncMode = "gdrive"
            appendSyncLog("ok", "Google Диск подключён по QR-коду")
            JSONObject().put("ok", true).put("gdriveConfigured", true)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", "Не удалось прочитать QR-код")
        }
    }

    fun getLastSyncTs(vault: String): Long = prefs.getLong("last_sync_$vault", 0L)
    fun setLastSyncTs(vault: String, ts: Long) = prefs.edit().putLong("last_sync_$vault", ts).apply()

    fun getConfigJson(): JSONObject = JSONObject().apply {
        put("serverUrl", serverUrl)
        put("paired", (authToken.isNotEmpty() && serverUrl.isNotEmpty()) || hasGDriveConfig())
        put("pcPaired", authToken.isNotEmpty() && serverUrl.isNotEmpty())
        put("gdriveConfigured", hasGDriveConfig())
        put("syncMode", syncMode)
        put("deviceName", deviceName)
        put("activeVault", activeVault)
        put("theme", theme)
        put("autoSyncOnOpen", autoSyncOnOpen)
        put("lastSyncPbase", getLastSyncTs("pbase"))
        put("lastSyncOgnenko", getLastSyncTs("ognenko"))
    }

    // ---- Safe Path & Hashing ----

    fun sanitizeRelPath(raw: String): String {
        val norm = raw.replace('\\', '/').trim().trimStart('/')
        if (norm.contains("..") || norm.startsWith("/")) {
            throw SecurityException("Invalid relative path: $raw")
        }
        return norm
    }

    fun resolveLocalFile(vault: String, relPath: String): File {
        val safe = sanitizeRelPath(relPath)
        val root = vaultDir(vault).canonicalFile
        val target = File(root, safe).canonicalFile
        if (!target.path.startsWith(root.path)) {
            throw SecurityException("Path traversal blocked: $relPath")
        }
        return target
    }

    fun sha256(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }

    fun sha256File(file: File): String {
        if (!file.exists() || !file.isFile) return ""
        return sha256(file.readBytes())
    }

    // ---- File CRUD ----

    fun readTextFile(vault: String, relPath: String): String? {
        val f = resolveLocalFile(vault, relPath)
        if (!f.exists() || !f.isFile) return null
        return f.readText(Charsets.UTF_8)
    }

    fun writeLocalBytes(vault: String, relPath: String, bytes: ByteArray, mtimeMs: Long? = null): JSONObject {
        val safe = sanitizeRelPath(relPath)
        val f = resolveLocalFile(vault, safe)
        f.parentFile?.mkdirs()
        f.writeBytes(bytes)
        if (mtimeMs != null && mtimeMs > 0L) {
            f.setLastModified(mtimeMs)
        }
        val hash = sha256(bytes)
        return JSONObject().apply {
            put("path", safe)
            put("size", bytes.size)
            put("mtime", f.lastModified() / 1000.0)
            put("sha256", hash)
        }
    }

    fun writeTextFileAndQueue(vault: String, relPath: String, content: String): JSONObject {
        val safe = sanitizeRelPath(relPath)
        val prevState = loadSyncState(vault)
        val baseSha = prevState.optJSONObject(safe)?.optString("sha256", "") ?: ""
        val meta = writeLocalBytes(vault, safe, content.toByteArray(Charsets.UTF_8))
        enqueueOutbox(
            vault,
            JSONObject().apply {
                put("id", "edit_${System.currentTimeMillis()}_${safe.hashCode()}")
                put("type", "edit")
                put("path", safe)
                put("base_sha256", baseSha)
                put("ts", System.currentTimeMillis())
            }
        )
        return meta
    }

    fun deleteLocalFile(vault: String, relPath: String): Boolean {
        val f = resolveLocalFile(vault, relPath)
        return if (f.exists()) f.delete() else false
    }

    // ---- Local Scan for 3-way Diff ----

    fun scanLocalFiles(vault: String): JSONObject {
        val root = vaultDir(vault)
        val result = JSONObject()
        if (!root.exists()) return result
        val rootPath = root.canonicalPath
        root.walkTopDown().forEach { file ->
            if (file.isFile) {
                val rel = file.canonicalPath
                    .removePrefix(rootPath)
                    .replace('\\', '/')
                    .trimStart('/')
                if (rel.isNotEmpty() && !rel.startsWith(".")) {
                    result.put(rel, JSONObject().apply {
                        put("size", file.length())
                        put("mtime", file.lastModified() / 1000.0)
                        put("sha256", sha256File(file))
                    })
                }
            }
        }
        return result
    }

    // ---- Sync State, Manifest & Bundle Cache ----

    fun loadSyncState(vault: String): JSONObject {
        val f = File(metaRoot, "state_$vault.json")
        if (!f.exists()) return JSONObject()
        return runCatching { JSONObject(f.readText(Charsets.UTF_8)) }.getOrDefault(JSONObject())
    }

    fun saveSyncState(vault: String, state: JSONObject) {
        File(metaRoot, "state_$vault.json").writeText(state.toString(), Charsets.UTF_8)
    }

    fun loadCachedManifest(vault: String): JSONObject {
        val f = File(metaRoot, "manifest_$vault.json")
        if (!f.exists()) return JSONObject().apply {
            put("ok", false)
            put("vault", vault)
            put("files", JSONObject())
            put("counts", JSONObject().put("total", 0).put("light", 0).put("heavy", 0))
        }
        return runCatching { JSONObject(f.readText(Charsets.UTF_8)) }.getOrDefault(JSONObject())
    }

    fun saveCachedManifest(vault: String, manifest: JSONObject) {
        File(metaRoot, "manifest_$vault.json").writeText(manifest.toString(), Charsets.UTF_8)
    }

    fun loadCachedBundle(vault: String): JSONObject {
        val f = File(metaRoot, "bundle_$vault.json")
        if (!f.exists()) return JSONObject().apply {
            put("ok", false)
            put("offline_empty", true)
            put("vault", vault)
        }
        return runCatching { JSONObject(f.readText(Charsets.UTF_8)) }.getOrDefault(JSONObject())
    }

    fun saveCachedBundle(vault: String, bundle: JSONObject) {
        File(metaRoot, "bundle_$vault.json").writeText(bundle.toString(), Charsets.UTF_8)
    }

    // ---- Outbox Queue (Quick Capture + Offline Edits) ----

    fun loadOutbox(vault: String): JSONArray {
        val f = File(metaRoot, "outbox_$vault.json")
        if (!f.exists()) return JSONArray()
        return runCatching { JSONArray(f.readText(Charsets.UTF_8)) }.getOrDefault(JSONArray())
    }

    fun saveOutbox(vault: String, arr: JSONArray) {
        File(metaRoot, "outbox_$vault.json").writeText(arr.toString(), Charsets.UTF_8)
    }

    fun enqueueOutbox(vault: String, item: JSONObject) {
        val arr = loadOutbox(vault)
        // Deduplicate edits to the same path
        if (item.optString("type") == "edit") {
            val targetPath = item.optString("path")
            val filtered = JSONArray()
            for (i in 0 until arr.length()) {
                val existing = arr.optJSONObject(i) ?: continue
                if (existing.optString("type") == "edit" && existing.optString("path") == targetPath) {
                    // Keep original base_sha256 if we already had one
                    if (item.optString("base_sha256").isEmpty()) {
                        item.put("base_sha256", existing.optString("base_sha256"))
                    }
                    continue
                }
                filtered.put(existing)
            }
            filtered.put(item)
            saveOutbox(vault, filtered)
        } else {
            arr.put(item)
            saveOutbox(vault, arr)
        }
    }

    fun queueInboxCapture(
        vault: String,
        filename: String,
        bytes: ByteArray,
        caption: String = ""
    ): JSONObject {
        val tsFmt = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(Date())
        val safeName = filename.replace(Regex("[^a-zA-Z0-9а-яА-ЯёЁ._-]"), "_").take(80)
        val relPath = "00_Входящие/${tsFmt}_${safeName}"
        writeLocalBytes(vault, relPath, bytes)

        if (caption.isNotBlank() && !safeName.endsWith(".md", ignoreCase = true)) {
            val noteRel = "00_Входящие/${tsFmt}_${safeName}.md"
            val md = "# Входящее: $safeName\n\nДата: ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())}\nФайл: [[$safeName]]\n\n$caption\n"
            writeLocalBytes(vault, noteRel, md.toByteArray(Charsets.UTF_8))
        }

        val item = JSONObject().apply {
            put("id", "inbox_${System.currentTimeMillis()}")
            put("type", "inbox")
            put("local_path", relPath)
            put("filename", safeName)
            put("caption", caption)
            put("ts", System.currentTimeMillis())
        }
        enqueueOutbox(vault, item)
        return JSONObject().apply {
            put("ok", true)
            put("path", relPath)
            put("filename", safeName)
            put("queued", true)
        }
    }

    /**
     * Save a rich Obsidian-style Inbox card folder:
     * 00_Входящие/<YYYY-MM-DD_HHmm> — <Title>/
     *   ├── <Title>.md   (frontmatter + text + ![[photo]] + ![[audio]] + captions)
     *   ├── photo_1.jpg
     *   └── audio_1.m4a
     */
    fun saveInboxCard(
        vault: String,
        title: String,
        body: String,
        attachmentsJson: String
    ): JSONObject {
        val now = Date()
        val tsFolder = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(now)
        val tsHuman = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(now)
        val cleanTitle = title.trim().ifBlank { "Карточка $tsHuman" }
        val safeTitle = cleanTitle
            .replace(Regex("[\\\\/:*?\"<>|]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(60)
            .ifBlank { "Карточка" }

        val cardFolder = "00_Входящие/${tsFolder} — ${safeTitle}"
        val attachments = runCatching { JSONArray(attachmentsJson) }.getOrDefault(JSONArray())

        val photoLines = mutableListOf<String>()
        val audioLines = mutableListOf<String>()
        var firstLat: Double? = null
        var firstLon: Double? = null
        var firstAddress = ""
        var photoIdx = 0
        var audioIdx = 0
        var savedFiles = 0

        for (i in 0 until attachments.length()) {
            val att = attachments.optJSONObject(i) ?: continue
            val kind = att.optString("kind", "")
            val tempPath = att.optString("tempPath", "")
            val caption = att.optString("caption", "").trim()
            val dur = att.optInt("durationSec", 0)
            val takenAt = att.optString("takenAt", "").trim()
            val hasLat = att.has("lat") && !att.isNull("lat")
            val hasLon = att.has("lon") && !att.isNull("lon")
            val lat = if (hasLat) att.optDouble("lat") else null
            val lon = if (hasLon) att.optDouble("lon") else null
            val address = att.optString("address", "").trim()
            val srcFile = File(tempPath)
            if (!srcFile.exists() || !srcFile.isFile) continue

            val ext = srcFile.extension.ifBlank { if (kind == "audio") "m4a" else "jpg" }
            val destName = if (kind == "audio") {
                audioIdx++
                "audio_${audioIdx}.$ext"
            } else {
                photoIdx++
                "photo_${photoIdx}.$ext"
            }
            val relPath = "$cardFolder/$destName"
            val bytes = srcFile.readBytes()
            writeLocalBytes(vault, relPath, bytes)
            enqueueOutbox(vault, JSONObject().apply {
                put("id", "card_att_${System.currentTimeMillis()}_$i")
                put("type", "file")
                put("path", relPath)
                put("ts", System.currentTimeMillis())
            })
            runCatching { srcFile.delete() }
            savedFiles++

            if (kind == "audio") {
                val durStr = if (dur > 0) " (${"%02d:%02d".format(dur / 60, dur % 60)})" else ""
                val capStr = if (caption.isNotEmpty()) " — $caption" else ""
                audioLines.add("- ![[$destName]]$durStr$capStr")
            } else {
                if (firstLat == null && lat != null && lon != null && !lat.isNaN() && !lon.isNaN()) {
                    firstLat = lat
                    firstLon = lon
                    firstAddress = address
                }
                val metaParts = mutableListOf<String>()
                if (takenAt.isNotEmpty()) metaParts.add(takenAt)
                if (lat != null && lon != null && !lat.isNaN() && !lon.isNaN()) {
                    val coordStr = String.format(Locale.US, "%.5f, %.5f", lat, lon)
                    val mapUrl = String.format(Locale.US, "https://yandex.ru/maps/?pt=%.5f,%.5f&z=16&l=sat,skl", lon, lat)
                    metaParts.add("$coordStr ([Карта]($mapUrl))")
                }
                if (address.isNotEmpty()) metaParts.add(address)
                val metaLine = if (metaParts.isNotEmpty()) "\n  📍 ${metaParts.joinToString(" · ")}" else ""
                val capStr = if (caption.isNotEmpty()) "\n  *$caption*" else ""
                photoLines.add("- ![[$destName]]$metaLine$capStr")
            }
        }

        val md = buildString {
            append("---\n")
            append("тип: входящее\n")
            append("дата: $tsHuman\n")
            append("источник: android\n")
            append("статус: к-разбору\n")
            if (firstLat != null && firstLon != null) {
                append(String.format(Locale.US, "координаты: \"%.5f, %.5f\"\n", firstLat, firstLon))
            }
            if (firstAddress.isNotEmpty()) {
                append("адрес: \"${firstAddress.replace("\"", "'")}\"\n")
            }
            append("---\n\n")
            append("# $cleanTitle\n\n")
            if (body.isNotBlank()) {
                append(body.trim())
                append("\n\n")
            }
            if (photoLines.isNotEmpty()) {
                append("## Фотографии\n\n")
                photoLines.forEach { append(it).append("\n") }
                append("\n")
            }
            if (audioLines.isNotEmpty()) {
                append("## Голосовые записи\n\n")
                audioLines.forEach { append(it).append("\n") }
                append("\n")
            }
        }

        val mdRelPath = "$cardFolder/${safeTitle}.md"
        val mdBytes = md.toByteArray(Charsets.UTF_8)
        writeLocalBytes(vault, mdRelPath, mdBytes)
        enqueueOutbox(vault, JSONObject().apply {
            put("id", "card_md_${System.currentTimeMillis()}")
            put("type", "file")
            put("path", mdRelPath)
            put("ts", System.currentTimeMillis())
        })
        savedFiles++

        // Immediately index the card and its attachments in cached manifest so UI shows them at 0ms
        runCatching {
            val manifest = loadCachedManifest(vault)
            val filesObj = manifest.optJSONObject("files") ?: JSONObject().also { manifest.put("files", it) }
            val nowSec = System.currentTimeMillis() / 1000.0
            val folderFile = resolveLocalFile(vault, cardFolder)
            if (folderFile.exists() && folderFile.isDirectory) {
                folderFile.listFiles()?.filter { it.isFile }?.forEach { f ->
                    val rel = "$cardFolder/${f.name}"
                    val lower = f.name.lowercase(Locale.US)
                    val mime = when {
                        lower.endsWith(".md") -> "text/markdown"
                        lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
                        lower.endsWith(".png") -> "image/png"
                        lower.endsWith(".m4a") -> "audio/mp4"
                        else -> "application/octet-stream"
                    }
                    filesObj.put(rel, JSONObject().apply {
                        put("size", f.length())
                        put("mtime", nowSec)
                        put("sha256", sha256File(f))
                        put("heavy", false)
                        put("mime", mime)
                    })
                }
            }
            saveCachedManifest(vault, manifest)
        }

        appendSyncLog("ok", "Создана карточка во Входящих: $safeTitle ($savedFiles ф.)")
        return JSONObject().apply {
            put("ok", true)
            put("path", mdRelPath)
            put("folder", cardFolder)
            put("title", cleanTitle)
            put("filesCount", savedFiles)
        }
    }

    fun readImagePreviewDataUrl(vault: String, relPath: String, maxW: Int = 900): String {
        return try {
            val f = resolveLocalFile(vault, relPath)
            if (!f.exists() || !f.isFile) return ""
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, bounds)
            var sample = 1
            if (bounds.outWidth > maxW) {
                while (bounds.outWidth / (sample * 2) >= maxW) {
                    sample *= 2
                }
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeFile(f.absolutePath, opts) ?: return ""
            val scaled = if (bmp.width > maxW) {
                val h = (bmp.height.toFloat() * maxW / bmp.width).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(bmp, maxW, h, true).also { bmp.recycle() }
            } else bmp
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
            scaled.recycle()
            "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (_: Exception) {
            ""
        }
    }

    fun deleteInboxPaths(vault: String, pathsJson: String): JSONObject {
        val arr = runCatching { JSONArray(pathsJson) }.getOrDefault(JSONArray())
        val deletedPaths = mutableSetOf<String>()
        val manifest = loadCachedManifest(vault)
        val filesObj = manifest.optJSONObject("files")
        val inboxRoot = resolveLocalFile(vault, "00_Входящие").canonicalFile

        for (i in 0 until arr.length()) {
            val raw = arr.optString(i, "").replace('\\', '/').trim().trimStart('/')
            if (raw.isEmpty() || !raw.startsWith("00_Входящие/")) continue
            val f = runCatching { resolveLocalFile(vault, raw) }.getOrNull() ?: continue
            if (f.exists() && f.isFile) {
                runCatching { f.delete() }
            }
            // Remove empty card subfolder inside 00_Входящие/
            var parent = f.parentFile
            while (parent != null && parent.canonicalPath != inboxRoot.canonicalPath && parent.canonicalPath.startsWith(inboxRoot.canonicalPath)) {
                val list = parent.listFiles()
                if (list == null || list.isEmpty()) {
                    runCatching { parent.delete() }
                    parent = parent.parentFile
                } else {
                    break
                }
            }
            filesObj?.remove(raw)
            deletedPaths.add(raw)
        }

        if (deletedPaths.isNotEmpty()) {
            saveCachedManifest(vault, manifest)
            // Also remove from cached bundle.inbox so UI updates immediately
            val bundle = loadCachedBundle(vault)
            val bInbox = bundle.optJSONArray("inbox")
            if (bInbox != null) {
                val kept = JSONArray()
                for (i in 0 until bInbox.length()) {
                    val obj = bInbox.optJSONObject(i)
                    val p = (obj?.optString("path", "") ?: bInbox.optString(i, "")).replace('\\', '/').trim().trimStart('/')
                    if (!deletedPaths.contains(p)) {
                        kept.put(bInbox.get(i))
                    }
                }
                bundle.put("inbox", kept)
                saveCachedBundle(vault, bundle)
            }
            // Clean pending outbox uploads for deleted paths and enqueue delete operations
            val outbox = loadOutbox(vault)
            val nextOutbox = JSONArray()
            for (i in 0 until outbox.length()) {
                val item = outbox.optJSONObject(i) ?: continue
                val p = (item.optString("path", "").ifEmpty { item.optString("local_path", "") }).replace('\\', '/').trim().trimStart('/')
                if (deletedPaths.contains(p) && item.optString("type") != "delete") {
                    continue
                }
                nextOutbox.put(item)
            }
            val nowTs = System.currentTimeMillis()
            deletedPaths.forEachIndexed { idx, rel ->
                nextOutbox.put(JSONObject().apply {
                    put("id", "del_${nowTs}_$idx")
                    put("type", "delete")
                    put("path", rel)
                    put("ts", nowTs)
                })
            }
            saveOutbox(vault, nextOutbox)
            appendSyncLog("info", "Удалено из Входящих: ${deletedPaths.size} ф.")
        }

        return JSONObject().apply {
            put("ok", true)
            put("deleted", deletedPaths.size)
        }
    }

    fun discardDraftFiles(pathsJson: String) {
        val arr = runCatching { JSONArray(pathsJson) }.getOrDefault(JSONArray())
        for (i in 0 until arr.length()) {
            val p = arr.optString(i, "")
            if (p.isNotBlank()) {
                runCatching {
                    val f = File(p)
                    if (f.canonicalPath.startsWith(File(context.cacheDir, "drafts").canonicalPath)) {
                        f.delete()
                    }
                }
            }
        }
    }

    fun appendAttachmentToCard(
        vault: String,
        cardMdRelPath: String,
        attJson: String
    ): JSONObject {
        val normMd = cardMdRelPath.replace('\\', '/').trim().trimStart('/')
        if (!normMd.startsWith("00_Входящие/")) {
            return JSONObject().put("ok", false).put("error", "Можно добавлять только в карточки входящих")
        }
        val folder = normMd.substringBeforeLast('/', "")
        if (folder.isEmpty() || folder == "00_Входящие") {
            return JSONObject().put("ok", false).put("error", "Не найдена папка карточки")
        }
        val att = runCatching { JSONObject(attJson) }.getOrNull()
            ?: return JSONObject().put("ok", false).put("error", "Некорректные данные вложения")
        val kind = att.optString("kind", "photo")
        val tempPath = att.optString("tempPath", "")
        val caption = att.optString("caption", "").trim()
        val dur = att.optInt("durationSec", 0)
        val takenAt = att.optString("takenAt", "").trim()
        val hasLat = att.has("lat") && !att.isNull("lat")
        val hasLon = att.has("lon") && !att.isNull("lon")
        val lat = if (hasLat) att.optDouble("lat") else null
        val lon = if (hasLon) att.optDouble("lon") else null
        val address = att.optString("address", "").trim()

        val srcFile = File(tempPath)
        if (!srcFile.exists() || !srcFile.isFile) {
            return JSONObject().put("ok", false).put("error", "Временный файл не найден")
        }

        val folderDir = resolveLocalFile(vault, folder)
        folderDir.mkdirs()
        val ext = srcFile.extension.ifBlank { if (kind == "audio") "m4a" else "jpg" }
        val prefix = if (kind == "audio") "audio_" else "photo_"
        var idx = 1
        var destName = "${prefix}${idx}.$ext"
        while (File(folderDir, destName).exists()) {
            idx++
            destName = "${prefix}${idx}.$ext"
        }

        val attRelPath = "$folder/$destName"
        val bytes = srcFile.readBytes()
        writeLocalBytes(vault, attRelPath, bytes)
        enqueueOutbox(vault, JSONObject().apply {
            put("id", "card_att_${System.currentTimeMillis()}_$idx")
            put("type", "file")
            put("path", attRelPath)
            put("ts", System.currentTimeMillis())
        })
        runCatching { srcFile.delete() }

        val existingMd = readTextFile(vault, normMd) ?: ""
        val blockLine = if (kind == "audio") {
            val durStr = if (dur > 0) " (${"%02d:%02d".format(dur / 60, dur % 60)})" else ""
            val capStr = if (caption.isNotEmpty()) " — $caption" else ""
            "- ![[$destName]]$durStr$capStr"
        } else {
            val metaParts = mutableListOf<String>()
            if (takenAt.isNotEmpty()) metaParts.add(takenAt)
            if (lat != null && lon != null && !lat.isNaN() && !lon.isNaN()) {
                val coordStr = String.format(Locale.US, "%.5f, %.5f", lat, lon)
                val mapUrl = String.format(Locale.US, "https://yandex.ru/maps/?pt=%.5f,%.5f&z=16&l=sat,skl", lon, lat)
                metaParts.add("$coordStr ([Карта]($mapUrl))")
            }
            if (address.isNotEmpty()) metaParts.add(address)
            val metaLine = if (metaParts.isNotEmpty()) "\n  📍 ${metaParts.joinToString(" · ")}" else ""
            val capStr = if (caption.isNotEmpty()) "\n  *$caption*" else ""
            "- ![[$destName]]$metaLine$capStr"
        }

        val sectionTitle = if (kind == "audio") "## Голосовые записи" else "## Фотографии"
        val trimmed = existingMd.trimEnd()
        val updatedMd = if (trimmed.contains(sectionTitle)) {
            "$trimmed\n$blockLine\n"
        } else {
            "$trimmed\n\n$sectionTitle\n\n$blockLine\n"
        }
        writeTextFileAndQueue(vault, normMd, updatedMd)

        runCatching {
            val manifest = loadCachedManifest(vault)
            val filesObj = manifest.optJSONObject("files") ?: JSONObject().also { manifest.put("files", it) }
            val nowSec = System.currentTimeMillis() / 1000.0
            val mime = if (kind == "audio") "audio/mp4" else "image/jpeg"
            val attFile = resolveLocalFile(vault, attRelPath)
            filesObj.put(attRelPath, JSONObject().apply {
                put("size", attFile.length())
                put("mtime", nowSec)
                put("sha256", sha256File(attFile))
                put("heavy", false)
                put("mime", mime)
            })
            val mdFile = resolveLocalFile(vault, normMd)
            filesObj.put(normMd, JSONObject().apply {
                put("size", mdFile.length())
                put("mtime", nowSec)
                put("sha256", sha256File(mdFile))
                put("heavy", false)
                put("mime", "text/markdown")
            })
            saveCachedManifest(vault, manifest)
        }

        appendSyncLog("ok", "Добавлено вложение $destName в $folder")
        return JSONObject().apply {
            put("ok", true)
            put("attPath", attRelPath)
            put("attName", destName)
            put("kind", kind)
            put("updatedMd", updatedMd)
        }
    }

    // ---- Fast Offline Search (<50ms) ----

    fun searchLocal(vault: String, query: String, limit: Int = 40): JSONArray {
        val q = query.trim().lowercase(Locale.getDefault())
        val results = JSONArray()
        if (q.isEmpty()) return results

        val root = vaultDir(vault)
        val rootPath = root.canonicalPath
        val matchedPaths = HashSet<String>()

        if (root.exists()) {
            root.walkTopDown().forEach { file ->
                if (results.length() >= limit) return@forEach
                if (!file.isFile) return@forEach
                val rel = file.canonicalPath.removePrefix(rootPath).replace('\\', '/').trimStart('/')
                if (rel.startsWith(".")) return@forEach
                val lowerPath = rel.lowercase(Locale.getDefault())
                val nameMatch = lowerPath.contains(q)
                var snippet = ""
                var contentMatch = false

                if ((rel.endsWith(".md", true) || rel.endsWith(".txt", true)) && file.length() <= 512 * 1024) {
                    val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: ""
                    val idx = text.lowercase(Locale.getDefault()).indexOf(q)
                    if (idx >= 0) {
                        contentMatch = true
                        val start = maxOf(0, idx - 45)
                        val end = minOf(text.length, idx + q.length + 75)
                        snippet = text.substring(start, end).replace('\n', ' ').trim()
                    } else if (nameMatch) {
                        snippet = text.take(110).replace('\n', ' ').trim()
                    }
                }

                if (nameMatch || contentMatch) {
                    matchedPaths.add(rel)
                    results.put(JSONObject().apply {
                        put("path", rel)
                        put("name", file.name)
                        put("snippet", snippet)
                        put("heavy", false)
                        put("mtime", file.lastModified() / 1000.0)
                        put("size", file.length())
                    })
                }
            }
        }

        // Also search heavy files in cached manifest by filename/path
        val manifest = loadCachedManifest(vault)
        val filesObj = manifest.optJSONObject("files")
        if (filesObj != null) {
            val keys = filesObj.keys()
            while (keys.hasNext() && results.length() < limit) {
                val rel = keys.next()
                if (matchedPaths.contains(rel)) continue
                if (rel.lowercase(Locale.getDefault()).contains(q)) {
                    val meta = filesObj.optJSONObject(rel) ?: continue
                    results.put(JSONObject().apply {
                        put("path", rel)
                        put("name", rel.substringAfterLast('/'))
                        put("snippet", if (meta.optBoolean("heavy", false)) "Документ (откроется по запросу)" else "")
                        put("heavy", meta.optBoolean("heavy", false))
                        put("mtime", meta.optDouble("mtime", 0.0))
                        put("size", meta.optLong("size", 0L))
                    })
                }
            }
        }
        return results
    }

    // ---- Sync Log ----

    fun appendSyncLog(level: String, message: String) {
        val f = File(metaRoot, "synclog.json")
        val arr = if (f.exists()) runCatching { JSONArray(f.readText(Charsets.UTF_8)) }.getOrDefault(JSONArray()) else JSONArray()
        val entry = JSONObject().apply {
            put("ts", SimpleDateFormat("dd.MM HH:mm:ss", Locale.getDefault()).format(Date()))
            put("level", level)
            put("msg", message)
        }
        val next = JSONArray()
        next.put(entry)
        val maxKeep = 80
        for (i in 0 until minOf(arr.length(), maxKeep - 1)) {
            next.put(arr.get(i))
        }
        f.writeText(next.toString(), Charsets.UTF_8)
    }

    fun getSyncLog(): JSONArray {
        val f = File(metaRoot, "synclog.json")
        if (!f.exists()) return JSONArray()
        return runCatching { JSONArray(f.readText(Charsets.UTF_8)) }.getOrDefault(JSONArray())
    }

    // ---- Blob Cache Cleanup (keep under 120 MB) ----

    fun trimBlobCache(maxBytes: Long = 120L * 1024L * 1024L) {
        val files = blobCacheDir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= maxBytes) break
            total -= f.length()
            f.delete()
        }
    }

    fun encodeFileBase64(file: File): String {
        return Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
    }
}
