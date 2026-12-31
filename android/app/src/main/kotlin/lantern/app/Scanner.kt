package lantern.app

import android.util.Size
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.Executors
import kotlinx.coroutines.awaitCancellation
import lantern.core.readQr

/** The camera's view, reporting the text of any QR code it sees. */
@Composable
fun Scanner(onText: (String) -> Unit, onNoCamera: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val report by rememberUpdatedState(onText)
    var surface by remember { mutableStateOf<SurfaceRequest?>(null) }

    // runs for as long as the scanner is on the screen
    LaunchedEffect(owner) {
        val preview = Preview.Builder().build()
        preview.setSurfaceProvider { surface = it }

        val analysis = ImageAnalysis.Builder()
            // a code drawn in a terminal needs more than the usual 640x480
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(1280, 720),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                        ),
                    )
                    .build(),
            )
            .build()
        val reading = Executors.newSingleThreadExecutor()
        val screen = ContextCompat.getMainExecutor(context)
        analysis.setAnalyzer(reading) { picture ->
            val text = picture.use(::decode)
            if (text != null) screen.execute { report(text) }
        }

        var cameras: ProcessCameraProvider? = null
        try {
            cameras = ProcessCameraProvider.awaitInstance(context)
            try {
                cameras.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (_: IllegalArgumentException) {
                onNoCamera()
            }
            awaitCancellation()
        } finally {
            analysis.clearAnalyzer()
            cameras?.unbind(preview, analysis)
            reading.shutdown()
        }
    }

    surface?.let { CameraXViewfinder(surfaceRequest = it, modifier = modifier) }
}

private fun decode(picture: ImageProxy): String? {
    // the first plane is the brightness, which is all a QR code needs
    val plane = picture.planes[0]
    val grey = ByteArray(plane.buffer.remaining())
    plane.buffer.get(grey)
    return readQr(grey, plane.rowStride, picture.width, picture.height)
}
