// Copyright 2027 by Adsumsoft. Licensed under CC BY-NC 4.0, see LICENSE.
// Provided as is, without warranty or liability, see DISCLAIMER.md.

package app.gruevision

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingMode
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Runs a multimodal `.litertlm` model, such as Gemma 4 E2B, with LiteRT-LM.
 *
 * There is one engine for the whole process, because the model takes most of the memory a mid-range
 * phone can spare. This class has no Android dependency, so it also runs on a computer with the
 * `litertlm-jvm` library, which is a quick way to try changes to the prompts.
 *
 * How a request flows: [describe], [ask] and [describeInDetail] build a prompt, [generate] takes
 * the lock and falls back to safer settings if needed, and [run] talks to LiteRT-LM and turns its callbacks into a
 * stream of text.
 *
 * @param workDir a private, writable folder for compiled model caches.
 * @param appVersion a new version gives the graphics processor another chance, see [CrashGuard].
 */
@OptIn(ExperimentalApi::class)
class VlmEngine(
    private val workDir: File,
    private val prompts: Prompts,
    appVersion: String,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SceneModel {

    /** Held while native code runs. The native conversation allows only one request at a time. */
    private val lock = Mutex()

    /** After two crashes, the slower but dependable CPU is used until the next app version. */
    private val gpuGuard = CrashGuard(File(workDir, "gpu_attempts_$appVersion"), maxAttempts = 2)

    /** One crash is enough to switch faster answers off, before the GPU gets the blame. */
    private val fasterGuard = CrashGuard(File(workDir, "faster_attempts"), maxAttempts = 1)

    @Volatile override var fasterAnswers = false

    // Everything below is only touched while [lock] is held.

    /** The loaded model, or null before [load]. */
    private var engine: Engine? = null
    override var onGpu = false
        private set
    private var loadedFile: File? = null

    /** The running dialogue about [photo]. Null means the next request must send the photo again. */
    private var conversation: Conversation? = null

    /** True if [conversation] knows the standing instructions but has not seen any photo yet. */
    private var isBlank = false

    /** Whether [conversation] was made with [fasterAnswers] on. */
    private var isFaster = false
    private var photo: ByteArray? = null

    /** The last answer that was not interrupted, used to rebuild a conversation. */
    private var lastAnswer = ""

    override suspend fun load(modelFile: File) = withContext(dispatcher) {
        lock.withLock {
            if (engine != null && loadedFile == modelFile) return@withLock
            if (!fasterGuard.mayTry()) {
                fasterAnswers = false
                fasterGuard.clear()
            }
            closeConversation()
            engine?.close()
            engine = null
            workDir.mkdirs()

            // LiteRT-LM reads this global setting when the engine is created.
            ExperimentalFlags.visualTokenBudget = VISUAL_TOKENS

            engine = if (gpuGuard.mayTry()) {
                gpuGuard.before()
                try {
                    start(modelFile, Backend.GPU())
                } catch (_: Exception) {
                    // The GPU refused politely, so there was no crash to remember.
                    gpuGuard.clear()
                    start(modelFile, Backend.CPU())
                }
            } else {
                start(modelFile, Backend.CPU())
            }
            loadedFile = modelFile
        }
    }

    /** Loads the model on [backend]. The first time is slowest, while [workDir] is filled. */
    private fun start(modelFile: File, backend: Backend): Engine {
        val engine = Engine(
            EngineConfig(
                modelPath = modelFile.path,
                backend = backend,
                visionBackend = backend,
                maxNumTokens = CONTEXT_TOKENS,
                maxNumImages = 1,
                cacheDir = workDir.path,
            )
        )
        engine.initialize()
        onGpu = backend is Backend.GPU
        return engine
    }

    override suspend fun prepareForPhoto() = withContext(dispatcher) {
        lock.withLock {
            val engine = engine ?: return@withLock
            closeConversation()
            try {
                // Reading the instructions is a good part of the wait, and does not need the photo.
                conversation = newConversation(engine, readInstructionsNow = true)
                isBlank = true
            } catch (_: Exception) {
                // Only a head start was lost. The request itself will report any real problem.
            }
        }
    }

    override fun describe(jpeg: ByteArray): Flow<String> = generate(QUICK_TOKENS) {
        useBlankConversation()
        photo = jpeg
        lastAnswer = ""
        contents(prompts.describe, withPhoto = true)
    }

    override fun ask(question: String): Flow<String> =
        followUp(prompts.question(question), QUICK_TOKENS)

    override fun describeInDetail(): Flow<String> = followUp(prompts.detail, DETAIL_TOKENS)

    /** Continues the conversation if it can, and otherwise rebuilds it from the photo. */
    private fun followUp(prompt: String, maxTokens: Int): Flow<String> = generate(maxTokens) {
        checkNotNull(photo) { "There is no photo to ask about." }
        val current = conversation
        if (current != null && !isBlank && current.getTokenCount() + FOLLOW_UP_RESERVE + maxTokens < CONTEXT_TOKENS) {
            contents(prompt, withPhoto = false)
        } else {
            // The conversation was interrupted or is full: start again from the same photo.
            useBlankConversation()
            // Only a finished answer is worth repeating: the model would carry on from half a sentence.
            val recap = if (lastAnswer.isEmpty()) "" else "$lastAnswer\n\n"
            contents(recap + prompt, withPhoto = true)
        }
    }

    /** Builds one message. The photo goes before the text, as Gemma expects. */
    private fun contents(prompt: String, withPhoto: Boolean): Contents =
        if (withPhoto) {
            Contents.of(Content.ImageBytes(checkNotNull(photo)), Content.Text(prompt))
        } else {
            Contents.of(prompt)
        }

    /**
     * Runs one request. If it fails before saying anything, repeats it with safer settings: first
     * without [fasterAnswers], then on the CPU.
     *
     * @param prepare builds the message. It is called with the lock held, just before the request,
     *   and again for each repeat, because by then the conversation has to be rebuilt.
     */
    private fun generate(maxTokens: Int, prepare: () -> Contents): Flow<String> = flow {
        lock.withLock {
            var started = false
            val forward: suspend (String) -> Unit = { started = true; emit(it) }
            while (true) {
                try {
                    run(prepare(), maxTokens, forward)
                    return@withLock
                } catch (e: ModelFailure) {
                    if (started) throw e
                    if (isFaster) {
                        fasterAnswers = false
                        isFaster = false
                    } else if (onGpu) {
                        // Some graphics drivers load the model and then fail on the first photo.
                        gpuGuard.block()
                        engine?.close()
                        engine = null
                        engine = start(checkNotNull(loadedFile), Backend.CPU())
                    } else {
                        throw e
                    }
                }
            }
        }
    }.flowOn(dispatcher)

    /**
     * Sends [contents] and passes each fragment of the answer to [emit].
     *
     * LiteRT-LM reports through callbacks on its own thread. The channel carries the fragments over
     * to this coroutine, and [CompletableDeferred] tells when native code has really stopped.
     */
    private suspend fun run(contents: Contents, maxTokens: Int, emit: suspend (String) -> Unit) {
        val engine = checkNotNull(engine) { "The model is not loaded." }
        val pieces = Channel<String>(Channel.UNLIMITED)
        val finished = CompletableDeferred<Unit>()
        val callback = object : MessageCallback {
            override fun onMessage(message: Message) {
                pieces.trySend(message.toString())
            }

            override fun onDone() {
                pieces.close()
                finished.complete(Unit)
            }

            override fun onError(throwable: Throwable) {
                // Wrapped, so that a native cancellation is not taken for a cancelled coroutine.
                pieces.close(ModelFailure(throwable))
                finished.complete(Unit)
            }
        }

        val conversation = try {
            val current = conversation
                ?: newConversation(engine, readInstructionsNow = false).also { conversation = it }
            if (isFaster) fasterGuard.before()
            current.sendMessageStream(Message.user(contents), callback, maxOutputToken = maxTokens)
            current
        } catch (e: Exception) {
            if (isFaster) fasterGuard.clear()
            closeConversation()
            throw ModelFailure(e)
        }

        val answer = StringBuilder()
        var completed = false
        try {
            for (piece in pieces) {
                answer.append(piece)
                emit(piece)
            }
            completed = true
            lastAnswer = answer.toString()
            if (onGpu) gpuGuard.clear()
        } finally {
            // Closing or reusing a conversation while native code is still working on it crashes,
            // so always wait for the native side to stop.
            withContext(NonCancellable) {
                if (!finished.isCompleted) conversation.cancelProcess()
                finished.await()
            }
            if (isFaster) fasterGuard.clear()
            if (!completed) closeConversation()
        }
    }

    /** Any failure of the model itself, as opposed to a failure in the code collecting the text. */
    private class ModelFailure(cause: Throwable) : IOException(cause.message, cause)

    private fun newConversation(engine: Engine, readInstructionsNow: Boolean): Conversation {
        isFaster = fasterAnswers
        if (isFaster) fasterGuard.before()
        try {
            return engine.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(prompts.system),
                    // A low temperature keeps the model close to what it sees.
                    samplerConfig = SamplerConfig(topK = 40, topP = 0.9, temperature = 0.3),
                    prefillPrefaceOnInit = readInstructionsNow,
                    // A small helper guesses several words ahead and the model checks them in one
                    // go. Wrong guesses are thrown away, so the quality stays the same. ADAPTIVE
                    // stops guessing while that is not faster.
                    speculativeDecodingConfig =
                        if (isFaster) SpeculativeDecodingConfig(SpeculativeDecodingMode.ADAPTIVE)
                        else null,
                )
            )
        } finally {
            if (isFaster) fasterGuard.clear()
        }
    }

    /** Keeps a conversation made by [prepareForPhoto], and otherwise makes [run] start a new one. */
    private fun useBlankConversation() {
        if (!isBlank) closeConversation()
        isBlank = false
    }

    private fun closeConversation() {
        conversation?.close()
        conversation = null
        isBlank = false
    }

    private companion object {
        /**
         * How many tokens a photo becomes: 70, 140 or 280. More is sharper but slower. Gemma 4 can
         * use more, but the phone version of the model stops at 280.
         */
        const val VISUAL_TOKENS = 280

        /** Longest conversation, photo and answers included. More needs more memory. */
        const val CONTEXT_TOKENS = 2048

        /** Longest short answer and longest detailed answer. */
        const val QUICK_TOKENS = 160
        const val DETAIL_TOKENS = 400

        /** Room for the text of a spoken question. */
        const val FOLLOW_UP_RESERVE = 150
    }
}

/**
 * Remembers that something risky was started and never finished, because the whole app crashed.
 *
 * Graphics drivers and other native code can kill the process, which cannot be caught. So a marker
 * file is written just before the risky step, and removed once it is over. If the app starts and
 * finds the marker [maxAttempts] times, that step is best avoided on this phone.
 */
class CrashGuard(private val marker: File, private val maxAttempts: Int) {

    /** How many times the step was started without coming to an end. */
    private fun attempts(): Int =
        if (marker.exists()) marker.readText().trim().toIntOrNull() ?: 0 else 0

    fun mayTry(): Boolean = attempts() < maxAttempts

    /** Leaves the marker behind. Call just before the risky step. */
    fun before() {
        marker.parentFile?.mkdirs()
        marker.writeText((attempts() + 1).toString())
    }

    /** The step is over and the app is still alive. */
    fun clear() {
        marker.delete()
    }

    /** Avoids the step from now on, without waiting for more crashes. */
    fun block() {
        marker.parentFile?.mkdirs()
        marker.writeText(maxAttempts.toString())
    }
}
