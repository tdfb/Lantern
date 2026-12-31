package lantern.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            LanternTheme {
                Surface { Box(Modifier.safeDrawingPadding()) { Lantern() } }
            }
        }
    }
}

/** From Android 17, talking to your own network needs your permission. */
private val network: List<String> =
    if (Build.VERSION.SDK_INT >= 37) listOf(Manifest.permission.ACCESS_LOCAL_NETWORK)
    else emptyList()

@Composable
private fun Lantern(model: LanternViewModel = viewModel()) {
    val context = LocalContext.current
    fun missing(wanted: List<String>) = wanted.filter {
        ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
    }

    val askToScan = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        if (missing(listOf(Manifest.permission.CAMERA) + network).isEmpty()) {
            model.scan()
        } else {
            model.complain(
                "Lantern needs the camera to scan the code, and access to your own network. " +
                    "Allow them in the phone's settings.",
            )
        }
    }
    val askToConnect = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        if (missing(network).isEmpty()) model.check() else model.blocked()
    }

    val askToRecord = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> if (granted) model.talk() else model.noMicrophone() }

    fun talk() {
        val record = Manifest.permission.RECORD_AUDIO
        if (model.mic == Mic.IDLE && missing(listOf(record)).isNotEmpty()) askToRecord.launch(record)
        else model.talk()
    }

    // nothing listens or talks once the app has left the screen
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { model.hidden() }

    fun scan() {
        val wanted = missing(listOf(Manifest.permission.CAMERA) + network)
        if (wanted.isEmpty()) model.scan() else askToScan.launch(wanted.toTypedArray())
    }

    fun connect() {
        val wanted = missing(network)
        if (wanted.isEmpty()) model.check() else askToConnect.launch(wanted.toTypedArray())
    }

    BackHandler(enabled = model.screen is Screen.Scanning || model.screen is Screen.Pairing) {
        model.cancel()
    }

    when (val screen = model.screen) {
        is Screen.Start -> StartScreen(screen.problem, onScan = ::scan)
        Screen.Scanning -> ScanScreen(
            onText = model::scanned,
            onNoCamera = { model.complain("This phone has no camera that Lantern can use.") },
            onCancel = model::cancel,
        )
        is Screen.Pairing -> PairingScreen(screen.code, onCancel = model::cancel)
        is Screen.Chat -> {
            // and on coming back: the model on the desktop may have changed
            LifecycleResumeEffect(screen.desktop) {
                connect()
                onPauseOrDispose {}
            }
            ChatScreen(model, onCheck = ::connect, onTalk = ::talk)
        }
    }
}
