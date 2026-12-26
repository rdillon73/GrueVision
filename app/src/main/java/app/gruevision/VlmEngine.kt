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
 * the lock and handles a failing GPU, and [run] talks to LiteRT-LM and turns its callbacks into a
 * stream of text.
 *
 * @param workDir a private, writable folder for compiled model caches.
 * @param appVersion a new version gives the graphics processor another chance, see [GpuGuard].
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
    private val gpuGuard = GpuGuard(workDir, appVersion)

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
    private var photo: ByteArray? = null

    /** The last answer that was not interrupted, used to rebuild a conversation. */
    private var lastAnswer = ""

    override suspend fun load(modelFile: File) = withContext(dispatcher) {
        lock.withLock {
            if (engine != null && loadedFile == modelFile) return@withLock
            closeConversation()
            engine?.close()
            engine = null
            workDir.mkdirs()

            // LiteRT-LM reads this global setting when the engine is created.
            ExperimentalFlags.visualTokenBudget = VISUAL_TOKENS

            engine = if (gpuGuard.mayTryGpu()) {
                gpuGuard.beforeGpu()
                try {
                    start(modelFile, Backend.GPU())
                } catch (_: Exception) {
                    // The GPU refused politely, so there was no crash to remember.
                    gpuGuard.gpuDidNotCrash()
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
     * Runs one request, and repeats it on the CPU if the GPU fails before saying anything.
     *
     * @param prepare builds the message. It is called with the lock held, just before the request,
     *   and again for the repeat, because by then the conversation has to be rebuilt.
     */
    private fun generate(maxTokens: Int, prepare: () -> Contents): Flow<String> = flow {
        lock.withLock {
            var started = false
            val forward: suspend (String) -> Unit = { started = true; emit(it) }
            try {
                run(prepare(), maxTokens, forward)
            } catch (e: ModelFailure) {
                // Some graphics drivers load the model and then fail on the first photo.
                if (started || !onGpu) throw e
                gpuGuard.block()
                engine?.close()
                engine = null
                engine = start(checkNotNull(loadedFile), Backend.CPU())
                run(prepare(), maxTokens, forward)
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
            current.sendMessageStream(Message.user(contents), callback, maxOutputToken = maxTokens)
            current
        } catch (e: Exception) {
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
            gpuGuard.gpuDidNotCrash()
        } finally {
            // Closing or reusing a conversation while native code is still working on it crashes,
            // so always wait for the native side to stop.
            withContext(NonCancellable) {
                if (!finished.isCompleted) conversation.cancelProcess()
                finished.await()
            }
            if (!completed) closeConversation()
        }
    }

    /** Any failure of the model itself, as opposed to a failure in the code collecting the text. */
    private class ModelFailure(cause: Throwable) : IOException(cause.message, cause)

    private fun newConversation(engine: Engine, readInstructionsNow: Boolean): Conversation =
        engine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(prompts.system),
                // A low temperature keeps the model close to what it sees.
                samplerConfig = SamplerConfig(topK = 40, topP = 0.9, temperature = 0.3),
                prefillPrefaceOnInit = readInstructionsNow,
            )
        )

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
 * Stops using the graphics processor after it has repeatedly killed the app.
 *
 * On some phones the graphics driver crashes the whole process, which cannot be caught. A marker
 * file is written before the GPU is first used and removed once an answer has completed. If the
 * marker survives twice, the app uses the slower but dependable CPU.
 */
class GpuGuard(private val dir: File, appVersion: String) {
    private val marker = File(dir, "gpu_attempts_$appVersion")

    /** Decided once at start-up, so that this run's own marker does not count against it. */
    private var blocked = !mayTryGpu()

    /** How many times the GPU was started without a completed answer afterwards. */
    private fun attempts(): Int =
        if (marker.exists()) marker.readText().trim().toIntOrNull() ?: 0 else 0

    fun mayTryGpu(): Boolean = attempts() < MAX_ATTEMPTS

    /** Leaves the marker behind. Call just before the GPU is used. */
    fun beforeGpu() {
        dir.mkdirs()
        marker.writeText((attempts() + 1).toString())
    }

    /** Uses the CPU from now on. */
    fun block() {
        dir.mkdirs()
        marker.writeText(MAX_ATTEMPTS.toString())
        blocked = true
    }

    /** Has no effect once the GPU is blocked, so a good answer from the CPU does not unblock it. */
    fun gpuDidNotCrash() {
        if (blocked) return
        marker.delete()
    }

    private companion object {
        const val MAX_ATTEMPTS = 2
    }
}
