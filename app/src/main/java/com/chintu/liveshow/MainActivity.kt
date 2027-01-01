package com.chintu.liveshow

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {
    private lateinit var webView: WebView
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var selectedVoiceName: String = ""

    companion object {
        private const val REQ_PERMISSIONS = 101
        private const val REQ_MEDIA_PROJECTION = 202
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Request mic (and notifications on Android 13+)
        val perms = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            perms.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (perms.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, perms.toTypedArray(), REQ_PERMISSIONS)
        }

        ScreenRecordService.onStateChange = { state, msg ->
            val safeState = state.replace("'", "")
            val safeMsg = msg.replace("'", "").replace("\n", " ")
            runOnUiThread {
                webView.evaluateJavascript(
                    "window.onChintuRecState && window.onChintuRecState('$safeState', '$safeMsg')",
                    null
                )
            }
        }

        tts = TextToSpeech(this, this)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.allowFileAccess = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            webViewClient = WebViewClient()
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) {
                    runOnUiThread { request.grant(request.resources) }
                }
            }
            addJavascriptInterface(AndroidTtsBridge(), "AndroidTTS")
            loadUrl("file:///android_asset/chintu_game.html")
        }
        setContentView(webView)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val hi = Locale("hi", "IN")
            tts?.language = hi
            pickBestHindiVoice()
            tts?.setSpeechRate(0.92f)
            tts?.setPitch(1.24f)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    runOnUiThread {
                        webView.evaluateJavascript("window.onChintuSpeakStart && window.onChintuSpeakStart()", null)
                    }
                }
                override fun onDone(utteranceId: String?) {
                    runOnUiThread {
                        webView.evaluateJavascript("window.onChintuSpeakEnd && window.onChintuSpeakEnd()", null)
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    runOnUiThread {
                        webView.evaluateJavascript("window.onChintuSpeakEnd && window.onChintuSpeakEnd()", null)
                    }
                }
            })
            ttsReady = true
        }
    }

    private fun pickBestHindiVoice() {
        val voices = tts?.voices ?: return
        val hindiVoices = voices.filter { v -> v.locale.language.equals("hi", ignoreCase = true) }
        if (hindiVoices.isEmpty()) return

        val best: Voice = hindiVoices.maxByOrNull { v ->
            var score = v.quality
            val n = v.name.lowercase()
            if (n.contains("network") || n.contains("neural") || n.contains("wavenet")) score += 200
            if (n.contains("hid") || n.contains("hie") || n.contains("hia")) score += 40
            if (!v.isNetworkConnectionRequired) score += 10
            score
        } ?: hindiVoices.first()

        tts?.voice = best
        selectedVoiceName = best.name
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_MEDIA_PROJECTION) {
            if (resultCode == Activity.RESULT_OK && data != null) {
                val dm = resources.displayMetrics
                val isLand = dm.widthPixels > dm.heightPixels
                val w = if (isLand) 1280 else 720
                val h = if (isLand) 720 else 1280
                val svc = Intent(this, ScreenRecordService::class.java).apply {
                    action = ScreenRecordService.ACTION_START
                    putExtra(ScreenRecordService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(ScreenRecordService.EXTRA_RESULT_DATA, data)
                    putExtra(ScreenRecordService.EXTRA_WIDTH, w)
                    putExtra(ScreenRecordService.EXTRA_HEIGHT, h)
                    putExtra(ScreenRecordService.EXTRA_DPI, dm.densityDpi)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(svc)
                } else {
                    startService(svc)
                }
            } else {
                webView.evaluateJavascript(
                    "window.onChintuRecState && window.onChintuRecState('stopped', 'रिकॉर्डिंग कैंसल कर दी गई')",
                    null
                )
            }
        }
    }

    inner class AndroidTtsBridge {
        @JavascriptInterface
        fun speak(text: String) {
            if (!ttsReady) return
            runOnUiThread {
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "chintu_${System.currentTimeMillis()}")
            }
        }

        @JavascriptInterface
        fun stop() {
            runOnUiThread { tts?.stop() }
        }

        @JavascriptInterface
        fun hasNativeRecorder(): Boolean = true

        @JavascriptInterface
        fun isNativeRecording(): Boolean = ScreenRecordService.isRecording

        @JavascriptInterface
        fun startScreenRecord() {
            runOnUiThread {
                if (ScreenRecordService.isRecording) return@runOnUiThread
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                @Suppress("DEPRECATION")
                startActivityForResult(mpm.createScreenCaptureIntent(), REQ_MEDIA_PROJECTION)
            }
        }

        @JavascriptInterface
        fun stopScreenRecord() {
            runOnUiThread {
                val svc = Intent(this@MainActivity, ScreenRecordService::class.java).apply {
                    action = ScreenRecordService.ACTION_STOP
                }
                startService(svc)
            }
        }

        @JavascriptInterface
        fun openVoiceSettings() {
            runOnUiThread { runCatching { startActivity(Intent("com.android.settings.TTS_SETTINGS")) } }
        }

        @JavascriptInterface
        fun setPitchRate(pitch: Float, rate: Float) {
            runOnUiThread {
                tts?.setPitch(pitch.coerceIn(0.8f, 1.8f))
                tts?.setSpeechRate(rate.coerceIn(0.6f, 1.4f))
            }
        }

        @JavascriptInterface
        fun currentVoice(): String = selectedVoiceName

        @JavascriptInterface
        fun setOrientation(mode: String) {
            runOnUiThread {
                requestedOrientation = if (mode == "landscape") {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
            }
        }

        @JavascriptInterface
        fun openYouTubeLive() {
            runOnUiThread {
                val liveIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/live")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val ytLaunch = packageManager.getLaunchIntentForPackage("com.google.android.youtube")
                runCatching { startActivity(liveIntent) }
                    .onFailure { if (ytLaunch != null) runCatching { startActivity(ytLaunch) } }
            }
        }

        @JavascriptInterface
        fun checkUpdate() {
            Thread {
                try {
                    val conn = URL("https://api.github.com/repos/himleshkumar76-blip/ChintuLiveShow/releases/latest").openConnection() as HttpURLConnection
                    conn.setRequestProperty("Accept", "application/vnd.github+json")
                    conn.connectTimeout = 8000
                    conn.readTimeout = 8000
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        notifyJs("कोई नया अपडेट नहीं मिला (HTTP $code)")
                        return@Thread
                    }
                    val body = conn.inputStream.bufferedReader().readText()
                    val json = JSONObject(body)
                    val tag = json.optString("tag_name", "")
                    val assets = json.optJSONArray("assets")
                    var apkUrl = ""
                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val a = assets.getJSONObject(i)
                            if (a.optString("name").endsWith(".apk")) {
                                apkUrl = a.optString("browser_download_url")
                                break
                            }
                        }
                    }
                    val currentVer = packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.0"
                    if (apkUrl.isBlank()) {
                        notifyJs("रिलीज़ में APK फ़ाइल नहीं मिली!")
                        return@Thread
                    }
                    if (tag.contains(currentVer)) {
                        notifyJs("ऐप पहले से लेटेस्ट ($currentVer) है! ✅")
                        return@Thread
                    }
                    notifyJs("नया अपडेट $tag डाउनलोड हो रहा है...")
                    val apkFile = File(cacheDir, "chintu_update.apk")
                    URL(apkUrl).openStream().use { inp ->
                        apkFile.outputStream().use { out -> inp.copyTo(out) }
                    }
                    val uri: Uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", apkFile)
                    runOnUiThread {
                        val install = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, "application/vnd.android.package-archive")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        runCatching { startActivity(install) }
                    }
                    notifyJs("अपडेट तैयार! इंस्टॉल दबाएँ!")
                } catch (e: Exception) {
                    notifyJs("अपडेट चेक फेल: ${e.message ?: "इंटरनेट चेक करें"}")
                }
            }.start()
        }

        private fun notifyJs(msg: String) {
            val safe = msg.replace("'", "")
            runOnUiThread {
                webView.evaluateJavascript("window.onChintuUpdateMsg && window.onChintuUpdateMsg('$safe')", null)
            }
        }
    }


    override fun onPause() {
        super.onPause()
        // Stop speaking & pause background JS/BGM/animations when minimized
        tts?.stop()
        if (!ScreenRecordService.isRecording) {
            webView.onPause()
            webView.pauseTimers()
        }
        webView.evaluateJavascript("window.onChintuAppPause && window.onChintuAppPause()", null)
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        webView.resumeTimers()
        webView.evaluateJavascript("window.onChintuAppResume && window.onChintuAppResume()", null)
    }

    override fun onDestroy() {
        ScreenRecordService.onStateChange = null
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
