package lantern.core

import java.io.IOException
import okhttp3.Call
import org.json.JSONException
import org.json.JSONObject

/** One message, as the model is given it. */
data class Said(val mine: Boolean, val text: String)

/** A question and what came of it. */
data class Exchange(val question: String, val answer: String)

/**
 * What to send with a new [question]. A question that never got an answer is
 * left out, so that the two sides still take turns. What the model thought is
 * never sent back.
 */
fun conversation(earlier: List<Exchange>, question: String): List<Said> =
    earlier.filter { it.answer.isNotBlank() }
        .flatMap { listOf(Said(true, it.question), Said(false, it.answer)) } +
        Said(true, question)

/** A bit of a reply, as it arrives. */
sealed interface Piece {
    data class Thought(val text: String) : Piece
    data class Words(val text: String) : Piece
}

/** How a reply ended, when nothing went wrong. */
enum class End { FINISHED, OUT_OF_ROOM, STOPPED }

/** A reply on its way. */
class Reply internal constructor(
    private val call: Call,
    private val explain: (IOException) -> Failure,
) {
    /** Ends it, from any thread. llama-server then stops too. */
    fun stop() = call.cancel()

    /** Blocks until the reply ends, handing over each piece. Call it once. */
    fun read(onPiece: (Piece) -> Unit): End {
        var started = false
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) throw refusal(response.code, response.body.string())
                started = true
                val source = response.body.source()
                var end: End? = null
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    val failed = line.startsWith("error:")
                    if (!failed && !line.startsWith("data:")) continue
                    val data = line.substringAfter(':').trim()
                    if (data == "[DONE]") return end ?: End.FINISHED

                    val json = JSONObject(data)
                    val error = json.optJSONObject("error") ?: json.takeIf { failed }
                    if (error != null) throw complaint(error, "an error")

                    val choice = json.optJSONArray("choices")?.optJSONObject(0) ?: continue
                    val delta = choice.optJSONObject("delta")
                    delta?.text("reasoning_content")?.let { onPiece(Piece.Thought(it)) }
                    delta?.text("content")?.let { onPiece(Piece.Words(it)) }
                    when (choice.text("finish_reason")) {
                        null -> {}
                        "length" -> end = End.OUT_OF_ROOM
                        else -> end = End.FINISHED
                    }
                }
                // a reply that just stops short must not pass for a whole one
                if (call.isCanceled()) return End.STOPPED
                return end ?: throw Failure.CutOff()
            }
        } catch (e: IOException) {
            if (call.isCanceled()) return End.STOPPED
            throw if (started) Failure.CutOff() else explain(e)
        } catch (e: JSONException) {
            throw Failure.Unexpected("an answer that can't be read")
        }
    }

    private fun refusal(status: Int, body: String): Failure = when (status) {
        403 -> Failure.NotAccepted()
        409 -> Failure.ModelChanged()
        413 -> Failure.TooLong()
        502 -> Failure.NoModel()
        else -> {
            val error = try {
                JSONObject(body).optJSONObject("error")
            } catch (e: JSONException) {
                null
            }
            if (error == null) Failure.Unexpected("status $status")
            else complaint(error, "status $status")
        }
    }

    private fun complaint(error: JSONObject, otherwise: String): Failure =
        if (error.text("type") == "exceed_context_size_error") Failure.TooLong()
        else Failure.Unexpected(error.text("message") ?: otherwise)
}

// Android's org.json reads a null as the word "null"
private fun JSONObject.text(key: String): String? =
    if (isNull(key)) null else optString(key).ifEmpty { null }
