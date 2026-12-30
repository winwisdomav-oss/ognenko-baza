package ru.ognenko.pbase

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MediaCaptureHelper(private val activity: Activity) {

    private var pendingPhotoFile: File? = null
    private var recorder: MediaRecorder? = null
    private var currentAudioFile: File? = null
    private var audioStartTimeMs: Long = 0L

    fun createCameraIntent(): Intent? {
        val dir = File(activity.cacheDir, "camera_tmp").apply { mkdirs() }
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "photo_$ts.jpg")
        pendingPhotoFile = file
        val uri: Uri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            file
        )
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, uri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return if (intent.resolveActivity(activity.packageManager) != null) intent else null
    }

    /**
     * Reads captured camera photo, resizes to max 1600px on longest side, compresses to JPEG 0.86
     * (matching zwork-home mobile spec), and cleans up temp file.
     */
    fun processCapturedPhoto(): Pair<String, ByteArray>? {
        val f = pendingPhotoFile ?: return null
        if (!f.exists() || f.length() == 0L) return null
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, opts)
            val maxDim = 1600
            var sample = 1
            while (opts.outWidth / sample > maxDim * 2 || opts.outHeight / sample > maxDim * 2) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val raw = BitmapFactory.decodeFile(f.absolutePath, decodeOpts) ?: return null
            val scale = minOf(1.0f, maxDim.toFloat() / maxOf(raw.width, raw.height).toFloat())
            val finalBmp = if (scale < 1.0f) {
                val w = maxOf(1, (raw.width * scale).toInt())
                val h = maxOf(1, (raw.height * scale).toInt())
                Bitmap.createScaledBitmap(raw, w, h, true).also { raw.recycle() }
            } else {
                raw
            }
            val baos = ByteArrayOutputStream()
            finalBmp.compress(Bitmap.CompressFormat.JPEG, 86, baos)
            finalBmp.recycle()
            val name = f.name
            f.delete()
            pendingPhotoFile = null
            Pair(name, baos.toByteArray())
        } catch (_: Exception) {
            null
        }
    }

    fun startAudioRecording(): Boolean {
        stopAudioRecordingInternal(discard = true)
        return try {
            val dir = File(activity.filesDir, "captures").apply { mkdirs() }
            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val file = File(dir, "voice_$ts.m4a")
            currentAudioFile = file
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(activity)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            rec.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(96000)
                setAudioSamplingRate(44100)
                setOutputFile(file.absolutePath)
                prepare()
                start()
            }
            recorder = rec
            audioStartTimeMs = System.currentTimeMillis()
            true
        } catch (_: Exception) {
            stopAudioRecordingInternal(discard = true)
            false
        }
    }

    fun stopAudioRecording(): Triple<String, ByteArray, Long>? {
        val file = currentAudioFile ?: return null
        val durationSec = maxOf(1L, (System.currentTimeMillis() - audioStartTimeMs) / 1000L)
        stopAudioRecordingInternal(discard = false)
        if (!file.exists() || file.length() == 0L) return null
        val bytes = file.readBytes()
        val name = file.name
        file.delete()
        return Triple(name, bytes, durationSec)
    }

    fun cancelAudioRecording() {
        stopAudioRecordingInternal(discard = true)
    }

    private fun stopAudioRecordingInternal(discard: Boolean) {
        try {
            recorder?.apply {
                stop()
                release()
            }
        } catch (_: Exception) {
            try { recorder?.release() } catch (_: Exception) {}
        }
        recorder = null
        if (discard) {
            currentAudioFile?.delete()
            currentAudioFile = null
        }
    }

    fun openFileExternally(file: File): Boolean {
        return try {
            val uri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.fileprovider",
                file
            )
            val ext = file.extension.lowercase(Locale.US)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(intent, "Открыть файл"))
            true
        } catch (_: Exception) {
            false
        }
    }
}
