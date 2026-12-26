// Copyright 2027 by Adsumsoft. Licensed under CC BY-NC 4.0, see LICENSE.
// Provided as is, without warranty or liability, see DISCLAIMER.md.

package app.gruevision

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlin.time.DurationUnit
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What the app is doing. Normally:
 * NOTICE (first start only), STARTING, LOADING, READY, then READY to THINKING or LISTENING and back.
 */
enum class Phase {
    /** Showing the safety notice, which has to be accepted once. */
    NOTICE,
    /** Waiting for camera permission, or looking for the model file. */
    STARTING,
    /** There is no model file yet, so the user has to choose one. */
    NEEDS_MODEL,
    /** Copying the chosen model file. */
    IMPORTING,
    /** Loading the model into memory. */
    LOADING,
    /** The model file is there but did not start. */
    LOAD_FAILED,
    /** Waiting for the user. The last answer may still be being spoken. */
    READY,
    /** The model is describing or answering. */
    THINKING,
    /** The microphone is on for a question. */
    LISTENING,
}

/** How long the last photo took, counted from the beep, and which settings were used. */
data class PhotoTiming(
    val secondsToFirstWords: Double,
    /** Null if the description was interrupted or is still going on. */
    val secondsToEnd: Double?,
    val onGpu: Boolean,
    val fasterAnswers: Boolean,
)

/** Everything the screen needs to draw itself. */
data class UiState(
    val phase: Phase = Phase.STARTING,
    /** The latest thing said, also shown in large type. */
    val caption: String = "",
    val hasPhoto: Boolean = false,
    /** Null before the first photo. */
    val timing: PhotoTiming? = null,
    /** The switch in the information popup, see [SceneModel.fasterAnswers]. */
    val fasterAnswers: Boolean = false,
) {
    /** The model is loaded, so photos and questions are welcome. */
    val isRunning: Boolean get() = phase in setOf(Phase.READY, Phase.THINKING, Phase.LISTENING)
}

/**
 * Everything the app itself says. The texts are in strings.xml, and are passed in as plain text so
 * that [AssistantViewModel] can be tested without a phone.
 */
data class Phrases(
    val notice: String,
    val noticeHow: String,
    val safety: String,
    val loading: String,
    val ready: String,
    val stillLoading: String,
    val looking: String,
    val checking: String,
    val noPhoto: String,
    val tooDark: String,
    val captureFailed: String,
    val nothingHeard: String,
    val micMissing: String,
    val speechUnavailable: String,
    val speechLanguage: String,
    val answerFailed: String,
    val emptyAnswer: String,
    val loadFailed: String,
    val needModel: String,
    val importing: String,
    val importProgress: (Int) -> String,
    val importFailed: String,
    val importNoSpace: String,
    val importWrongFile: String,
    val infoOpen: String,
    val fasterOn: String,
    val fasterOff: String,
    val fasterFailed: String,
)

/** What the app remembers between starts. */
interface Settings {
    /** The user has accepted the safety notice. */
    var isNoticeAccepted: Boolean

    /** The switch in the information popup. Off unless the user turns it on. */
    var fasterAnswers: Boolean
}

/**
 * Runs the conversation: photo in, speech out, question in, speech out.
 *
 * This is the heart of the app. It connects the model, the voice and the screen, which do not know
 * about each other. At most one [turn] runs at a time, and anything the user does interrupts it.
 *
 * All functions must be called on the main thread.
 */
class AssistantViewModel(
    private val model: SceneModel,
    private val store: ModelStore,
    private val settings: Settings,
    private val voice: Voice,
    private val phrases: Phrases,
) : ViewModel() {

    private val _state = MutableStateFlow(UiState(fasterAnswers = settings.fasterAnswers))
    val state: StateFlow<UiState> = _state.asStateFlow()
    val speaking: StateFlow<Boolean> get() = voice.speaking
    val canSpeak: StateFlow<Boolean> get() = voice.canSpeak

    /** The photo being described or the question being answered. */
    private var turn: Job? = null

    /** Getting the model ready while the camera takes a photo. */
    private var preparing: Job? = null
    /** What [repeat] says. */
    private var lastAnswer = ""
    /** Whether the safety notice has been spoken since the app was opened. */
    private var introduced = false

    // ---- Safety notice ----

    val isNoticeAccepted: Boolean get() = settings.isNoticeAccepted

    /** Shows and reads out the safety notice. Nothing else works until it is accepted. */
    fun showNotice() {
        if (_state.value.phase != Phase.STARTING) return
        setPhase(Phase.NOTICE)
        readNotice()
    }

    fun readNotice() {
        voice.stopSpeaking()
        voice.speak(phrases.notice)
        voice.speak(phrases.noticeHow)
    }

    fun acceptNotice() {
        if (_state.value.phase != Phase.NOTICE) return
        voice.stopSpeaking()
        settings.isNoticeAccepted = true
        // The short warning would only repeat what was just accepted.
        introduced = true
        setPhase(Phase.STARTING)
    }

    // ---- Starting up ----

    /** Call when the camera may be used. Safe to call again. */
    fun start() {
        if (_state.value.phase != Phase.STARTING || !settings.isNoticeAccepted) return
        viewModelScope.launch {
            val file = store.find()
            if (file == null) {
                setPhase(Phase.NEEDS_MODEL)
                say(phrases.needModel)
            } else {
                load(file)
            }
        }
    }

    /** Says why the app cannot do anything yet. */
    fun explainCamera(text: String) = say(text)

    /** Tries again after [Phase.LOAD_FAILED]. */
    fun retryLoading() {
        if (_state.value.phase != Phase.LOAD_FAILED) return
        _state.update { it.copy(phase = Phase.STARTING) }
        start()
    }

    /** Copies the file the user chose, then loads it. Progress is spoken every 20 percent. */
    fun importModel(picked: PickedFile) {
        if (_state.value.phase !in setOf(Phase.NEEDS_MODEL, Phase.LOAD_FAILED)) return
        setPhase(Phase.IMPORTING)
        voice.stopSpeaking()
        say(phrases.importing)
        viewModelScope.launch {
            try {
                val file = store.import(picked) { percent ->
                    _state.update { it.copy(caption = phrases.importProgress(percent)) }
                    if (percent % 20 == 0 && percent < 100) {
                        viewModelScope.launch { voice.speak(phrases.importProgress(percent)) }
                    }
                }
                load(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setPhase(Phase.NEEDS_MODEL)
                say(
                    when (e) {
                        is ModelStore.WrongFile -> phrases.importWrongFile
                        is ModelStore.NotEnoughSpace -> phrases.importNoSpace
                        else -> phrases.importFailed
                    }
                )
            }
        }
    }

    /** Loads the model and says when the app is ready. */
    private suspend fun load(file: File) {
        setPhase(Phase.LOADING)
        if (!introduced) voice.speak(phrases.safety)
        introduced = true
        say(phrases.loading)
        val working = playWorkingSounds()
        try {
            model.fasterAnswers = settings.fasterAnswers
            model.load(file)
            setPhase(Phase.READY)
            say(phrases.ready)
            noticeFasterAnswersFailed()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            setPhase(Phase.LOAD_FAILED)
            say(phrases.loadFailed)
        } finally {
            working.cancel()
        }
    }

    // ---- Photos ----

    /** Call before taking a photo. Returns false if the app cannot use one yet. */
    fun beginPhoto(): Boolean {
        if (!_state.value.isRunning) {
            if (_state.value.phase in setOf(Phase.LOADING, Phase.IMPORTING) && !voice.speaking.value) {
                voice.speak(phrases.stillLoading)
            }
            return false
        }
        interrupt()
        preparing = viewModelScope.launch { model.prepareForPhoto() }
        return true
    }

    /** Beeps and describes [photo], unless it is too dark to be useful. */
    fun onPhoto(photo: Photo) {
        if (!_state.value.isRunning) return
        voice.play(Cue.SHUTTER)
        interrupt()
        if (photo.isTooDark) {
            say(phrases.tooDark)
            return
        }
        _state.update { it.copy(hasPhoto = true) }
        runTurn(phrases.looking, isPhoto = true) { model.describe(photo.jpeg) }
    }

    fun onPhotoFailed() = say(phrases.captureFailed)

    // ---- Questions ----

    /**
     * Starts listening for a question about the last photo, and answers it.
     *
     * Listening ends by itself when the user pauses, or earlier with [finishQuestion].
     */
    fun startQuestion(micAllowed: Boolean) {
        if (!_state.value.isRunning) return
        interrupt()
        if (!_state.value.hasPhoto) return say(phrases.noPhoto)
        if (!micAllowed) return say(phrases.micMissing)
        voice.play(Cue.LISTENING)
        setPhase(Phase.LISTENING)
        voice.listen { heard ->
            setPhase(Phase.READY)
            when (heard) {
                is Heard.Question -> {
                    _state.update { it.copy(caption = heard.text) }
                    runTurn(phrases.checking) { model.ask(heard.text) }
                }
                Heard.Nothing -> say(phrases.nothingHeard)
                Heard.LanguageMissing -> say(phrases.speechLanguage)
                Heard.Unavailable -> say(phrases.speechUnavailable)
            }
        }
    }

    /** The user has let go of the button. */
    fun finishQuestion() {
        if (_state.value.phase == Phase.LISTENING) voice.finishListening()
    }

    /** Describes the last photo again at greater length. */
    fun moreDetail() {
        if (!_state.value.isRunning) return
        interrupt()
        if (!_state.value.hasPhoto) return say(phrases.noPhoto)
        runTurn(phrases.looking) { model.describeInDetail() }
    }

    // ---- Speech controls ----

    /** Says the last answer again, or the last message if there is no answer yet. */
    fun repeat() {
        interrupt()
        if (lastAnswer.isEmpty()) {
            _state.value.caption.takeIf { it.isNotEmpty() }?.let(voice::speak)
        } else {
            say(lastAnswer)
        }
    }

    /** Stops speaking, listening and thinking. */
    fun interrupt() {
        turn?.cancel()
        turn = null
        voice.cancelListening()
        voice.stopSpeaking()
        if (_state.value.isRunning) setPhase(Phase.READY)
    }

    /**
     * The information popup has opened. It says so, because someone who touched the button by
     * accident would otherwise not know why touching the screen no longer takes a photo.
     */
    fun onInfoOpened() {
        interrupt()
        voice.speak(phrases.infoOpen)
    }

    /** Turns faster answers on or off. It takes effect with the next photo. */
    fun setFasterAnswers(on: Boolean) {
        settings.fasterAnswers = on
        model.fasterAnswers = on
        _state.update { it.copy(fasterAnswers = on) }
        voice.stopSpeaking()
        voice.speak(if (on) phrases.fasterOn else phrases.fasterOff)
    }

    /** If the model has switched faster answers off by itself, updates the switch and says so. */
    private fun noticeFasterAnswersFailed() {
        if (!_state.value.fasterAnswers || model.fasterAnswers) return
        settings.fasterAnswers = false
        _state.update { it.copy(fasterAnswers = false) }
        voice.speak(phrases.fasterFailed)
    }

    /** The user has left the app. Loading and copying continue. */
    fun onBackground() {
        if (_state.value.isRunning) interrupt()
        if (_state.value.phase == Phase.NOTICE) voice.stopSpeaking()
    }

    // ---- Internals ----

    /**
     * Says [opening], then speaks the model's answer sentence by sentence as it arrives.
     *
     * @param isPhoto whether to measure the wait, see [PhotoTiming].
     * @param answer starts the request. The model remembers the photo, so only the text is needed.
     */
    private fun runTurn(
        opening: String,
        isPhoto: Boolean = false,
        answer: () -> Flow<String>,
    ) {
        val begun = TimeSource.Monotonic.markNow()
        fun seconds() = begun.elapsedNow().toDouble(DurationUnit.SECONDS)
        setPhase(Phase.THINKING)
        voice.speak(opening)
        turn = viewModelScope.launch {
            val working = playWorkingSounds()
            val sentences = SentenceChunker()
            val soFar = StringBuilder()
            /** Speaks one sentence and adds it to the caption. */
            fun tell(sentence: String) {
                working.cancel()
                voice.speak(sentence)
                if (isPhoto && soFar.isEmpty()) {
                    val timing = PhotoTiming(seconds(), null, model.onGpu, model.fasterAnswers)
                    _state.update { it.copy(timing = timing) }
                }
                if (soFar.isNotEmpty()) soFar.append(' ')
                soFar.append(sentence)
                lastAnswer = soFar.toString()
                _state.update { it.copy(caption = lastAnswer) }
            }
            try {
                // Otherwise a late preparation could replace the conversation that starts here.
                preparing?.join()
                answer().collect { piece -> sentences.add(piece).forEach(::tell) }
                sentences.finish()?.let(::tell)
                if (soFar.isEmpty()) {
                    say(phrases.emptyAnswer)
                } else if (isPhoto) {
                    val end = seconds()
                    _state.update { it.copy(timing = it.timing?.copy(secondsToEnd = end)) }
                }
                noticeFasterAnswersFailed()
                setPhase(Phase.READY)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                say(phrases.answerFailed)
                setPhase(Phase.READY)
            } finally {
                working.cancel()
            }
        }
    }

    /** A soft tick, so that silence never leaves the user wondering whether the app has died. */
    private fun playWorkingSounds(): Job = viewModelScope.launch {
        while (true) {
            delay(WORKING_SOUND_MILLIS)
            if (!voice.speaking.value) voice.play(Cue.WORKING)
        }
    }

    private fun setPhase(phase: Phase) = _state.update { it.copy(phase = phase) }

    /** Speaks [text] and shows it. */
    private fun say(text: String) {
        _state.update { it.copy(caption = text) }
        voice.speak(text)
    }

    override fun onCleared() = voice.release()

    private companion object {
        /** Time between two ticks. */
        const val WORKING_SOUND_MILLIS = 1500L
    }
}
