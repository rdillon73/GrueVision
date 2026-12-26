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

    /** Starts a new conversation about [jpeg] and streams the description. */
    fun describe(jpeg: ByteArray): Flow<String>

    /** Streams the answer to a question about the last photo. */
    fun ask(question: String): Flow<String>

    /** Streams a longer description of the last photo. */
    fun describeInDetail(): Flow<String>
}

/** The instructions sent to the model. They come from strings.xml so they can be translated. */
data class Prompts(
    val system: String,
    val describe: String,
    val detail: String,
    /** Wraps a spoken question. */
    val question: (String) -> String,
)
