package lantern.app

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import lantern.core.End
import lantern.core.Exchange
import lantern.core.Failure
import lantern.core.Gateway
import lantern.core.Model
import lantern.core.Offer
import lantern.core.PairState
import lantern.core.Piece
import lantern.core.Reply
import lantern.core.Speech
import lantern.core.conversation
import lantern.core.fingerprintOf
import lantern.core.parseOffer
import lantern.core.pieces
import lantern.core.shortCode
import lantern.core.speakable

sealed interface Screen {
    /** Not paired. [problem] says why the last attempt failed. */
    data class Start(val problem: String? = null) : Screen

    data object Scanning : Screen

    /** Waiting for the yes at the desktop. */
    data class Pairing(val code: String?) : Screen

    data class Chat(val desktop: Desktop) : Screen
}

/** A question and the reply to it, as they are on screen. */
class Turn(val question: String) {
    var thought by mutableStateOf("")
    var answer by mutableStateOf("")

    /** The model that was asked. */
    var model by mutableStateOf<String?>(null)

    /** What went wrong, or how the reply was cut short. */
    var note by mutableStateOf<String?>(null)
    var running by mutableStateOf(true)
}

/** Where a spoken question is. */
enum class Mic { IDLE, RECORDING, WRITING }

class LanternViewModel(app: Application) : AndroidViewModel(app) {
    private val store = DesktopStore(app)
    private val choices = app.getSharedPreferences("chat", Context.MODE_PRIVATE)
    private var work: Job? = null

    // the conversation; it lasts as long as the app does, until history is built
    val turns = mutableStateListOf<Turn>()
    var draft by mutableStateOf("")

    var model by mutableStateOf<Model?>(null)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    var checking by mutableStateOf(false)
        private set

    /** The thinking level picked for the running model, if it has any. */
    var level by mutableStateOf<String?>(null)
        private set

    val busy get() = turns.lastOrNull()?.running == true

    /** What the desktop can do with speech. */
    var speech by mutableStateOf(Speech())
        private set
    var mic by mutableStateOf(Mic.IDLE)
        private set

    /** The reply being read aloud. */
    var reading by mutableStateOf<Turn?>(null)
        private set

    /** What last went wrong with speech. */
    var speechProblem by mutableStateOf<String?>(null)
        private set

    var readReplies by mutableStateOf(choices.getBoolean("read", false))
        private set

    /** The language you speak: "en", "pt", or null to let Whisper tell. */
    var language by mutableStateOf(choices.getString("language", null))
        private set

    private var recorder: Recorder? = null
    private var writing: Job? = null
    private var talking: Job? = null

    private var gateway: Gateway? = null
    private var answering: Job? = null
    private var reply: Reply? = null

    var screen: Screen by mutableStateOf(
        store.load()?.takeIf { DeviceKey.exists() }
            ?.let { Screen.Chat(it) }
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
        return Screen.Chat(desktop)
    }

    private fun gateway(): Gateway? {
        val desktop = (screen as? Screen.Chat)?.desktop ?: return null
        return gateway ?: desktop.gateway().also { gateway = it }
    }

    /** Asks the paired desktop what it is running. */
    fun check() {
        if (busy) return
        work?.cancel()
        checking = true
        work = viewModelScope.launch {
            try {
                val found = io { gateway()?.models()?.firstOrNull() }
                show(found)
                problem = if (found == null) NO_MODEL else null
                speech = io { gateway()?.speech() } ?: Speech()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Failure) {
                problem = whenPaired(e)
            } catch (e: Exception) {
                problem = "Something went wrong: ${e.message ?: e.javaClass.simpleName}"
            }
            checking = false
        }
    }

    /** You said no to local network access, so there is nothing to try. */
    fun blocked() {
        problem = "Lantern isn't allowed to reach your own network. " +
            "Allow it in the phone's settings."
    }

    private fun show(found: Model?) {
        model = found
        level = found?.let { m ->
            choices.getString("level:${m.name}", null)?.takeIf { it in m.levels } ?: m.defaultLevel
        }
    }

    fun pick(chosen: String) {
        val running = model ?: return
        level = chosen
        choices.edit { putString("level:${running.name}", chosen) }
    }

    fun send() {
        val question = draft.trim()
        if (question.isEmpty() || busy) return
        draft = ""
        ask(question)
    }

    fun noMicrophone() {
        speechProblem = "Lantern isn't allowed to use the microphone. Allow it in the phone's settings."
    }

    fun readReplies(on: Boolean) {
        readReplies = on
        choices.edit { putBoolean("read", on) }
        if (!on) quiet()
    }

    fun speakIn(chosen: String?) {
        language = chosen
        choices.edit { if (chosen == null) remove("language") else putString("language", chosen) }
    }

    /** Starts listening, or ends and writes down what was said. */
    fun talk() {
        when (mic) {
            Mic.IDLE -> listen()
            Mic.RECORDING -> write()
            Mic.WRITING -> {}
        }
    }

    private fun listen() {
        quiet()
        speechProblem = null
        recorder = Recorder.start(onFull = { viewModelScope.launch { write() } })
        if (recorder == null) {
            speechProblem = "The microphone can't be used just now."
        } else {
            mic = Mic.RECORDING
        }
    }

    private fun write() {
        if (mic != Mic.RECORDING) return
        val recording = recorder ?: return
        recorder = null
        mic = Mic.WRITING
        writing = viewModelScope.launch {
            try {
                val sound = io { recording.finish() }
                val words = io { gateway()?.transcribe(sound, language) }.orEmpty()
                if (words.isEmpty()) {
                    speechProblem = "Didn't catch anything."
                } else {
                    // added to what you had typed, for you to check and send
                    draft = listOf(draft.trimEnd(), words).filter { it.isNotEmpty() }.joinToString(" ")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Failure) {
                speechProblem = whenPaired(e)
            } catch (e: Exception) {
                speechProblem = "Something went wrong: ${e.message ?: e.javaClass.simpleName}"
            }
            mic = Mic.IDLE
        }
    }

    /** Drops a recording, and whatever is being written down. */
    fun forget() {
        recorder?.end()
        recorder = null
        writing?.cancel()
        mic = Mic.IDLE
    }

    /** Reads a reply aloud, a piece at a time. */
    fun read(turn: Turn) {
        quiet()
        speechProblem = null
        val gateway = gateway() ?: return
        val parts = pieces(speakable(turn.answer))
        if (parts.isEmpty()) return
        reading = turn
        talking = viewModelScope.launch {
            // a failure waits inside the result: let loose in "async", it would
            // take the whole app down
            fun fetch(part: String) = async(Dispatchers.IO) { runCatching { gateway.speak(part) } }
            try {
                var sound = fetch(parts.first())
                for (i in parts.indices) {
                    val ready = sound.await().getOrThrow()
                    // the next piece is made while this one plays
                    if (i + 1 < parts.size) sound = fetch(parts[i + 1])
                    play(ready)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Failure) {
                speechProblem = whenPaired(e)
            } catch (e: Exception) {
                speechProblem = "Couldn't read it aloud: ${e.message ?: e.javaClass.simpleName}"
            }
            reading = null
        }
    }

    fun quiet() {
        talking?.cancel()
        talking = null
        reading = null
    }

    /** The app is no longer on screen: no listening or talking from here. */
    fun hidden() {
        if (mic == Mic.RECORDING) forget()
        quiet()
    }

    override fun onCleared() {
        recorder?.end()
    }

    /** Asks the last question again. */
    fun retry() {
        if (busy) return
        quiet()
        ask(turns.removeLastOrNull()?.question ?: return)
    }

    /** Takes the last question back into the box, to change it. */
    fun edit() {
        if (busy) return
        quiet()
        draft = turns.removeLastOrNull()?.question ?: return
    }

    fun newChat() {
        stop()
        quiet()
        forget()
        speechProblem = null
        turns.clear()
        draft = ""
    }

    fun stop() {
        val turn = turns.lastOrNull()?.takeIf { it.running } ?: return
        val running = reply
        if (running != null) {
            running.stop()
        } else {
            // still finding the model: nothing has been asked yet
            answering?.cancel()
            turn.note = STOPPED
            turn.running = false
        }
    }

    private fun ask(question: String) {
        val gateway = gateway() ?: return
        val earlier = turns.map { Exchange(it.question, it.answer) }
        quiet()
        speechProblem = null
        val turn = Turn(question)
        turns.add(turn)
        work?.cancel()
        checking = false
        answering = viewModelScope.launch {
            var mine: Reply? = null
            try {
                // asked each time: you may have started another model since
                val found = io { gateway.models().firstOrNull() } ?: throw Failure.NoModel()
                show(found)
                problem = null
                turn.model = found.name
                val coming = gateway.chat(
                    found.id,
                    conversation(earlier, question),
                    level.takeIf { found.levels.isNotEmpty() },
                )
                mine = coming
                reply = coming
                turn.note = when (io { follow(coming, turn) }) {
                    End.FINISHED -> null
                    End.OUT_OF_ROOM -> "Cut short: the model ran out of room."
                    End.STOPPED -> STOPPED
                }
                if (readReplies && speech.speak.isNotEmpty() && turn.note != STOPPED && mic == Mic.IDLE) {
                    read(turn)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Failure) {
                turn.note = whenPaired(e)
            } catch (e: Exception) {
                turn.note = "Something went wrong: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                turn.running = false
                if (reply === mine) reply = null
            }
        }
    }

    /** Puts the reply on screen as it comes, a few times a second. */
    private fun follow(coming: Reply, turn: Turn): End {
        val thought = StringBuilder()
        val answer = StringBuilder()
        var shown = 0L
        fun show() {
            turn.thought = thought.toString()
            turn.answer = answer.toString()
        }
        try {
            return coming.read { piece ->
                when (piece) {
                    is Piece.Thought -> thought.append(piece.text)
                    is Piece.Words -> answer.append(piece.text)
                }
                val now = SystemClock.elapsedRealtime()
                if (now - shown >= 80) {
                    shown = now
                    show()
                }
            }
        } finally {
            show()
        }
    }

    fun unpair() {
        newChat()
        work?.cancel()
        store.clear()
        DeviceKey.delete()
        gateway = null
        model = null
        problem = null
        speech = Speech()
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
        is Failure.ModelChanged, is Failure.TooLong, is Failure.CutOff, is Failure.NoSpeech ->
            "Pairing failed: the desktop gave an answer that makes no sense here."
        is Failure.Unexpected -> "The desktop gave ${failure.what}."
    }

    private fun whenPaired(failure: Failure) = when (failure) {
        is Failure.Unreachable -> UNREACHABLE
        is Failure.WrongDesktop ->
            "Another computer answered at the desktop's address, so nothing was sent to it."
        is Failure.NotAccepted ->
            "Your desktop no longer accepts this phone. Unpair here, then pair again."
        is Failure.NoModel -> NO_MODEL
        is Failure.ModelChanged -> "The model on your desktop changed. Try again."
        is Failure.TooLong -> "This chat has grown too long for the model. Start a new one."
        is Failure.CutOff -> "The connection was lost before the reply was finished."
        is Failure.NoSpeech -> "Speech isn't set up on your desktop: see the README."
        is Failure.Unexpected -> "Error from the desktop: ${failure.what}"
    }

    private companion object {
        const val UNREACHABLE =
            "Can't reach your desktop. Is it on, is this the same Wi-Fi, and does its firewall allow your network?"
        const val NO_MODEL = "No model is running on your desktop."
        const val STOPPED = "Stopped."
    }
}
