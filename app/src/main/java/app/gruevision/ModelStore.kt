// Copyright 2027 by Adsumsoft. Licensed under CC BY-NC 4.0, see LICENSE.
// Provided as is, without warranty or liability, see DISCLAIMER.md.

package app.gruevision

import java.io.File
import java.io.InputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A file the user picked. [size] is null when the source does not say. */
class PickedFile(val name: String, val size: Long?, val open: () -> InputStream)

/**
 * Keeps the model file, which is too big to ship inside the app. The user picks it once and the app
 * copies it into private storage, because LiteRT-LM needs a real file path.
 *
 * @param folders the places to look, best first. Imported models go in the first one. Developers
 *   can also push a file into any of them with adb.
 */
class ModelStore(private val folders: List<File>) {

    // Reasons an import can fail that the user can do something about.
    class NotEnoughSpace : IOException()
    class WrongFile : IOException()

    /** Returns the model to load, or null if there is none yet. */
    fun find(): File? = folders.asSequence()
        .flatMap { it.listFiles().orEmpty().asSequence() }
        .firstOrNull { it.isFile && it.name.endsWith(EXTENSION) }

    /**
     * Copies [picked] into the app, replacing any earlier model. The old model is only deleted once
     * the new copy is complete.
     *
     * @param onPercent called on a background thread, and never if the size is unknown.
     */
    suspend fun import(picked: PickedFile, onPercent: (Int) -> Unit): File =
        withContext(Dispatchers.IO) {
            if (!picked.name.endsWith(EXTENSION, ignoreCase = true)) throw WrongFile()
            val folder = folders.first().apply { mkdirs() }
            val partial = File(folder, "import.part")
            partial.delete()
            if (picked.size != null && folder.usableSpace < picked.size + SPARE_BYTES) {
                throw NotEnoughSpace()
            }
            try {
                copy(picked, partial, onPercent)
                if (picked.size != null && partial.length() != picked.size) {
                    throw IOException("The copy is incomplete.")
                }
                folder.listFiles().orEmpty().filter { it.name.endsWith(EXTENSION) }.forEach(File::delete)
                val target = File(folder, File(picked.name).nameWithoutExtension + EXTENSION)
                if (!partial.renameTo(target)) throw IOException("Could not save the model.")
                target
            } finally {
                partial.delete()
            }
        }

    private suspend fun copy(picked: PickedFile, to: File, onPercent: (Int) -> Unit) {
        val buffer = ByteArray(1 shl 20)
        var copied = 0L
        var lastPercent = 0
        picked.open().use { input ->
            to.outputStream().use { output ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (copied == 0L && !startsLikeModel(buffer, count)) throw WrongFile()
                    output.write(buffer, 0, count)
                    copied += count
                    if (picked.size != null && picked.size > 0) {
                        val percent = (copied * 100 / picked.size).toInt()
                        if (percent != lastPercent) onPercent(percent)
                        lastPercent = percent
                    }
                }
            }
        }
        if (copied == 0L) throw WrongFile()
    }

    /** Every .litertlm file starts with the letters LITERTLM. */
    private fun startsLikeModel(bytes: ByteArray, count: Int): Boolean =
        count >= MAGIC.size && MAGIC.indices.all { bytes[it] == MAGIC[it] }

    private companion object {
        const val EXTENSION = ".litertlm"
        /** Left free for the caches LiteRT-LM writes when it first loads the model. */
        const val SPARE_BYTES = 1L shl 30
        val MAGIC = "LITERTLM".toByteArray()
    }
}
