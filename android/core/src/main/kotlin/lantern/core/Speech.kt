package lantern.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What the desktop can do with speech: hear it, and talk in these languages. */
data class Speech(val listen: Boolean = false, val speak: List<String> = emptyList())

/** Sixteen-bit mono samples as a WAV file, for Whisper. */
fun wav(samples: ByteArray, rate: Int): ByteArray {
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray()).putInt(36 + samples.size)
        .put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
        .putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        .put("data".toByteArray()).putInt(samples.size)
    return ByteArrayOutputStream(44 + samples.size).apply {
        write(header.array())
        write(samples)
    }.toByteArray()
}

private val address = Regex("""\(?\bhttps?://[^\s)]+\)?""")

/**
 * A reply as it should be read aloud: the words, without the Markdown, code,
 * web addresses or emoji.
 */
fun speakable(markdown: String): String {
    fun said(spans: List<Span>) = spans.joinToString("") { it.text }
    val lines = blocks(markdown).mapNotNull { block ->
        when (block) {
            is Block.Prose -> said(block.spans)
            is Block.Table -> block.rows.joinToString("\n") { row -> row.joinToString(", ", transform = ::said) + "." }
            is Block.Source, is Block.Rule -> null
        }
    }
    return lines.joinToString("\n")
        .replace(address, "")
        .filterNot { Character.getType(it).toByte().let { t -> t == Character.OTHER_SYMBOL || t == Character.SURROGATE } }
        .replace(Regex("[ \t]+"), " ")
        .lines().map(String::trim).filter(String::isNotEmpty)
        .joinToString("\n")
}

private val sentenceEnd = Regex("""(?<=[.!?…:])\s+|\n""")

/**
 * Cuts text into pieces to be spoken one after another, at the ends of
 * sentences, so that the first can play while the rest are made.
 */
fun pieces(text: String, longest: Int = 500): List<String> {
    val out = mutableListOf<String>()
    val piece = StringBuilder()
    fun end() {
        if (piece.isNotBlank()) out += piece.toString().trim()
        piece.clear()
    }
    for (sentence in text.split(sentenceEnd)) {
        // a "sentence" with no end is cut at a space
        var rest = sentence.trim()
        while (rest.length > longest) {
            val cut = rest.lastIndexOf(' ', longest).takeIf { it > 0 } ?: longest
            end()
            out += rest.take(cut)
            rest = rest.drop(cut).trim()
        }
        if (piece.length + rest.length + 1 > longest) end()
        if (rest.isNotEmpty()) piece.append(rest).append('\n')
        // the first piece is short, to start talking soon
        if (out.isEmpty() && piece.length >= 80) end()
    }
    end()
    return out
}
