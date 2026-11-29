
package com.example.yallaquicksend

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import java.util.Locale

/**
 * HostVoiceService
 *
 * Voice recognition ka pehla version.
 * Note: SpeechRecognizer aam tor par microphone input use karta hai;
 * doosri app ka internal audio automatically capture nahi karta.
 */
class HostVoiceService(
    context: Context,
    private val onWordsRecognized: (String) -> Unit,
    private val onStatusChanged: (String) -> Unit = {}
) {

    private val appContext = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var enabled = false

    fun isAvailable(): Boolean {
        return SpeechRecognizer.isRecognitionAvailable(appContext)
    }

    fun start() {
        if (enabled) return

        if (!isAvailable()) {
            onStatusChanged("Speech recognition available nahi hai")
            return
        }

        enabled = true

        try {
            if (recognizer == null) {
                recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
                recognizer?.setRecognitionListener(listener)
            }

            startListening()
        } catch (e: Exception) {
            Log.e(TAG, "Recognition start failed", e)
            onStatusChanged("Voice recognition start nahi hui")
            stop()
        }
    }

    private fun startListening() {
        if (!enabled || listening) return

        val speechRecognizer = recognizer ?: return

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.US.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-US")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
        }

        try {
            listening = true
            speechRecognizer.startListening(intent)
            onStatusChanged("Voice recognition ON")
        } catch (e: Exception) {
            listening = false
            Log.e(TAG, "Listening failed", e)
            onStatusChanged("Listening start nahi hui")
        }
    }

    fun stop() {
        enabled = false
        listening = false

        try {
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (e: Exception) {
            Log.w(TAG, "Recognizer cleanup failed", e)
        }

        recognizer = null
        onStatusChanged("Voice recognition OFF")
    }

    private val listener = object : RecognitionListener {

        override fun onReadyForSpeech(params: Bundle?) {
            onStatusChanged("Sun raha hai...")
        }

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) = Unit

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            listening = false
        }

        override fun onError(error: Int) {
            listening = false

            if (!enabled) return

            Log.d(TAG, "Recognition error: $error")

            // Network/no-match errors par limited delay ke baad dobara suno.
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (enabled && !listening) {
                    startListening()
                }
            }, 700L)
        }

        override fun onResults(results: Bundle?) {
            listening = false

            val candidates = results?.getStringArrayList(
                SpeechRecognizer.RESULTS_RECOGNITION
            ).orEmpty()

            val best = candidates.firstOrNull().orEmpty()
            val cleaned = cleanEnglishWordsAndDigits(best)

            if (cleaned.isNotEmpty()) {
                onWordsRecognized(cleaned)
            }

            if (enabled) {
                startListening()
            }
        }

        override fun onPartialResults(partialResults: Bundle?) = Unit

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    /**
     * English speech ko words/numbers mein normalize karta hai.
     * Spoken digit words ko contiguous digits banata hai.
     * Urdu script ko output mein shamil nahi karta.
     */
    private fun cleanEnglishWordsAndDigits(input: String): String {
        val tokens = input
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9'\\s-]"), " ")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }

        val output = StringBuilder()

        for (token in tokens) {
            val digit = when (token.trim('-', '\'')) {
                "zero", "oh" -> "0"
                "one", "won" -> "1"
                "two", "to", "too" -> "2"
                "three" -> "3"
                "four", "for" -> "4"
                "five" -> "5"
                "six" -> "6"
                "seven" -> "7"
                "eight", "ate" -> "8"
                "nine" -> "9"
                else -> null
            }

            if (digit != null) {
                output.append(digit)
            } else if (token.all { it.isDigit() }) {
                output.append(token)
            } else if (token.all { it in 'a'..'z' || it == '\'' || it == '-' }) {
                output.append(token)
            }
        }

        return output.toString()
    }

    companion object {
        private const val TAG = "HostVoiceService"
    }
}
