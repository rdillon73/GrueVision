// Copyright 2027 by Adsumsoft. Licensed under CC BY-NC 4.0, see LICENSE.
// Provided as is, without warranty or liability, see DISCLAIMER.md.

package app.gruevision

import java.io.File
import kotlinx.coroutines.flow.Flow

/**
 * A vision-language model that remembers the last photo.
 *
 * The rest of the app only knows this interface, so the runtime behind it can be replaced.
 */
interface SceneModel {
    /** Loads the model. Slow. Does nothing if [modelFile] is already loaded. */
    suspend fun load(modelFile: File)

    /** True if the model runs on the graphics processor, false if on the slower CPU. */
    val onGpu: Boolean

    /**
     * Whether to use a quicker way of writing answers, from the next photo on. It is meant for
     * slower phones, and needs a little more memory. The model switches this off by itself if it
     * does not work on this phone.
     */
    var fasterAnswers: Boolean

    /**
     * Gets ready for a new photo while the camera is still taking it, so the description starts
     * sooner. Optional. The last photo is kept until [describe] is called.
     */
    suspend fun prepareForPhoto()

    /**
     * Forgets the previous photo, starts a conversation about [jpeg] and streams the description.
     *
     * For this and the other streams: nothing runs until the flow is collected, each value is a
     * fragment of text to append to the previous ones, a failure is thrown to the collector, and
     * cancelling the collector stops the model.
     */
    fun describe(jpeg: ByteArray): Flow<String>

    /** Streams the answer to a question about the last photo. */
    fun ask(question: String): Flow<String>

    /** Streams a longer description of the last photo. */
    fun describeInDetail(): Flow<String>
}

/**
 * The instructions sent to the model. They come from strings.xml so they can be translated, and
 * are passed in as plain text so that [SceneModel] implementations need no Android classes.
 */
data class Prompts(
    /** Standing rules for every answer: tone, directions, wording of distances, safety. */
    val system: String,
    /** Asks for the short description given after each photo. */
    val describe: String,
    /** Asks for the longer description behind the "More detail" button. */
    val detail: String,
    /** Wraps a spoken question. */
    val question: (String) -> String,
)
