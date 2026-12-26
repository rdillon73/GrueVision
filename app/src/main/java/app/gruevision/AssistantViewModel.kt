package app.gruevision

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class Phase { STARTING, NEEDS_MODEL, IMPORTING, LOADING, LOAD_FAILED, READY, THINKING, LISTENING }

data class UiState(
    val phase: Phase = Phase.STARTING,
    /** The latest thing said, also shown in large type. */
    val caption: String = "",
    val hasPhoto: Boolean = false,
) {
    /** The model is loaded, so photos and questions are welcome. */
    val isRunning: Boolean get() = phase in setOf(Phase.READY, Phase.THINKING, Phase.LISTENING)
}

/** Everything the app itself says. The texts are in strings.xml. */
data class Phrases(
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
)

/** Runs the conversation: photo in, speech out, question in, speech out. */
class AssistantViewModel(
    private val model: SceneModel,
    private val store: ModelStore,
    private val voice: Voice,
    private val phrases: Phrases,
) : ViewModel() {

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()
    val speaking: StateFlow<Boolean> get() = voice.speaking
    val canSpeak: StateFlow<Boolean> get() = voice.canSpeak

    /** The photo being described or the question being answered. */
    private var turn: Job? = null
    private var lastAnswer = ""
    private var introduced = false

    // ---- Starting up ----

    /** Call when the camera may be used. Safe to call again. */
    fun start() {
        if (_state.value.phase != Phase.STARTING) return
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

    fun retryLoading() {
        if (_state.value.phase != Phase.LOAD_FAILED) return
        _state.update { it.copy(phase = Phase.STARTING) }
        start()
    }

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

    private suspend fun load(file: File) {
        setPhase(Phase.LOADING)
        if (!introduced) voice.speak(phrases.safety)
        introduced = true
        say(phrases.loading)
        val working = playWorkingSounds()
        try {
            model.load(file)
            setPhase(Phase.READY)
            say(phrases.ready)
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
        return true
    }

    fun onPhoto(photo: Photo) {
        if (!_state.value.isRunning) return
        voice.play(Cue.SHUTTER)
        interrupt()
        if (photo.isTooDark) {
            say(phrases.tooDark)
            return
        }
        _state.update { it.copy(hasPhoto = true) }
        runTurn(phrases.looking) { model.describe(photo.jpeg) }
    }

    fun onPhotoFailed() = say(phrases.captureFailed)

    // ---- Questions ----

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

    fun finishQuestion() {
        if (_state.value.phase == Phase.LISTENING) voice.finishListening()
    }

    fun moreDetail() {
        if (!_state.value.isRunning) return
        interrupt()
        if (!_state.value.hasPhoto) return say(phrases.noPhoto)
        runTurn(phrases.looking) { model.describeInDetail() }
    }

    // ---- Speech controls ----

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

    /** The user has left the app. Loading and copying continue. */
    fun onBackground() {
        if (_state.value.isRunning) interrupt()
    }

    // ---- Internals ----

    private fun runTurn(opening: String, answer: () -> Flow<String>) {
        setPhase(Phase.THINKING)
        voice.speak(opening)
        turn = viewModelScope.launch {
            val working = playWorkingSounds()
            val sentences = SentenceChunker()
            val soFar = StringBuilder()
            fun tell(sentence: String) {
                working.cancel()
                voice.speak(sentence)
                if (soFar.isNotEmpty()) soFar.append(' ')
                soFar.append(sentence)
                lastAnswer = soFar.toString()
                _state.update { it.copy(caption = lastAnswer) }
            }
            try {
                answer().collect { piece -> sentences.add(piece).forEach(::tell) }
                sentences.finish()?.let(::tell)
                if (soFar.isEmpty()) say(phrases.emptyAnswer)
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

    private fun say(text: String) {
        _state.update { it.copy(caption = text) }
        voice.speak(text)
    }

    override fun onCleared() = voice.release()

    private companion object {
        const val WORKING_SOUND_MILLIS = 1500L
    }
}
