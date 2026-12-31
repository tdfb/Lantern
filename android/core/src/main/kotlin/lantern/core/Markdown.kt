package lantern.core

import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser

/** A run of text written one way. */
data class Span(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val struck: Boolean = false,
)

/** How far into lists a block is, and whether it is being quoted. */
data class Place(val depth: Int = 0, val quoted: Boolean = false)

/** One piece of a reply, top to bottom. */
sealed interface Block {
    val place: Place

    /** A paragraph, a heading (level 1 and up) or the first line of a list item. */
    data class Prose(
        override val place: Place,
        val spans: List<Span>,
        val heading: Int = 0,
        val marker: String? = null,
    ) : Block

    data class Source(override val place: Place, val language: String, val code: String) : Block

    /** Rows of cells; the first row is the header. */
    data class Table(override val place: Place, val rows: List<List<List<Span>>>) : Block

    data class Rule(override val place: Place) : Block
}

private val parser: Parser by lazy {
    Parser.builder()
        .extensions(
            listOf(
                TablesExtension.create(),
                // one "~" means "about" far more often than "struck out"
                StrikethroughExtension.builder().requireTwoTildes(true).build(),
            ),
        )
        .build()
}

/**
 * A reply's Markdown as blocks to draw. Nothing in them can be tapped or
 * fetched: a link is written out next to its words and an image is only named.
 */
fun blocks(markdown: String): List<Block> =
    mutableListOf<Block>().also { out -> parser.parse(markdown).children().forEach { block(it, Place(), out) } }

private fun Node.children(): Sequence<Node> = generateSequence(firstChild) { it.next }

private fun block(node: Node, place: Place, out: MutableList<Block>) {
    when (node) {
        is Paragraph -> out += Block.Prose(place, spans(node))
        is Heading -> out += Block.Prose(place, spans(node), heading = node.level)
        is BlockQuote -> node.children().forEach { block(it, place.copy(quoted = true), out) }
        is FencedCodeBlock -> out += Block.Source(
            place,
            node.info.orEmpty().trim().substringBefore(' '),
            node.literal.trimEnd('\n'),
        )
        is IndentedCodeBlock -> out += Block.Source(place, "", node.literal.trimEnd('\n'))
        is BulletList -> node.children().forEach { item(it, "•", place, out) }
        is OrderedList -> node.children().forEachIndexed { i, child ->
            item(child, "${(node.markerStartNumber ?: 1) + i}.", place, out)
        }
        is ThematicBreak -> out += Block.Rule(place)
        is HtmlBlock -> out += Block.Prose(place, listOf(Span(node.literal.trim())))
        is TableBlock -> out += Block.Table(
            place,
            node.children().flatMap { it.children() }
                .filterIsInstance<TableRow>()
                .map { row -> row.children().filterIsInstance<TableCell>().map(::spans).toList() }
                .toList(),
        )
        else -> node.children().forEach { block(it, place, out) }
    }
}

/** A list item: its marker goes beside its first paragraph. */
private fun item(node: Node, marker: String, place: Place, out: MutableList<Block>) {
    if (node !is ListItem) return
    val inner = place.copy(depth = place.depth + 1)
    val own = mutableListOf<Block>()
    node.children().forEach { block(it, inner, own) }
    val first = own.firstOrNull()
    if (first is Block.Prose && first.marker == null) {
        own[0] = first.copy(place = place, marker = marker)
    } else {
        own.add(0, Block.Prose(place, emptyList(), marker = marker))
    }
    out += own
}

private fun spans(node: Node): List<Span> =
    mutableListOf<Span>().also { out -> node.children().forEach { span(it, Span(""), out) } }

private fun span(node: Node, style: Span, out: MutableList<Span>) {
    fun put(text: String, like: Span = style) {
        if (text.isEmpty()) return
        val last = out.lastOrNull()
        if (last != null && last.copy(text = "") == like.copy(text = "")) {
            out[out.lastIndex] = last.copy(text = last.text + text)
        } else {
            out += like.copy(text = text)
        }
    }

    fun inside(with: Span) = node.children().forEach { span(it, with, out) }

    when (node) {
        is Text -> put(node.literal)
        is SoftLineBreak, is HardLineBreak -> put("\n")
        is Code -> put(node.literal, style.copy(code = true))
        is Emphasis -> inside(style.copy(italic = true))
        is StrongEmphasis -> inside(style.copy(bold = true))
        is Strikethrough -> inside(style.copy(struck = true))
        is Link -> {
            val words = mutableListOf<Span>()
            node.children().forEach { span(it, style, words) }
            words.forEach { put(it.text, it) }
            if (words.joinToString("") { it.text } != node.destination) put(" (${node.destination})")
        }
        is Image -> {
            val words = mutableListOf<Span>()
            node.children().forEach { span(it, style, words) }
            put("[image: ${words.joinToString("") { it.text }} ${node.destination}]")
        }
        is HtmlInline -> put(node.literal)
        else -> inside(style)
    }
}
