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
    @Volatile
    private var isStopped = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                1001
            )
        }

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

        webView.addJavascriptInterface(AndroidTTSBridge(), "AndroidTTS")
        webView.loadUrl("file:///android_asset/index.html")
    }

    private fun initOfflineTts() {
        try {
            val modelDir = File(filesDir, "model")
            if (!modelDir.exists()) {
                copyAssetFolder("model", modelDir)
            }

            val modelFile = File(modelDir, "fa_IR-magnoliasis-medium.onnx")
         
            val tokensFile = File(modelDir, "tokens.txt")
            val espeakDir = File(modelDir, "espeak-ng-data")

            if (!modelFile.exists() || !tokensFile.exists() || !espeakDir.exists()) {
                modelDir.deleteRecursively()
                copyAssetFolder("model", modelDir)
            }

            val vitsConfig = OfflineTtsVitsModelConfig(
                model = modelFile.absolutePath,
                tokens = tokensFile.absolutePath,
                dataDir = espeakDir.absolutePath
            )

            val modelConfig = OfflineTtsModelConfig(
                vits = vitsConfig,
                numThreads = 4,
                debug = false
            )

            val ttsConfig = OfflineTtsConfig(model = modelConfig)
            tts = OfflineTts(assetManager = null, config = ttsConfig)
            isTtsReady = true
        } catch (e: Throwable) {
            e.printStackTrace()
            isTtsReady = false
        }
    }

    private fun copyAssetFolder(assetPath: String, outDir: File) {
        val list = assets.list(assetPath) ?: return
        if (list.isEmpty()) {
            outDir.parentFile?.mkdirs()
            assets.open(assetPath).use { input ->
                FileOutputStream(outDir).use { output ->
                    input.copyTo(output)
                }
            }
        } else {
            if (!outDir.exists()) outDir.mkdirs()
            for (name in list) {
                copyAssetFolder("$assetPath/$name", File(outDir, name))
            }
        }
    }

    inner class AndroidTTSBridge {
        @JavascriptInterface
        fun speak(text: String, speed: Float = 1.0f, pitch: Float = 1.0f) {
            if (!isTtsReady || tts == null || text.isBlank()) return

            thread {
                try {
                    stop()
                    isStopped = false

                    val safeSpeed = speed.coerceIn(0.5f, 2.0f)
                    val safePitch = pitch.coerceIn(0.8f, 1.8f)
                    val baseSampleRate = tts?.sampleRate() ?: 22050
                    val playbackSampleRate = (baseSampleRate * safePitch).toInt()

                    val minBufferSize = AudioTrack.getMinBufferSize(
                        playbackSampleRate,
                        AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_FLOAT
                    )

                    val track = AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                                .setSampleRate(playbackSampleRate)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build()
                        )
                        .setBufferSizeInBytes(maxOf(minBufferSize * 2, 16384))
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build()

                    audioTrack = track
                    track.play()

                    // پخش لحظه‌ای (Streaming): به محض آماده شدن اولین کلمات، بلافاصله پخش می‌شود
                    tts?.generateWithCallback(
                        text = text,
                        sid = 0,
                        speed = safeSpeed
                    ) { samples ->
                        if (isStopped) {
                            0
                        } else {
                            if (samples.isNotEmpty()) {
                                track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
                            }
                            1
                        }
                    }
                } catch (e: Throwable) {
                    e.printStackTrace()
                }
            }
        }

        @JavascriptInterface
        fun stop() {
            isStopped = true
            try {
                audioTrack?.pause()
                audioTrack?.flush()
                audioTrack?.stop()
                audioTrack?.release()
                audioTrack = null
            } catch (_: Throwable) {
            }
        }
    }

    override fun onDestroy() {
        isStopped = true
        try {
            audioTrack?.stop()
            audioTrack?.release()
            audioTrack = null
            tts?.release()
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }
}
