package lantern.core

import lantern.core.Block.Prose
import lantern.core.Block.Source
import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownTest {
    private val top = Place()

    @Test
    fun readsStyles() {
        assertEquals(
            listOf(
                Prose(
                    top,
                    listOf(
                        Span("a "),
                        Span("bold", bold = true),
                        Span(" "),
                        Span("x = 1", code = true),
                        Span(" ~5 to ~10 "),
                        Span("gone", struck = true),
                    ),
                ),
            ),
            blocks("a **bold** `x = 1` ~5 to ~10 ~~gone~~"),
        )
    }

    @Test
    fun keepsCodeBlocksAsWritten() {
        assertEquals(
            listOf(Source(top, "python", "def f():\n    return '**no**'")),
            blocks("```python\ndef f():\n    return '**no**'\n```"),
        )
    }

    @Test
    fun drawsACodeBlockThatIsStillArriving() {
        assertEquals(listOf(Source(top, "sh", "ls -l")), blocks("```sh\nls -l"))
    }

    @Test
    fun linksAndImagesAreOnlyText() {
        assertEquals(
            listOf(Prose(top, listOf(Span("see (https://a.example) [image: cat https://b.example/c.png]")))),
            blocks("[see](https://a.example) ![cat](https://b.example/c.png)"),
        )
    }

    @Test
    fun numbersAndNestsLists() {
        assertEquals(
            listOf(
                Prose(top, listOf(Span("one")), marker = "3."),
                Prose(Place(depth = 1), listOf(Span("inner")), marker = "•"),
                Prose(top, listOf(Span("two")), marker = "4."),
            ),
            blocks("3. one\n   - inner\n4. two"),
        )
    }

    @Test
    fun readsTables() {
        val table = blocks("| a | b |\n|---|---|\n| 1 | 2 |").single() as Block.Table
        assertEquals(listOf(listOf("a", "b"), listOf("1", "2")), table.rows.map { row -> row.map { it.single().text } })
    }
}
