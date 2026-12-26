// Copyright 2027 by Adsumsoft. Licensed under CC BY-NC 4.0, see LICENSE.
// Provided as is, without warranty or liability, see DISCLAIMER.md.

package app.gruevision

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What came of listening for a question. */
sealed interface Heard {
    data class Question(val text: String) : Heard

    /** Silence, noise, or speech that could not be understood. */
    data object Nothing : Heard

    /** The phone could listen, but has no offline data for this language. */
    data object LanguageMissing : Heard

    /** The phone has no speech recognition at all. */
    data object Unavailable : Heard
}

/** Short sounds that tell the user what is going on. */
enum class Cue {
    /** A photo was taken. */
    SHUTTER,
    /** Still thinking. Repeated until there is something to say. */
    WORKING,
    /** The user can start talking. */
    LISTENING,
}

/**
 * The app's mouth and ears. Call it from the main thread.
 *
 * It is an interface so that [AssistantViewModel] can be tested without a phone.
 */
interface Voice {
    /** True while something is being spoken or is waiting to be. */
    val speaking: StateFlow<Boolean>

    /** False if this phone cannot speak. The screen then relies on TalkBack. */
    val canSpeak: StateFlow<Boolean>

    /** Speaks [text] after anything already queued. */
    fun speak(text: String)
    /** Stops at once and forgets everything queued. */
    fun stopSpeaking()

    /** Listens for one question and reports the result exactly once, unless cancelled. */
    fun listen(onHeard: (Heard) -> Unit)

    /** The user has finished talking. */
    fun finishListening()
    /** Stops listening without reporting a result. */
    fun cancelListening()

    fun play(cue: Cue)

    /** Frees the speech services. This object cannot be used afterwards. */
    fun release()
}

/** [Voice] built on Android's own text-to-speech and speech recognition. */
class TtsSttManager(context: Context, private val locale: Locale) : Voice {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    override val speaking = MutableStateFlow(false)
    override val canSpeak = MutableStateFlow(true)

    // ---- Speaking ----

    /** Android starts the speech engine in the background. Until then, texts go in [waiting]. */
    private var ttsReady = false
    private var released = false
    private val waiting = mutableListOf<String>()
    /** Ids of the texts given to the engine and not yet spoken. */
    private val queued = mutableSetOf<String>()
    private var nextId = 0

    private val tts: TextToSpeech = TextToSpeech(this.context) { status ->
        // Posted, because some engines call back before the constructor has returned.
        main.post { onTtsReady(status == TextToSpeech.SUCCESS) }
    }

    private fun onTtsReady(success: Boolean) {
        if (released) return
        if (!success || tts.setLanguage(locale) < TextToSpeech.LANG_AVAILABLE) {
            canSpeak.value = false
            waiting.clear()
            speaking.value = false
            return
        }
        preferOfflineVoice()
        // The media stream, so that the phone's volume keys control it.
        tts.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) = Unit
            override fun onDone(id: String) = finished(id)
            override fun onStop(id: String, interrupted: Boolean) = finished(id)
            override fun onError(id: String, errorCode: Int) = finished(id)

            @Deprecated("Deprecated in Java")
            override fun onError(id: String) = finished(id)
        })
        ttsReady = true
        waiting.forEach(::enqueue)
        waiting.clear()
    }

    /** Some phones default to a voice that needs the internet. Switch to the best one that does not. */
    private fun preferOfflineVoice() {
        if (tts.voice?.isNetworkConnectionRequired != true) return
        tts.voices.orEmpty()
            .filter { !it.isNetworkConnectionRequired && it.locale.language == locale.language }
            .maxByOrNull { (if (it.locale.country == locale.country) 1000 else 0) + it.quality }
            ?.let { tts.voice = it }
    }

    override fun speak(text: String) {
        if (released || !canSpeak.value) return
        speaking.value = true
        if (ttsReady) enqueue(text) else waiting += text
    }

    private fun enqueue(text: String) {
        val id = (nextId++).toString()
        queued += id
        if (tts.speak(text, TextToSpeech.QUEUE_ADD, null, id) != TextToSpeech.SUCCESS) finished(id)
    }

    /** The engine calls this on its own thread, so the work moves to the main thread. */
    private fun finished(id: String) {
        main.post {
            queued -= id
            if (queued.isEmpty() && waiting.isEmpty()) speaking.value = false
        }
    }

    override fun stopSpeaking() {
        waiting.clear()
        queued.clear()
        if (ttsReady) tts.stop()
        speaking.value = false
    }

    // ---- Listening ----

    /** The current session. Late callbacks from older sessions are recognised by comparing with it. */
    private var recognizer: SpeechRecognizer? = null
    private var onHeard: ((Heard) -> Unit)? = null

    override fun listen(onHeard: (Heard) -> Unit) {
        cancelListening()
        this.onHeard = onHeard
        when {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context) -> startListening(onDevice = true)
            SpeechRecognizer.isRecognitionAvailable(context) -> startListening(onDevice = false)
            else -> heard(Heard.Unavailable)
        }
    }

    /**
     * @param onDevice true for the recognizer that is guaranteed to stay offline. False for the
     *   phone's ordinary one, which is asked to stay offline but may not.
     */
    private fun startListening(onDevice: Boolean) {
        recognizer?.destroy()
        val session = if (onDevice) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }
        recognizer = session
        val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        session.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle) {
                if (recognizer !== session) return
                val text = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim()
                heard(if (text.isNullOrEmpty()) Heard.Nothing else Heard.Question(text))
            }

            override fun onError(error: Int) {
                if (recognizer !== session) return
                val languageMissing = error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                    error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
                when {
                    languageMissing && onDevice -> {
                        // Ask Android to fetch the language for next time, and meanwhile use the
                        // phone's ordinary recognizer.
                        if (Build.VERSION.SDK_INT >= 33) session.triggerModelDownload(request)
                        if (SpeechRecognizer.isRecognitionAvailable(context)) {
                            startListening(onDevice = false)
                        } else {
                            heard(Heard.LanguageMissing)
                        }
                    }
                    languageMissing -> heard(Heard.LanguageMissing)
                    error == SpeechRecognizer.ERROR_NETWORK ||
                        error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ||
                        error == SpeechRecognizer.ERROR_SERVER -> heard(Heard.LanguageMissing)
                    else -> heard(Heard.Nothing)
                }
            }

            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        session.startListening(request)
    }

    /** Ends the session and reports [result]. */
    private fun heard(result: Heard) {
        val callback = onHeard
        cancelListening()
        callback?.invoke(result)
    }

    override fun finishListening() {
        recognizer?.stopListening()
    }

    override fun cancelListening() {
        onHeard = null
        recognizer?.destroy()
        recognizer = null
    }

    // ---- Sounds ----

    /** Null when the phone has no free audio track, which must not stop the app. */
    private val tones: ToneGenerator? =
        runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 70) }.getOrNull()

    override fun play(cue: Cue) {
        when (cue) {
            Cue.SHUTTER -> tones?.startTone(ToneGenerator.TONE_PROP_ACK, 150)
            Cue.WORKING -> tones?.startTone(ToneGenerator.TONE_PROP_BEEP, 40)
            Cue.LISTENING -> tones?.startTone(ToneGenerator.TONE_PROP_PROMPT, 120)
        }
    }

    override fun release() {
        released = true
        cancelListening()
        stopSpeaking()
        tts.shutdown()
        tones?.release()
    }
}
