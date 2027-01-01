package com.chintu.liveshow

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ScreenRecordService : Service() {

    companion object {
        const val ACTION_START = "com.chintu.liveshow.ACTION_START_REC"
        const val ACTION_STOP = "com.chintu.liveshow.ACTION_STOP_REC"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_WIDTH = "rec_width"
        const val EXTRA_HEIGHT = "rec_height"
        const val EXTRA_DPI = "rec_dpi"

        private const val CHANNEL_ID = "chintu_rec_channel"
        private const val NOTIF_ID = 701

        @Volatile
        var isRecording: Boolean = false

        var onStateChange: ((state: String, message: String) -> Unit)? = null
    }

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var mediaRecorder: MediaRecorder? = null
    private var tempFile: File? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (isRecording) return START_NOT_STICKY
                startForegroundSafe()
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                val width = intent.getIntExtra(EXTRA_WIDTH, 720).let { if (it % 2 != 0) it - 1 else it }
                val height = intent.getIntExtra(EXTRA_HEIGHT, 1280).let { if (it % 2 != 0) it - 1 else it }
                val dpi = intent.getIntExtra(EXTRA_DPI, resources.displayMetrics.densityDpi)

                if (resultCode == Activity.RESULT_OK && resultData != null) {
                    beginRecording(resultCode, resultData, width, height, dpi)
                } else {
                    emitState("error", "रिकॉर्डिंग अनुमति नहीं मिली!")
                    stopSelf()
                }
            }
            ACTION_STOP -> {
                stopRecordingAndSave()
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundSafe() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Screen Recording",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
        val stopIntent = Intent(this, ScreenRecordService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("शेरू & चिंटू रिकॉर्डिंग चालू है")
            .setContentText("रोकने और गैलरी में सेव करने के लिए Stop दबाएँ")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop & Save", stopPending)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun beginRecording(resultCode: Int, data: Intent, width: Int, height: Int, dpi: Int) {
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mp = mpm.getMediaProjection(resultCode, data) ?: run {
                emitState("error", "MediaProjection शुरू नहीं हुआ!")
                stopSelf()
                return
            }
            mediaProjection = mp

            // Required on Android 14+ before calling createVirtualDisplay
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    if (isRecording) stopRecordingAndSave()
                }
            }, null)

            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val outFile = File(cacheDir, "chintu_${stamp}.mp4")
            tempFile = outFile

            val hasMic = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }

            if (hasMic) {
                rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            }
            rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setOutputFile(outFile.absolutePath)
            rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            rec.setVideoSize(width, height)
            rec.setVideoFrameRate(30)
            rec.setVideoEncodingBitRate(4 * 1024 * 1024)
            if (hasMic) {
                rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                rec.setAudioEncodingBitRate(128000)
                rec.setAudioSamplingRate(44100)
            }
            rec.prepare()
            mediaRecorder = rec

            virtualDisplay = mp.createVirtualDisplay(
                "ChintuLiveDisplay",
                width,
                height,
                dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                rec.surface,
                null,
                null
            )
            rec.start()
            isRecording = true
            emitState("recording", "🔴 रिकॉर्डिंग चालू है!")
        } catch (e: Exception) {
            cleanup()
            emitState("error", "रिकॉर्डिंग शुरू नहीं हुई: ${e.message ?: "error"}")
            stopSelf()
        }
    }

    private fun stopRecordingAndSave() {
        val file = tempFile
        if (!isRecording) {
            cleanup()
            stopSelf()
            return
        }
        isRecording = false
        try {
            mediaRecorder?.stop()
        } catch (_: Exception) {
        }
        cleanup()

        val savedName = if (file != null && file.exists() && file.length() > 1024L) {
            saveVideoToGallery(file)
        } else {
            null
        }
        runCatching { file?.delete() }

        if (savedName != null) {
            emitState("saved", "✅ वीडियो Gallery में सेव हो गया! ($savedName)")
        } else {
            emitState("error", "वीडियो सेव नहीं हो पाया, फिर से कोशिश करें!")
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun saveVideoToGallery(src: File): String? {
        val fileName = src.name
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/ChintuLiveShow")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
                contentResolver.openOutputStream(uri)?.use { out ->
                    src.inputStream().use { inp -> inp.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
                "Movies/ChintuLiveShow/$fileName"
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "ChintuLiveShow")
                dir.mkdirs()
                val dest = File(dir, fileName)
                src.copyTo(dest, overwrite = true)
                dest.absolutePath
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun cleanup() {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { mediaRecorder?.reset() }
        runCatching { mediaRecorder?.release() }
        mediaRecorder = null
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
    }

    private fun emitState(state: String, msg: String) {
        onStateChange?.invoke(state, msg)
    }

    override fun onDestroy() {
        if (isRecording) {
            isRecording = false
            runCatching { mediaRecorder?.stop() }
        }
        cleanup()
        super.onDestroy()
    }
}
