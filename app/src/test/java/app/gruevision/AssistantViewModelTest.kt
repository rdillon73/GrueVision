// Copyright 2027 by Adsumsoft. Licensed under CC BY-NC 4.0, see LICENSE.
// Provided as is, without warranty or liability, see DISCLAIMER.md.

package app.gruevision

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Plays through whole conversations with a fake model and a fake voice. */
@OptIn(ExperimentalCoroutinesApi::class)
class AssistantViewModelTest {
    @get:Rule val temp = TemporaryFolder()

    private val voice = FakeVoice()
    private val model = FakeModel()
    private val settings = object : Settings {
        override var isNoticeAccepted = true
        override var fasterAnswers = false
    }
    private val phrases = Phrases(
        "notice", "noticeHow",
        "safety", "loading", "ready", "stillLoading", "looking", "checking", "noPhoto", "tooDark",
        "captureFailed", "nothingHeard", "micMissing", "speechUnavailable", "speechLanguage",
        "answerFailed", "emptyAnswer", "loadFailed", "needModel", "importing", { "$it%" },
        "importFailed", "importNoSpace", "importWrongFile", "infoOpen",
        "fasterOn", "fasterOff", "fasterFailed",
    )
    private val photo = Photo(byteArrayOf(1), isTooDark = false)

    private fun assistant() = AssistantViewModel(model, ModelStore(listOf(temp.root)), settings, voice, phrases)

    private fun ready(): AssistantViewModel {
        File(temp.root, "m.litertlm").writeText("LITERTLM")
        return assistant().also { it.start(); voice.said.clear() }
    }

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `does nothing until the safety notice is accepted`() {
        File(temp.root, "m.litertlm").writeText("LITERTLM")
        settings.isNoticeAccepted = false
        val assistant = assistant()
        assistant.start()
        assertEquals(Phase.STARTING, assistant.state.value.phase)

        assistant.showNotice()
        assistant.start()
        assertEquals(Phase.NOTICE, assistant.state.value.phase)
        assertFalse(assistant.beginPhoto())
        assertEquals(listOf("notice", "noticeHow"), voice.said)

        voice.said.clear()
        assistant.acceptNotice()
        assertTrue(settings.isNoticeAccepted)
        assistant.start()
        assertEquals(Phase.READY, assistant.state.value.phase)
        assertEquals(listOf("loading", "ready"), voice.said)
    }

    @Test
    fun `gets the model ready before the photo and measures the wait`() {
        val assistant = ready()
        val prepared = CompletableDeferred<Unit>()
        model.preparation = prepared
        assistant.beginPhoto()
        assistant.onPhoto(photo)
        assertEquals(listOf("looking"), voice.said)
        prepared.complete(Unit)
        assertEquals(listOf("looking", "Fine."), voice.said)
        assertTrue(checkNotNull(assistant.state.value.timing).secondsToEnd != null)
    }

    @Test
    fun `faster answers are off at first, and remembered once switched on`() {
        val assistant = ready()
        assertFalse(assistant.state.value.fasterAnswers)
        assertFalse(model.fasterAnswers)
        assistant.setFasterAnswers(true)
        assertTrue(settings.fasterAnswers)
        assertTrue(model.fasterAnswers)
        assertEquals(listOf("fasterOn"), voice.said)

        model.fasterAnswers = false
        val restarted = ready()
        assertTrue(restarted.state.value.fasterAnswers)
        assertTrue(model.fasterAnswers)
    }

    @Test
    fun `switches faster answers off when the model gave up on them`() {
        val assistant = ready()
        assistant.setFasterAnswers(true)
        voice.said.clear()
        model.answer = flow {
            model.fasterAnswers = false
            emit("A chair.")
        }
        assistant.onPhoto(photo)
        assertEquals(listOf("looking", "A chair.", "fasterFailed"), voice.said)
        assertFalse(assistant.state.value.fasterAnswers)
        assertFalse(settings.fasterAnswers)
    }

    @Test
    fun `asks for the model when there is none`() {
        val assistant = assistant().apply { start() }
        assertEquals(Phase.NEEDS_MODEL, assistant.state.value.phase)
        assertFalse(assistant.beginPhoto())
        assertEquals(listOf("needModel"), voice.said)
    }

    @Test
    fun `loads with a safety notice and can retry after a failure`() {
        File(temp.root, "m.litertlm").writeText("LITERTLM")
        model.loadError = IOException()
        val assistant = assistant().apply { start() }
        assertEquals(Phase.LOAD_FAILED, assistant.state.value.phase)
        model.loadError = null
        assistant.retryLoading()
        assertEquals(Phase.READY, assistant.state.value.phase)
        assertEquals(listOf("safety", "loading", "loadFailed", "loading", "ready"), voice.said)
    }

    @Test
    fun `beeps, then speaks the description sentence by sentence`() {
        val assistant = ready()
        model.answer = flowOf("A chair is ", "ahead. A door", " is on the left.")
        assertTrue(assistant.beginPhoto())
        assistant.onPhoto(photo)
        assertEquals(Cue.SHUTTER, voice.cues.first())
        assertEquals(listOf("looking", "A chair is ahead.", "A door is on the left."), voice.said)
        assertEquals("A chair is ahead. A door is on the left.", assistant.state.value.caption)
        assertEquals(Phase.READY, assistant.state.value.phase)

        voice.said.clear()
        assistant.repeat()
        assertEquals(listOf("A chair is ahead. A door is on the left."), voice.said)
    }

    @Test
    fun `answers a spoken question about the last photo`() {
        val assistant = ready()
        assistant.startQuestion(micAllowed = true)
        assertEquals(listOf("noPhoto"), voice.said)

        assistant.onPhoto(photo)
        voice.said.clear()
        assistant.startQuestion(micAllowed = true)
        assertEquals(Phase.LISTENING, assistant.state.value.phase)
        model.answer = flowOf("It looks closed.")
        voice.hear(Heard.Question("Is the door open?"))
        assertEquals("Is the door open?", model.lastQuestion)
        assertEquals(listOf("checking", "It looks closed."), voice.said)
    }

    @Test
    fun `explains why it could not listen`() {
        val assistant = ready().apply { onPhoto(photo) }
        for ((heard, reply) in listOf(
            Heard.Nothing to "nothingHeard",
            Heard.LanguageMissing to "speechLanguage",
            Heard.Unavailable to "speechUnavailable",
        )) {
            voice.said.clear()
            assistant.startQuestion(micAllowed = true)
            voice.hear(heard)
            assertEquals(listOf(reply), voice.said)
            assertEquals(Phase.READY, assistant.state.value.phase)
        }
    }

    @Test
    fun `a new photo interrupts the old description`() {
        val assistant = ready()
        val cancelled = CompletableDeferred<Unit>()
        model.answer = flow {
            emit("Old. ")
            try {
                awaitCancellation()
            } finally {
                cancelled.complete(Unit)
            }
        }
        assistant.onPhoto(photo)
        assertEquals(Phase.THINKING, assistant.state.value.phase)
        assertTrue(assistant.beginPhoto())
        assertTrue(cancelled.isCompleted)
        model.answer = flowOf("New.")
        assistant.onPhoto(photo)
        assertEquals("New.", assistant.state.value.caption)
        assertEquals(Phase.READY, assistant.state.value.phase)
    }

    @Test
    fun `opening the information stops the description and says so`() {
        val assistant = ready()
        model.answer = flow { awaitCancellation() }
        assistant.onPhoto(photo)
        voice.said.clear()
        assistant.onInfoOpened()
        assertEquals(Phase.READY, assistant.state.value.phase)
        assertEquals(listOf("infoOpen"), voice.said)
    }

    @Test
    fun `reports dark photos, failures and empty answers`() {
        val assistant = ready()
        assistant.onPhoto(Photo(byteArrayOf(), isTooDark = true))
        assertFalse(assistant.state.value.hasPhoto)
        model.answer = flow { throw IOException() }
        assistant.onPhoto(photo)
        model.answer = flowOf()
        assistant.onPhoto(photo)
        assertEquals(
            listOf("tooDark", "looking", "answerFailed", "looking", "emptyAnswer"), voice.said
        )
        assertEquals(Phase.READY, assistant.state.value.phase)
    }

    private class FakeModel : SceneModel {
        var loadError: Exception? = null
        var answer: Flow<String> = flowOf("Fine.")
        var lastQuestion = ""
        var preparation = CompletableDeferred(Unit)
        override val onGpu = true
        override var fasterAnswers = false
        override suspend fun prepareForPhoto() = preparation.await()
        override suspend fun load(modelFile: File) { loadError?.let { throw it } }
        override fun describe(jpeg: ByteArray) = answer
        override fun ask(question: String) = answer.also { lastQuestion = question }
        override fun describeInDetail() = answer
    }

    private class FakeVoice : Voice {
        val said = mutableListOf<String>()
        val cues = mutableListOf<Cue>()
        private var callback: ((Heard) -> Unit)? = null
        fun hear(heard: Heard) = checkNotNull(callback)(heard)

        override val speaking = MutableStateFlow(false)
        override val canSpeak = MutableStateFlow(true)
        override fun speak(text: String) { said += text }
        override fun stopSpeaking() = Unit
        override fun listen(onHeard: (Heard) -> Unit) { callback = onHeard }
        override fun finishListening() = Unit
        override fun cancelListening() = Unit
        override fun play(cue: Cue) { cues += cue }
        override fun release() = Unit
    }
}
