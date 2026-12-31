package lantern.app

import android.app.Application
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import lantern.core.Failure
import lantern.core.Model
import lantern.core.Offer
import lantern.core.PairState
import lantern.core.fingerprintOf
import lantern.core.parseOffer
import lantern.core.shortCode

sealed interface Screen {
    /** Not paired. [problem] says why the last attempt failed. */
    data class Start(val problem: String? = null) : Screen

    data object Scanning : Screen

    /** Waiting for the yes at the desktop. */
    data class Pairing(val code: String?) : Screen

    data class Paired(val desktop: Desktop, val link: Link) : Screen
}

/** How things stand with a paired desktop. */
sealed interface Link {
    data object Checking : Link
    data class Ready(val model: Model?) : Link
    data class Problem(val what: String) : Link
}

class LanternViewModel(app: Application) : AndroidViewModel(app) {
    private val store = DesktopStore(app)
    private var work: Job? = null

    var screen: Screen by mutableStateOf(
        store.load()?.takeIf { DeviceKey.exists() }
            ?.let { Screen.Paired(it, Link.Checking) }
            ?: Screen.Start(),
    )
        private set

    fun scan() {
        screen = Screen.Scanning
    }

    fun cancel() {
        work?.cancel()
        screen = Screen.Start()
    }

    fun complain(problem: String) {
        screen = Screen.Start(problem)
    }

    fun scanned(text: String) {
        // the camera can report one code several times
        if (screen != Screen.Scanning) return
        val offer = parseOffer(text) ?: return complain("That isn't a Lantern pairing code.")
        screen = Screen.Pairing(null)
        work = viewModelScope.launch {
            screen = try {
                pair(offer)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Failure) {
                Screen.Start(whilePairing(e))
            } catch (e: Exception) {
                Screen.Start("Pairing failed: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private suspend fun pair(offer: Offer): Screen {
        val desktop = Desktop(offer.fingerprint, offer.hosts, offer.port)
        val (gateway, code) = io {
            DeviceKey.create()
            desktop.gateway() to shortCode(fingerprintOf(DeviceKey.certificate()))
        }
        var state = io { gateway.pair(offer.token, Build.MODEL) }
        screen = Screen.Pairing(code)
        // the desktop gives the whole offer five minutes
        val deadline = SystemClock.elapsedRealtime() + 5 * 60_000
        while (state == PairState.WAITING && SystemClock.elapsedRealtime() < deadline) {
            delay(1000)
            state = try {
                io { gateway.pairStatus() }
            } catch (e: Failure.Unreachable) {
                PairState.WAITING // a lost packet shouldn't end the wait
            }
        }
        if (state != PairState.PAIRED) {
            return Screen.Start("Not paired: the desktop said no, or the code ran out.")
        }
        store.save(desktop)
        return Screen.Paired(desktop, Link.Checking)
    }

    /** Asks the paired desktop what it is running. */
    fun check() {
        val paired = screen as? Screen.Paired ?: return
        work?.cancel()
        screen = paired.copy(link = Link.Checking)
        work = viewModelScope.launch {
            val link = try {
                Link.Ready(io { paired.desktop.gateway().models().firstOrNull() })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Failure) {
                Link.Problem(whenPaired(e))
            } catch (e: Exception) {
                Link.Problem("Something went wrong: ${e.message ?: e.javaClass.simpleName}")
            }
            screen = paired.copy(link = link)
        }
    }

    /** You said no to local network access, so there is nothing to try. */
    fun blocked() {
        val paired = screen as? Screen.Paired ?: return
        screen = paired.copy(
            link = Link.Problem(
                "Lantern isn't allowed to reach your own network. " +
                    "Allow it in the phone's settings.",
            ),
        )
    }

    fun unpair() {
        work?.cancel()
        store.clear()
        DeviceKey.delete()
        screen = Screen.Start()
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private fun whilePairing(failure: Failure) = when (failure) {
        is Failure.Unreachable -> UNREACHABLE
        is Failure.WrongDesktop ->
            "Something else answered at that address, so nothing was sent to it."
        is Failure.NotAccepted ->
            "That code has run out or was already used. Run \"pair\" again on the desktop."
        is Failure.NoModel -> NO_MODEL
        is Failure.Unexpected -> "The desktop gave ${failure.what}."
    }

    private fun whenPaired(failure: Failure) = when (failure) {
        is Failure.Unreachable -> UNREACHABLE
        is Failure.WrongDesktop ->
            "Another computer answered at the desktop's address, so nothing was sent to it."
        is Failure.NotAccepted ->
            "Your desktop no longer accepts this phone. Unpair here, then pair again."
        is Failure.NoModel -> NO_MODEL
        is Failure.Unexpected -> "The desktop gave ${failure.what}."
    }

    private companion object {
        const val UNREACHABLE =
            "Can't reach your desktop. Is it on, is this the same Wi-Fi, and does its firewall allow your network?"
        const val NO_MODEL = "No model is running on your desktop."
    }
}
