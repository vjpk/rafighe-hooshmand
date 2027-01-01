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
import android.widget.Toast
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
    private val audioLock = Any()
    private var audioTrack: AudioTrack? = null
    private var tts: OfflineTts? = null
    @Volatile
    private var isTtsReady = false
    @Volatile
    private var speakSessionId = 0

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

    private fun showToast(msg: String) {
        runOnUiThread {
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun initOfflineTts() {
        try {
            val modelDir = File(filesDir, "model")
            val modelFile = File(modelDir, "fa_IR-amir-medium.onnx")
            val tokensFile = File(modelDir, "tokens.txt")
            val espeakDir = File(modelDir, "espeak-ng-data")

            if (!modelDir.exists() || !modelFile.exists() || !tokensFile.exists() || !espeakDir.exists()) {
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
                numThreads = 2,
                debug = false
            )

            val ttsConfig = OfflineTtsConfig(model = modelConfig)
            tts = OfflineTts(assetManager = null, config = ttsConfig)
            isTtsReady = true
        } catch (e: Throwable) {
            e.printStackTrace()
            isTtsReady = false
            showToast("TTS Init Error: ${e.message}")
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

    private fun releaseAudioTrackLocked() {
        try {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.stop()
        } catch (_: Throwable) {
        }
        try {
            audioTrack?.release()
        } catch (_: Throwable) {
        }
        audioTrack = null
    }

    inner class AndroidTTSBridge {
        @JavascriptInterface
        fun speak(text: String, speed: Float = 1.0f, pitch: Float = 1.0f) {
            if (!isTtsReady || tts == null || text.isBlank()) return

            val currentSession = ++speakSessionId

            thread {
                try {
                    val safeSpeed = speed.coerceIn(0.5f, 2.0f)
                    val safePitch = pitch.coerceIn(0.8f, 1.8f)

                    val audio = tts?.generate(
                        text = text,
                        sid = 0,
                        speed = safeSpeed
                    ) ?: return@thread

                    if (currentSession != speakSessionId || audio.samples.isEmpty()) return@thread

                    val playbackSampleRate = (audio.sampleRate * safePitch).toInt()
                    val bufferSizeInBytes = audio.samples.size * 4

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
                        .setBufferSizeInBytes(bufferSizeInBytes)
                        .setTransferMode(AudioTrack.MODE_STATIC)
                        .build()

                    synchronized(audioLock) {
                        if (currentSession != speakSessionId) {
                            track.release()
                            return@thread
                        }
                        releaseAudioTrackLocked()
                        audioTrack = track
                        track.write(audio.samples, 0, audio.samples.size, AudioTrack.WRITE_BLOCKING)
                        track.play()
                    }
                } catch (e: Throwable) {
                    e.printStackTrace()
                    showToast("Speak Error: ${e.message}")
                }
            }
        }

        @JavascriptInterface
        fun stop() {
            speakSessionId++
            synchronized(audioLock) {
                releaseAudioTrackLocked()
            }
        }
    }

    override fun onDestroy() {
        speakSessionId++
        synchronized(audioLock) {
            releaseAudioTrackLocked()
        }
        try {
            tts?.release()
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }
}
