package lantern.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
private fun Page(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        content()
    }
}

@Composable
private fun Words(text: String) = Text(text, textAlign = TextAlign.Center)

@Composable
private fun Problem(text: String) =
    Text(text, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)

@Composable
fun StartScreen(problem: String?, onScan: () -> Unit) = Page("Lantern") {
    Words("On your desktop, run\nlantern-gateway pair\nthen scan the code it shows.")
    if (problem != null) Problem(problem)
    Button(onClick = onScan) { Text("Scan QR code") }
}

@Composable
fun ScanScreen(onText: (String) -> Unit, onNoCamera: () -> Unit, onCancel: () -> Unit) = Page("Scan the code") {
    Scanner(onText, onNoCamera, Modifier.fillMaxWidth().aspectRatio(3f / 4f).clipToBounds())
    TextButton(onClick = onCancel) { Text("Cancel") }
}

@Composable
fun PairingScreen(code: String?, onCancel: () -> Unit) = Page("Pairing") {
    if (code == null) {
        CircularProgressIndicator()
    } else {
        Words("This phone's code")
        Text(
            code,
            style = MaterialTheme.typography.headlineSmall,
            fontFamily = FontFamily.Monospace,
        )
        Words("Check that your desktop shows the same, then type y there.")
        CircularProgressIndicator()
    }
    TextButton(onClick = onCancel) { Text("Cancel") }
}
