package lantern.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTest {
    @Test
    fun readsTheWordsAndNotTheMarks() {
        val reply = "## Plan\n\n**Do** this 🎉, see [the page](https://a.example/x).\n\n" +
            "```sh\nrm -r build\n```\n\n- one\n- two\n\n| a | b |\n|---|---|\n| 1 | 2 |"
        assertEquals("Plan\nDo this , see the page .\none\ntwo\na, b.\n1, 2.", speakable(reply))
    }

    @Test
    fun cutsAtSentencesAndStartsShort() {
        val text = "Primeira frase. ".repeat(100)
        val cut = pieces(text)
        assertTrue(cut.first().length in 70..120)
        assertTrue(cut.all { it.length <= 500 && it.endsWith(".") })
        assertEquals(100, cut.sumOf { piece -> piece.split("Primeira").size - 1 })
    }

    @Test
    fun cutsAnEndlessSentenceAtSpaces() {
        val cut = pieces("word ".repeat(300))
        assertTrue(cut.all { it.length <= 500 })
        assertEquals(300, cut.sumOf { piece -> piece.split("word").size - 1 })
    }

    @Test
    fun writesAWavHeader() {
        val file = wav(ByteArray(10), 16000)
        assertEquals(54, file.size)
        assertEquals("RIFF", file.decodeToString(0, 4))
        assertEquals("data", file.decodeToString(36, 40))
    }
}
