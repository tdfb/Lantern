package lantern.app

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import lantern.core.Block
import lantern.core.Span
import lantern.core.blocks

/** A reply's Markdown. Links and images are only ever text. */
@Composable
fun Markdown(source: String) {
    val parsed = remember(source) { blocks(source) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        parsed.forEach { block ->
            val indent = Modifier.padding(start = (16 * block.place.depth).dp)
            val colour =
                if (block.place.quoted) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onSurface
            when (block) {
                is Block.Prose -> Row(indent) {
                    block.marker?.let { Text("$it ", color = colour) }
                    Text(
                        styled(block.spans),
                        color = colour,
                        style = when (block.heading) {
                            0 -> MaterialTheme.typography.bodyLarge
                            1 -> MaterialTheme.typography.headlineSmall
                            2 -> MaterialTheme.typography.titleLarge
                            else -> MaterialTheme.typography.titleMedium
                        },
                    )
                }
                is Block.Source -> CodeBlock(block, indent)
                is Block.Table -> Table(block, indent)
                is Block.Rule -> HorizontalDivider(indent)
            }
        }
    }
}

@Composable
private fun styled(spans: List<Span>): AnnotatedString {
    val inCode = MaterialTheme.colorScheme.tertiary
    return buildAnnotatedString {
        spans.forEach { span ->
            withStyle(
                SpanStyle(
                    fontWeight = if (span.bold) FontWeight.Bold else null,
                    fontStyle = if (span.italic) FontStyle.Italic else null,
                    fontFamily = if (span.code) FontFamily.Monospace else null,
                    textDecoration = if (span.struck) TextDecoration.LineThrough else null,
                    color = if (span.code) inCode else Color.Unspecified,
                ),
            ) { append(span.text) }
        }
    }
}

@Composable
private fun CodeBlock(block: Block.Source, modifier: Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column {
            // selecting the code shouldn't pick up the label and the button
            DisableSelection {
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        block.language,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    CopyButton("Copy code", block.code)
                }
            }
            Text(
                block.code,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodyMedium,
                softWrap = false,
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            )
        }
    }
}

@Composable
private fun Table(table: Block.Table, modifier: Modifier) {
    Column(modifier.horizontalScroll(rememberScrollState())) {
        table.rows.forEachIndexed { i, row ->
            Row {
                row.forEach { cell ->
                    Text(
                        styled(cell),
                        fontWeight = if (i == 0) FontWeight.Bold else null,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.width(130.dp).padding(end = 12.dp, top = 4.dp, bottom = 4.dp),
                    )
                }
            }
            if (i == 0) HorizontalDivider(Modifier.width((130 * row.size).dp))
        }
    }
}

/** Copies [text], and says so for a moment. */
@Composable
fun CopyButton(label: String, text: String) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    TextButton(
        onClick = {
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("Lantern", text))
            copied = true
        },
    ) { Text(if (copied) "Copied" else label) }
}
