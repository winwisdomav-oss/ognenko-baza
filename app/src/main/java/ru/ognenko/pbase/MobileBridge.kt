package ru.ognenko.pbase

import android.content.Intent
import android.net.Uri
import android.webkit.JavascriptInterface
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

class MobileBridge(
    private val activity: MainActivity,
    private val store: LocalVaultStore,
    private val syncManager: SyncManager
) {
    private val executor = Executors.newCachedThreadPool()
    private val updateManager = UpdateManager(activity, store)

    private fun emit(eventName: String, payload: JSONObject) {
        activity.emitToWebView(eventName, payload)
    }

    @JavascriptInterface
    fun getConfig(): String = store.getConfigJson().toString()

    @JavascriptInterface
    fun setVault(vault: String): String {
        store.activeVault = vault
        return store.getConfigJson().toString()
    }

    @JavascriptInterface
    fun setTheme(theme: String): String {
        store.theme = theme
        activity.applySystemBarTheme(theme)
        return JSONObject().put("ok", true).put("theme", theme).toString()
    }

    @JavascriptInterface
    fun setAutoSync(enabled: Boolean): String {
        store.autoSyncOnOpen = enabled
        return JSONObject().put("ok", true).toString()
    }

    @JavascriptInterface
    fun setSyncMode(mode: String): String {
        store.syncMode = mode
        return store.getConfigJson().toString()
    }

    @JavascriptInterface
    fun pullGDriveConfig() {
        executor.execute {
            val res = syncManager.pullGDriveConfigFromPc()
            emit("gdrive_config_result", res)
            if (res.optBoolean("ok", false)) {
                val syncRes = syncManager.syncVault(store.activeVault) { phase, done, total ->
                    emit("sync_progress", JSONObject().put("phase", phase).put("done", done).put("total", total))
                }
                emit("sync_done", syncRes)
            }
        }
    }

    @JavascriptInterface
    fun disconnectPc(): String {
        store.authToken = ""
        store.clearGDriveConfig()
        store.appendSyncLog("info", "Синхронизация отключена")
        return store.getConfigJson().toString()
    }

    @JavascriptInterface
    fun scanQrCode() {
        activity.runOnUiThread {
            activity.launchQrScanner()
        }
    }

    @JavascriptInterface
    fun applyGDriveKey(rawText: String) {
        executor.execute {
            val res = store.applyCompactQrPayload(rawText)
            emit("gdrive_config_result", res)
            if (res.optBoolean("ok", false)) {
                val syncRes = syncManager.syncVault(store.activeVault) { phase, done, total ->
                    emit("sync_progress", JSONObject().put("phase", phase).put("done", done).put("total", total))
                }
                emit("sync_done", syncRes)
            }
        }
    }

    @JavascriptInterface
    fun pairDevice(serverUrl: String, code: String, deviceName: String) {
        executor.execute {
            val res = syncManager.pair(serverUrl, code, deviceName)
            emit("pair_result", res)
            if (res.optBoolean("ok", false)) {
                val syncRes = syncManager.syncVault(store.activeVault, allowBulkDelete = false) { phase, done, total ->
                    emit("sync_progress", JSONObject().put("phase", phase).put("done", done).put("total", total))
                }
                emit("sync_done", syncRes)
            }
        }
    }

    @JavascriptInterface
    fun startSync(vault: String, allowBulkDelete: Boolean) {
        val targetVault = if (vault.isBlank()) store.activeVault else vault
        executor.execute {
            emit("sync_progress", JSONObject().put("phase", "Подключение...", ).put("done", 0).put("total", 1))
            val res = syncManager.syncVault(targetVault, allowBulkDelete = allowBulkDelete) { phase, done, total ->
                emit("sync_progress", JSONObject().put("phase", phase).put("done", done).put("total", total))
            }
            emit("sync_done", res)
        }
    }

    @JavascriptInterface
    fun getBundle(vault: String): String {
        val v = if (vault.isBlank()) store.activeVault else vault
        return store.loadCachedBundle(v).toString()
    }

    @JavascriptInterface
    fun getManifest(vault: String): String {
        val v = if (vault.isBlank()) store.activeVault else vault
        return store.loadCachedManifest(v).toString()
    }

    @JavascriptInterface
    fun getOutboxCount(vault: String): Int {
        val v = if (vault.isBlank()) store.activeVault else vault
        return store.loadOutbox(v).length()
    }

    @JavascriptInterface
    fun getSyncLog(): String = store.getSyncLog().toString()

    @JavascriptInterface
    fun readFile(vault: String, relPath: String): String {
        return try {
            val content = store.readTextFile(vault, relPath)
            if (content != null) {
                JSONObject().put("ok", true).put("path", relPath).put("content", content).toString()
            } else {
                JSONObject().put("ok", false).put("error", "Файл не загружен локально").toString()
            }
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "Ошибка чтения").toString()
        }
    }

    @JavascriptInterface
    fun writeFile(vault: String, relPath: String, content: String): String {
        return try {
            val meta = store.writeTextFileAndQueue(vault, relPath, content)
            // Trigger quick background sync if paired
            if (store.authToken.isNotEmpty()) {
                executor.execute {
                    val res = syncManager.syncVault(vault)
                    emit("sync_done", res)
                }
            }
            JSONObject().put("ok", true).put("meta", meta).toString()
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "Ошибка записи").toString()
        }
    }

    @JavascriptInterface
    fun searchVault(vault: String, query: String): String {
        val v = if (vault.isBlank()) store.activeVault else vault
        return store.searchLocal(v, query).toString()
    }

    @JavascriptInterface
    fun saveQuickNote(vault: String, title: String, body: String): String {
        val v = if (vault.isBlank()) store.activeVault else vault
        val safeTitle = title.ifBlank { "Заметка" }.replace(Regex("[^a-zA-Z0-9а-яА-ЯёЁ _-]"), "").trim().take(50)
        val filename = "${safeTitle.ifBlank { "Заметка" }}.md"
        val fullMd = "# ${title.ifBlank { "Быстрая заметка" }}\n\n$body\n"
        val res = store.queueInboxCapture(v, filename, fullMd.toByteArray(Charsets.UTF_8), "")
        if (store.authToken.isNotEmpty()) {
            executor.execute {
                val syncRes = syncManager.syncVault(v)
                emit("sync_done", syncRes)
            }
        }
        return res.toString()
    }

    @JavascriptInterface
    fun saveTaskComment(vault: String, taskTitle: String, projectName: String, comment: String): String {
        val v = if (vault.isBlank()) store.activeVault else vault
        val body = "Задача: **$taskTitle**\nПроект: $projectName\nТег: #к-разбору\n\n$comment"
        return saveQuickNote(v, "Комментарий_$taskTitle", body)
    }

    @JavascriptInterface
    fun capturePhoto(vault: String, caption: String) {
        val v = if (vault.isBlank()) store.activeVault else vault
        activity.runOnUiThread {
            activity.launchCameraCapture(v, caption, toDraft = false)
        }
    }

    @JavascriptInterface
    fun capturePhotoToDraft(vault: String) {
        val v = if (vault.isBlank()) store.activeVault else vault
        activity.runOnUiThread {
            activity.launchCameraCapture(v, "", toDraft = true)
        }
    }

    @JavascriptInterface
    fun stopAudioToDraft() {
        activity.runOnUiThread {
            activity.stopAudioToDraft()
        }
    }

    @JavascriptInterface
    fun saveInboxCard(vault: String, title: String, body: String, attachmentsJson: String): String {
        val v = if (vault.isBlank()) store.activeVault else vault
        val res = store.saveInboxCard(v, title, body, attachmentsJson)
        if (store.authToken.isNotEmpty() || store.hasGDriveConfig()) {
            executor.execute {
                val syncRes = syncManager.syncVault(v) { phase, done, total ->
                    emit("sync_progress", JSONObject().put("phase", phase).put("done", done).put("total", total))
                }
                emit("sync_done", syncRes)
            }
        }
        return res.toString()
    }

    @JavascriptInterface
    fun discardDraftFiles(pathsJson: String) {
        store.discardDraftFiles(pathsJson)
    }

    @JavascriptInterface
    fun readImagePreview(vault: String, relPath: String): String {
        val v = if (vault.isBlank()) store.activeVault else vault
        return store.readImagePreviewDataUrl(v, relPath)
    }

    @JavascriptInterface
    fun openLocalOrHeavyFile(vault: String, relPath: String) {
        val v = if (vault.isBlank()) store.activeVault else vault
        val localFile = runCatching { store.resolveLocalFile(v, relPath) }.getOrNull()
        if (localFile != null && localFile.exists() && localFile.isFile) {
            activity.runOnUiThread {
                val opened = activity.openCachedFile(localFile)
                if (!opened) {
                    Toast.makeText(activity, "Нет приложения для открытия этого файла", Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            openHeavyFile(v, relPath)
        }
    }

    @JavascriptInterface
    fun deleteInboxFiles(vault: String, pathsJson: String): String {
        val v = if (vault.isBlank()) store.activeVault else vault
        val res = store.deleteInboxPaths(v, pathsJson)
        if (res.optInt("deleted", 0) > 0 && (store.authToken.isNotEmpty() || store.hasGDriveConfig())) {
            executor.execute {
                val syncRes = syncManager.syncVault(v) { phase, done, total ->
                    emit("sync_progress", JSONObject().put("phase", phase).put("done", done).put("total", total))
                }
                emit("sync_done", syncRes)
            }
        }
        return res.toString()
    }

    @JavascriptInterface
    fun appendAttachmentToCard(vault: String, cardMdRelPath: String, attJson: String): String {
        val v = if (vault.isBlank()) store.activeVault else vault
        val res = store.appendAttachmentToCard(v, cardMdRelPath, attJson)
        if (res.optBoolean("ok", false) && (store.authToken.isNotEmpty() || store.hasGDriveConfig())) {
            executor.execute {
                val syncRes = syncManager.syncVault(v) { phase, done, total ->
                    emit("sync_progress", JSONObject().put("phase", phase).put("done", done).put("total", total))
                }
                emit("sync_done", syncRes)
            }
        }
        return res.toString()
    }

    @JavascriptInterface
    fun startAudioRecord(vault: String) {
        val v = if (vault.isBlank()) store.activeVault else vault
        activity.runOnUiThread {
            activity.startAudioCapture(v)
        }
    }

    @JavascriptInterface
    fun stopAudioRecord(vault: String, caption: String) {
        val v = if (vault.isBlank()) store.activeVault else vault
        activity.runOnUiThread {
            activity.stopAudioCapture(v, caption)
        }
    }

    @JavascriptInterface
    fun cancelAudioRecord() {
        activity.runOnUiThread {
            activity.cancelAudioCapture()
        }
    }

    @JavascriptInterface
    fun openHeavyFile(vault: String, relPath: String) {
        val v = if (vault.isBlank()) store.activeVault else vault
        executor.execute {
            emit("blob_progress", JSONObject().put("path", relPath).put("status", "loading"))
            val (file, err) = syncManager.downloadBlobToCache(v, relPath)
            if (file != null) {
                emit("blob_progress", JSONObject().put("path", relPath).put("status", "ready"))
                activity.runOnUiThread {
                    val opened = activity.openCachedFile(file)
                    if (!opened) {
                        Toast.makeText(activity, "Нет приложения для открытия этого файла", Toast.LENGTH_SHORT).show()
                    }
                }
            } else {
                emit("blob_progress", JSONObject().put("path", relPath).put("status", "error").put("error", err ?: "Ошибка"))
                activity.runOnUiThread {
                    Toast.makeText(activity, err ?: "Не удалось открыть файл", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    @JavascriptInterface
    fun callPhone(phone: String) {
        val clean = phone.replace(Regex("[^+0-9]"), "")
        if (clean.isEmpty()) return
        activity.runOnUiThread {
            try {
                val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$clean"))
                activity.startActivity(intent)
            } catch (_: Exception) {}
        }
    }

    @JavascriptInterface
    fun sendEmail(email: String) {
        val clean = email.trim()
        if (clean.isEmpty()) return
        activity.runOnUiThread {
            try {
                val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$clean"))
                activity.startActivity(intent)
            } catch (_: Exception) {}
        }
    }

    @JavascriptInterface
    fun showToast(message: String) {
        activity.runOnUiThread {
            Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
        }
    }

    @JavascriptInterface
    fun getAppVersion(): String = updateManager.getCurrentVersion().toString()

    @JavascriptInterface
    fun checkUpdate() {
        executor.execute {
            val res = updateManager.checkForUpdate()
            emit("update_info", res)
        }
    }

    @JavascriptInterface
    fun installUpdate(downloadUrl: String) {
        if (downloadUrl.isBlank()) return
        executor.execute {
            emit("update_progress", JSONObject().put("status", "downloading").put("percent", 0))
            val (ok, err) = updateManager.downloadAndInstall(downloadUrl) { pct ->
                emit("update_progress", JSONObject().put("status", "downloading").put("percent", pct))
            }
            if (ok) {
                emit("update_progress", JSONObject().put("status", "ready").put("percent", 100))
            } else {
                emit("update_progress", JSONObject().put("status", "error").put("error", err ?: "Ошибка загрузки"))
                activity.runOnUiThread {
                    Toast.makeText(activity, err ?: "Ошибка загрузки обновления", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
