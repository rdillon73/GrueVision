package app.gruevision

/** Turns a stream of text pieces into whole sentences, so speech can start before the end. */
class SentenceChunker {
    private val buffer = StringBuilder()

    /** Adds [piece] and returns the sentences that are now complete. */
    fun add(piece: String): List<String> {
        buffer.append(piece)
        val sentences = mutableListOf<String>()
        while (true) {
            val end = sentenceEnd() ?: break
            clean(buffer.substring(0, end)).takeIf { it.isNotEmpty() }?.let(sentences::add)
            buffer.delete(0, end)
        }
        return sentences
    }

    /** Returns what is left after the last piece, or null. */
    fun finish(): String? =
        clean(buffer.toString()).also { buffer.clear() }.takeIf { it.isNotEmpty() }

    /** A full stop only counts when a space follows, so "2.5 meters" is not split. */
    private fun sentenceEnd(): Int? {
        for (i in buffer.indices) {
            val c = buffer[i]
            if (c == '\n' || c in "。！？") return i + 1
            if (c in ".!?" && i + 1 < buffer.length && buffer[i + 1].isWhitespace()) return i + 1
        }
        return null
    }

    /** Removes formatting marks that a speech engine would read aloud. */
    private fun clean(text: String): String =
        text.replace(MARKS, "").replace(SPACES, " ").trim().trimStart('-', '•', ' ')
            .takeIf { it.any(Char::isLetterOrDigit) }.orEmpty()

    private companion object {
        val MARKS = Regex("[*_#`]")
        val SPACES = Regex("\\s+")
    }
}
