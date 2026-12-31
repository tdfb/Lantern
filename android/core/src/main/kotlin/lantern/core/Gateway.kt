package lantern.core

import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Why something didn't work, in the terms a person can act on. */
sealed class Failure : Exception() {
    /** Nothing answered: the desktop is off, or this isn't its network. */
    class Unreachable : Failure()

    /** Something answered with another certificate. */
    class WrongDesktop : Failure()

    /** The desktop turned this phone away: unpaired, revoked or too late. */
    class NotAccepted : Failure()

    /** The gateway is there and llama-server isn't. */
    class NoModel : Failure()

    /** The model was changed and doesn't have the level asked for. */
    class ModelChanged : Failure()

    /** The conversation no longer fits in the model's context. */
    class TooLong : Failure()

    /** The connection was lost part way through a reply. */
    class CutOff : Failure()

    class Unexpected(val what: String) : Failure()
}

enum class PairState { PAIRED, WAITING, REFUSED }

data class Model(
    val id: String,
    val name: String,
    val levels: List<String>,
    val defaultLevel: String?,
)

/** The gateway's requests. Every call blocks, and fails with a [Failure]. */
class Gateway(
    private val client: OkHttpClient,
    private val hosts: List<String>,
    private val port: Int,
) {
    // the address that last answered is tried first
    @Volatile
    private var last = 0

    fun pair(token: String, name: String): PairState {
        val body = JSONObject().put("token", token).put("name", name).toString()
        return ask("/pair", body) { status, _ -> pairState(status) }
    }

    fun pairStatus(): PairState = ask("/pair/status") { status, _ -> pairState(status) }

    fun models(): List<Model> = ask("/lantern/models") { status, text ->
        when {
            status == 403 -> throw Failure.NotAccepted()
            status == 502 -> throw Failure.NoModel()
            status != 200 -> throw Failure.Unexpected("status $status")
            else -> parseModels(text)
        }
    }

    /**
     * Asks for a reply, to the address that last answered; call [models] first
     * to find it. Nothing is sent until the reply is read.
     */
    fun chat(model: String, said: List<Said>, level: String?): Reply {
        val messages = JSONArray()
        for (one in said) {
            messages.put(
                JSONObject().put("role", if (one.mine) "user" else "assistant").put("content", one.text),
            )
        }
        val body = JSONObject().put("model", model).put("messages", messages).put("stream", true)
        if (level != null) body.put("lantern_level", level)
        val request = Request.Builder()
            .url("https://${hosts[last]}:$port/v1/chat/completions")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        // a long prompt can take minutes before the first word
        val patient = client.newBuilder().readTimeout(10, TimeUnit.MINUTES).build()
        return Reply(patient.newCall(request), ::explain)
    }

    private fun pairState(status: Int) = when (status) {
        200 -> PairState.PAIRED
        202 -> PairState.WAITING
        403 -> PairState.REFUSED
        else -> throw Failure.Unexpected("status $status")
    }

    private fun parseModels(text: String): List<Model> = try {
        val listed = JSONObject(text).getJSONArray("models")
        (0 until listed.length()).map { i ->
            val model = listed.getJSONObject(i)
            val levels = model.optJSONArray("levels")
            Model(
                id = model.getString("id"),
                name = model.getString("name"),
                levels = if (levels == null) emptyList()
                else (0 until levels.length()).map { levels.getString(it) },
                defaultLevel = if (model.isNull("default_level")) null
                else model.getString("default_level"),
            )
        }
    } catch (e: JSONException) {
        throw Failure.Unexpected("an answer that can't be read")
    }

    /** Sends a request to the first address that takes it. */
    private fun <T> ask(path: String, body: String? = null, read: (Int, String) -> T): T {
        var failure: Failure = Failure.Unreachable()
        for (step in hosts.indices) {
            val i = (last + step) % hosts.size
            val request = Request.Builder().url("https://${hosts[i]}:$port$path")
            if (body != null) request.post(body.toRequestBody("application/json".toMediaType()))
            try {
                client.newCall(request.build()).execute().use { response ->
                    last = i
                    return read(response.code, response.body.string())
                }
            } catch (e: IOException) {
                val seen = explain(e)
                // "nothing there" says the least, so anything else wins
                if (seen !is Failure.Unreachable) failure = seen
            }
        }
        throw failure
    }

    private fun explain(e: IOException): Failure {
        val chain = generateSequence<Throwable>(e) { it.cause }.take(8).toList()
        return when {
            chain.any { it is NotTheDesktop } -> Failure.WrongDesktop()
            // with TLS 1.3 the gateway's refusal of our certificate arrives as
            // an alert after the handshake looks finished
            chain.any { it is SSLException && refusesUs(it.message.orEmpty()) } ->
                Failure.NotAccepted()
            else -> Failure.Unreachable()
        }
    }

    private fun refusesUs(message: String): Boolean {
        val said = message.lowercase().replace('_', ' ')
        return listOf("unknown ca", "bad certificate", "certificate required", "certificate unknown")
            .any { it in said }
    }
}
