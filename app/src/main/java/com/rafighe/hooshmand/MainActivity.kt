package com.rafighe.hooshmand

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import java.io.FileOutputStream
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var audioTrack: AudioTrack? = null
    private var tts: OfflineTts? = null
    private var isTtsReady = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // گرفتن مجوز میکروفون
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                1001
            )
        }

        // راه‌اندازی موتور آفلاین Sherpa-ONNX در پس‌زمینه
        thread {
            initOfflineTts()
        }

        webView = WebView(this)
        setContentView(webView)

        val settings: WebSettings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.allowFileAccess = true
        settings.allowContentAccess = true

        webView.webViewClient = WebViewClient()
        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    request.grant(request.resources)
                }
            }
        }

        // پل ارتباطی بین فایل HTML و اندروید
        webView.addJavascriptInterface(AndroidTTSBridge(), "AndroidTTS")

        // بارگذاری بازی از پوشه assets
        webView.loadUrl("file:///android_asset/index.html")
    }

    private fun initOfflineTts() {
        try {
            val modelDir = File(filesDir, "model")
            if (!modelDir.exists()) modelDir.mkdirs()

            val modelFile = File(modelDir, "fa_IR-amir-medium.onnx")
            val jsonFile = File(modelDir, "fa_IR-amir-medium.onnx.json")

            // کپی کردن مدل از assets به حافظه داخلی در صورت وجود نداشتن
            if (!modelFile.exists()) {
                copyAssetToFile("model/fa_IR-amir-medium.onnx", modelFile)
            }
            if (!jsonFile.exists()) {
                copyAssetToFile("model/fa_IR-amir-medium.onnx.json", jsonFile)
            }

            val vitsConfig = OfflineTtsVitsModelConfig(
                model = modelFile.absolutePath,
                tokens = "",
                dataDir = modelDir.absolutePath
            )

            val modelConfig = OfflineTtsModelConfig(
                vits = vitsConfig,
                numThreads = 2,
                debug = false
            )

            val ttsConfig = OfflineTtsConfig(model = modelConfig)
            tts = OfflineTts(assetManager = null, config = ttsConfig)
            isTtsReady = true
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun copyAssetToFile(assetPath: String, outFile: File) {
        assets.open(assetPath).use { input ->
            FileOutputStream(outFile).use { output ->
                input.copyTo(output)
            }
        }
    }

    inner class AndroidTTSBridge {
        @JavascriptInterface
        fun speak(text: String) {
            if (!isTtsReady || tts == null || text.isBlank()) return

            thread {
                try {
                    stop()
                    val audio = tts!!.generate(text = text, sid = 0, speed = 1.0f)
                    val sampleRate = audio.sampleRate
                    val samples = audio.samples

                    val minBufferSize = AudioTrack.getMinBufferSize(
                        sampleRate,
                        AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_FLOAT
                    )

                    audioTrack = AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                                .setSampleRate(sampleRate)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build()
                        )
                        .setBufferSizeInBytes(maxOf(minBufferSize, samples.size * 4))
                        .setTransferMode(AudioTrack.MODE_STATIC)
                        .build()

                    audioTrack?.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
                    audioTrack?.play()
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }

        @JavascriptInterface
        fun stop() {
            try {
                audioTrack?.stop()
                audioTrack?.release()
                audioTrack = null
            } catch (_: Exception) {
            }
        }
    }

    override fun onDestroy() {
        try {
            audioTrack?.stop()
            audioTrack?.release()
            audioTrack = null
            tts?.release()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }
}
