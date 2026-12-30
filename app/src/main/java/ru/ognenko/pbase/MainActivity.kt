package ru.ognenko.pbase

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Bundle
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var store: LocalVaultStore
    private lateinit var syncManager: SyncManager
    private lateinit var captureHelper: MediaCaptureHelper
    private lateinit var bridge: MobileBridge

    private val bgExecutor = Executors.newSingleThreadExecutor()

    private var pendingPhotoVault: String = "pbase"
    private var pendingPhotoCaption: String = ""
    private var pendingPhotoDraft: Boolean = false
    private var pendingAudioVault: String = "pbase"

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            if (results[Manifest.permission.CAMERA] == true) {
                startCameraIntentNow()
            } else {
                Toast.makeText(this, "Нужен доступ к камере для фото", Toast.LENGTH_SHORT).show()
            }
        }

    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startAudioNow()
            } else {
                emitToWebView("audio_state", JSONObject().put("recording", false).put("error", "Нет доступа к микрофону"))
                Toast.makeText(this, "Нужен доступ к микрофону для записи", Toast.LENGTH_SHORT).show()
            }
        }

    private val cameraResultLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                bgExecutor.execute {
                    val photo = captureHelper.processCapturedPhoto()
                    if (photo != null) {
                        val (name, rawBytes) = photo
                        val takenAt = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.US).format(Date())
                        val loc = getBestLocation()
                        val lat = loc?.latitude
                        val lon = loc?.longitude
                        val address = if (lat != null && lon != null) reverseGeocode(lat, lon) else ""
                        val bytes = stampPhoto(rawBytes, takenAt, lat, lon, address)

                        if (pendingPhotoDraft) {
                            val draftDir = File(cacheDir, "drafts").apply { mkdirs() }
                            val f = File(draftDir, "${System.currentTimeMillis()}_$name")
                            f.writeBytes(bytes)
                            val previewUrl = makePreviewDataUrl(bytes)
                            emitToWebView("draft_photo_added", JSONObject().apply {
                                put("ok", true)
                                put("tempPath", f.absolutePath)
                                put("filename", name)
                                put("size", bytes.size)
                                put("previewDataUrl", previewUrl)
                                put("takenAt", takenAt)
                                if (lat != null && lon != null) {
                                    put("lat", lat)
                                    put("lon", lon)
                                }
                                put("address", address)
                            })
                        } else {
                            val saved = store.queueInboxCapture(pendingPhotoVault, name, bytes, pendingPhotoCaption)
                            emitToWebView("capture_saved", saved.put("kind", "photo"))
                            if (store.authToken.isNotEmpty() || store.hasGDriveConfig()) {
                                val syncRes = syncManager.syncVault(pendingPhotoVault)
                                emitToWebView("sync_done", syncRes)
                            }
                        }
                    } else {
                        val ev = if (pendingPhotoDraft) "draft_photo_added" else "capture_saved"
                        emitToWebView(ev, JSONObject().put("ok", false).put("error", "Не удалось обработать фото"))
                    }
                }
            }
        }

    @SuppressLint("MissingPermission")
    private fun getBestLocation(): Location? {
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return null
        return try {
            val lm = getSystemService(LOCATION_SERVICE) as LocationManager
            val providers = lm.getProviders(true)
            var best: Location? = null
            for (p in providers) {
                val l = runCatching { lm.getLastKnownLocation(p) }.getOrNull() ?: continue
                if (best == null || l.time > best.time) {
                    best = l
                }
            }
            best
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun reverseGeocode(lat: Double, lon: Double): String {
        return try {
            if (!Geocoder.isPresent()) return ""
            val geocoder = Geocoder(this, Locale("ru", "RU"))
            val list = geocoder.getFromLocation(lat, lon, 1)
            val a = list?.firstOrNull() ?: return ""
            val parts = listOfNotNull(
                a.locality ?: a.subAdminArea,
                a.thoroughfare?.let { st -> if (a.featureName != null && a.featureName != st) "$st, ${a.featureName}" else st }
            ).distinct().filter { it.isNotBlank() }
            parts.joinToString(", ").take(90)
        } catch (_: Exception) {
            ""
        }
    }

    private fun stampPhoto(jpegBytes: ByteArray, takenAt: String, lat: Double?, lon: Double?, address: String): ByteArray {
        return try {
            val src = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size) ?: return jpegBytes
            val bmp = src.copy(Bitmap.Config.ARGB_8888, true)
            src.recycle()
            val canvas = Canvas(bmp)
            val lines = mutableListOf(takenAt)
            if (lat != null && lon != null) {
                lines.add(String.format(Locale.US, "%.5f, %.5f", lat, lon))
            }
            if (address.isNotBlank()) {
                lines.add(address)
            }
            val textSize = (bmp.width * 0.024f).coerceIn(22f, 44f)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                this.textSize = textSize
                isFakeBoldText = true
                setShadowLayer(2f, 1f, 1f, Color.BLACK)
            }
            val padX = textSize * 0.7f
            val padY = textSize * 0.55f
            val lineH = textSize * 1.28f
            val maxW = lines.maxOf { paint.measureText(it) }
            val boxW = maxW + padX * 2
            val boxH = lines.size * lineH + padY * 1.6f
            val margin = (bmp.width * 0.02f).coerceAtLeast(16f)
            val rect = RectF(
                bmp.width - boxW - margin,
                bmp.height - boxH - margin,
                bmp.width - margin,
                bmp.height - margin
            )
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(150, 18, 18, 18)
            }
            canvas.drawRoundRect(rect, 12f, 12f, bgPaint)
            var y = rect.top + padY + textSize * 0.85f
            for (line in lines) {
                canvas.drawText(line, rect.left + padX, y, paint)
                y += lineH
            }
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
            bmp.recycle()
            out.toByteArray()
        } catch (_: Exception) {
            jpegBytes
        }
    }

    private fun makePreviewDataUrl(jpegBytes: ByteArray): String {
        return try {
            val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
            val bmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, opts) ?: return ""
            val maxW = 320
            val scaled = if (bmp.width > maxW) {
                val h = (bmp.height.toFloat() * maxW / bmp.width).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(bmp, maxW, h, true).also { bmp.recycle() }
            } else bmp
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 76, out)
            scaled.recycle()
            "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (_: Exception) {
            ""
        }
    }

    private val qrScanLauncher =
        registerForActivityResult(ScanContract()) { result ->
            val raw = result.contents
            if (raw.isNullOrBlank()) {
                return@registerForActivityResult
            }
            bgExecutor.execute {
                val res = store.applyCompactQrPayload(raw)
                emitToWebView("gdrive_config_result", res)
                if (res.optBoolean("ok", false)) {
                    val syncRes = syncManager.syncVault(store.activeVault) { phase, done, total ->
                        emitToWebView("sync_progress", JSONObject().put("phase", phase).put("done", done).put("total", total))
                    }
                    emitToWebView("sync_done", syncRes)
                }
            }
        }

    fun launchQrScanner() {
        val opts = ScanOptions().apply {
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt("Наведите камеру на QR-код в окне «Телефон» на ПК")
            setBeepEnabled(false)
            setOrientationLocked(true)
        }
        qrScanLauncher.launch(opts)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        store = LocalVaultStore(this)
        syncManager = SyncManager(store)
        captureHelper = MediaCaptureHelper(this)
        bridge = MobileBridge(this, store, syncManager)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.textZoom = 100
            overScrollMode = WebView.OVER_SCROLL_NEVER

            addJavascriptInterface(bridge, "OgnenkoNative")

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return false
                    return when (uri.scheme) {
                        "tel", "mailto" -> {
                            try { startActivity(Intent(Intent.ACTION_VIEW, uri)) } catch (_: Exception) {}
                            true
                        }
                        "http", "https" -> {
                            try { startActivity(Intent(Intent.ACTION_VIEW, uri)) } catch (_: Exception) {}
                            true
                        }
                        else -> false
                    }
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true
            }
        }

        setContentView(webView)
        applySystemBarTheme(store.theme)
        webView.loadUrl("file:///android_asset/mobile/index.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript("window.__onAndroidBack ? window.__onAndroidBack() : false") { res ->
                    if (res != "true") {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        // Auto-sync on app open/resume if paired (Google Drive or PC) and > 2 min since last sync
        val canSync = store.hasGDriveConfig() || (store.authToken.isNotEmpty() && store.serverUrl.isNotEmpty())
        if (store.autoSyncOnOpen && canSync) {
            val lastTs = store.getLastSyncTs(store.activeVault)
            if (System.currentTimeMillis() - lastTs > 120_000L) {
                bgExecutor.execute {
                    val res = syncManager.syncVault(store.activeVault) { phase, done, total ->
                        emitToWebView("sync_progress", JSONObject().put("phase", phase).put("done", done).put("total", total))
                    }
                    emitToWebView("sync_done", res)
                }
            }
        }
    }

    fun applySystemBarTheme(theme: String) {
        runOnUiThread {
            val isDark = theme == "dark"
            val barColor = when (theme) {
                "dark" -> Color.parseColor("#1A1916")
                "gray" -> Color.parseColor("#ECEEF2")
                "gray-mica" -> Color.parseColor("#DFE3E9")
                else -> Color.parseColor("#F2EFE7")
            }
            val navColor = when (theme) {
                "dark" -> Color.parseColor("#21201D")
                "gray" -> Color.parseColor("#F5F6F8")
                "gray-mica" -> Color.parseColor("#ECEEF2")
                else -> Color.parseColor("#FAF9F5")
            }
            window.statusBarColor = barColor
            window.navigationBarColor = navColor
            val ctrl = WindowInsetsControllerCompat(window, window.decorView)
            ctrl.isAppearanceLightStatusBars = !isDark
            ctrl.isAppearanceLightNavigationBars = !isDark
        }
    }

    fun emitToWebView(eventName: String, payload: JSONObject) {
        val safeEvent = JSONObject.quote(eventName)
        val safePayload = payload.toString()
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript(
                    "if (window.__onNativeEvent) window.__onNativeEvent($safeEvent, $safePayload);",
                    null
                )
            }
        }
    }

    fun launchCameraCapture(vault: String, caption: String, toDraft: Boolean = false) {
        pendingPhotoVault = vault
        pendingPhotoCaption = caption
        pendingPhotoDraft = toDraft
        val hasCam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val hasLoc = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (hasCam && hasLoc) {
            startCameraIntentNow()
        } else {
            val req = mutableListOf<String>()
            if (!hasCam) req.add(Manifest.permission.CAMERA)
            if (!hasLoc) {
                req.add(Manifest.permission.ACCESS_FINE_LOCATION)
                req.add(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
            cameraPermissionLauncher.launch(req.toTypedArray())
        }
    }

    private fun startCameraIntentNow() {
        val intent = captureHelper.createCameraIntent()
        if (intent != null) {
            cameraResultLauncher.launch(intent)
        } else {
            Toast.makeText(this, "Камера недоступна на устройстве", Toast.LENGTH_SHORT).show()
        }
    }

    fun startAudioCapture(vault: String) {
        pendingAudioVault = vault
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startAudioNow()
        } else {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun startAudioNow() {
        val started = captureHelper.startAudioRecording()
        emitToWebView("audio_state", JSONObject().put("recording", started))
        if (!started) {
            Toast.makeText(this, "Не удалось начать запись аудио", Toast.LENGTH_SHORT).show()
        }
    }

    fun stopAudioToDraft() {
        bgExecutor.execute {
            val res = captureHelper.stopAudioRecording()
            emitToWebView("audio_state", JSONObject().put("recording", false))
            if (res != null) {
                val (name, bytes, durationSec) = res
                val draftDir = File(cacheDir, "drafts").apply { mkdirs() }
                val f = File(draftDir, "${System.currentTimeMillis()}_$name")
                f.writeBytes(bytes)
                emitToWebView("draft_audio_added", JSONObject().apply {
                    put("ok", true)
                    put("tempPath", f.absolutePath)
                    put("filename", name)
                    put("durationSec", durationSec)
                    put("size", bytes.size)
                })
            } else {
                emitToWebView("draft_audio_added", JSONObject().put("ok", false).put("error", "Запись слишком короткая"))
            }
        }
    }

    fun stopAudioCapture(vault: String, caption: String) {
        val v = if (vault.isBlank()) pendingAudioVault else vault
        bgExecutor.execute {
            val res = captureHelper.stopAudioRecording()
            emitToWebView("audio_state", JSONObject().put("recording", false))
            if (res != null) {
                val (name, bytes, durationSec) = res
                val saved = store.queueInboxCapture(v, name, bytes, caption)
                saved.put("kind", "audio").put("durationSec", durationSec)
                emitToWebView("capture_saved", saved)
                if (store.authToken.isNotEmpty()) {
                    val syncRes = syncManager.syncVault(v)
                    emitToWebView("sync_done", syncRes)
                }
            }
        }
    }

    fun cancelAudioCapture() {
        captureHelper.cancelAudioRecording()
        emitToWebView("audio_state", JSONObject().put("recording", false).put("cancelled", true))
    }

    fun openCachedFile(file: File): Boolean = captureHelper.openFileExternally(file)

    override fun onDestroy() {
        captureHelper.cancelAudioRecording()
        super.onDestroy()
    }
}
