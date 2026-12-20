package io.deepseekharness.mobile.accessibility

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/** One tap, one utterance. Recognition fills an editable draft and never starts an action. */
internal class GuideVoice(
    private val context: Context,
    private val callback: (String?) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var active: SpeechRecognizer? = null
    private val timeout = Runnable { finish(null) }
    val listening get() = active != null

    fun cancel() {
        val previous = active
        active = null
        handler.removeCallbacks(timeout)
        previous?.let {
            runCatching { it.cancel() }
            runCatching { it.destroy() }
        }
    }

    private fun finish(value: String?) {
        cancel()
        callback(value?.trim()?.takeIf { it.isNotBlank() && it.length <= FreefallProtocol.MAX_COMMAND })
    }

    fun start() {
        cancel()
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            finish(null)
            return
        }
        try {
            val local = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            val recognizer = if (local && Build.VERSION.SDK_INT >= 31)
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)
            active = recognizer
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onError(error: Int) { if (active === recognizer) finish(null) }
                override fun onResults(results: Bundle?) {
                    if (active === recognizer) finish(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull())
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            handler.postDelayed(timeout, 12_000)
            recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            })
        } catch (_: Exception) {
            finish(null)
        }
    }
}
