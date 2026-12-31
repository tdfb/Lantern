package lantern.core

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.security.KeyStore
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.X509KeyManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.json.JSONObject
import org.junit.Assume.assumeNotNull
import org.junit.Before
import org.junit.Test

/**
 * The phone's side against the real gateway, with a stand-in for llama-server.
 * Skipped unless LANTERN_GATEWAY names the built program.
 */
class GatewayTest {
    private val program: String? = System.getenv("LANTERN_GATEWAY")
    private lateinit var dir: File
    private lateinit var llama: HttpServer
    private var served: Process? = null
    private var port = 0

    @Before
    fun start() {
        assumeNotNull(program)
        dir = Files.createTempDirectory("lantern").toFile()
        llama = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        // one thread per request: a reply being streamed mustn't block the rest
        llama.executor = Executors.newCachedThreadPool()
        llama.createContext("/") { exchange ->
            if (exchange.requestURI.path == "/v1/chat/completions") {
                chatting(exchange)
                return@createContext
            }
            val answer = when (exchange.requestURI.path) {
                "/v1/models" -> """{"data":[{"id":"/m/Qwen4-35B-Q4_K_M.gguf"}]}"""
                else -> """{"chat_template":""}"""
            }.toByteArray()
            exchange.sendResponseHeaders(200, answer.size.toLong())
            exchange.responseBody.use { it.write(answer) }
        }
        llama.start()
        serve(emptyMap())
    }

    private fun restartWith(environment: Map<String, String>) {
        served?.destroy()
        served?.waitFor(5, TimeUnit.SECONDS)
        File(dir, "lantern/serving.json").delete()
        serve(environment)
    }

    private fun serve(environment: Map<String, String>) {
        port = ServerSocket(0).use { it.localPort }
        served = gateway(
            "serve", "--listen", "127.0.0.1", "--port", "$port",
            "--upstream-port", "${llama.address.port}",
        ).apply { environment().putAll(environment) }
            .redirectErrorStream(true)
            .redirectOutput(File(dir, "serve.log")).start()
        val deadline = System.currentTimeMillis() + 10_000
        while (!File(dir, "lantern/serving.json").exists()) {
            check(System.currentTimeMillis() < deadline) { "the gateway didn't start" }
            Thread.sleep(50)
        }
        Thread.sleep(200)
    }

    /** What the stand-in was last asked, and how it answers. */
    private var asked: JSONObject? = null
    private var reply: (OutputStream) -> Unit = {}
    private var refusal: Pair<Int, String>? = null
    private val hungUp = CountDownLatch(1)

    private fun chatting(exchange: HttpExchange) {
        asked = JSONObject(exchange.requestBody.readBytes().decodeToString())
        refusal?.let { (status, body) ->
            val answer = body.toByteArray()
            exchange.sendResponseHeaders(status, answer.size.toLong())
            exchange.responseBody.use { it.write(answer) }
            return
        }
        exchange.responseHeaders.add("Content-Type", "text/event-stream")
        exchange.sendResponseHeaders(200, 0)
        try {
            exchange.responseBody.use(reply)
        } catch (e: IOException) {
            hungUp.countDown()
        }
    }

    private fun OutputStream.event(data: String) {
        write("data: $data\n\n".toByteArray())
        flush()
    }

    private fun delta(field: String, text: String) =
        """{"choices":[{"delta":{"$field":"$text"},"finish_reason":null}]}"""

    private fun finish(why: String) = """{"choices":[{"delta":{},"finish_reason":"$why"}]}"""

    /** A paired phone that has seen the model. */
    private fun paired(): Gateway {
        val (identity, _) = phone("talker")
        val pairing = Pairing()
        val gateway = connect(pairing.offer, identity)
        gateway.pair(pairing.offer.token, "talker")
        pairing.answer(yes = true)
        gateway.models()
        return gateway
    }

    private fun Gateway.say(level: String? = "low") =
        chat("/m/Qwen4-35B-Q4_K_M.gguf", listOf(Said(true, "hello")), level)

    @Test
    fun streamsAReply() {
        val gateway = paired()
        reply = {
            it.event("""{"choices":[{"delta":{"role":"assistant","content":null}}]}""")
            it.event(delta("reasoning_content", "hmm"))
            it.event(delta("content", "Hi "))
            it.event(delta("content", "there"))
            it.event(finish("stop"))
            it.event("[DONE]")
        }
        val pieces = mutableListOf<Piece>()
        assertEquals(End.FINISHED, gateway.say().read { pieces += it })
        assertEquals(
            listOf(Piece.Thought("hmm"), Piece.Words("Hi "), Piece.Words("there")),
            pieces,
        )
        assertEquals("low", asked!!.getString("reasoning_effort"))
        assertEquals("hello", asked!!.getJSONArray("messages").getJSONObject(0).getString("content"))
    }

    @Test
    fun saysWhenTheModelRanOutOfRoom() {
        val gateway = paired()
        reply = {
            it.event(delta("content", "Once"))
            it.event(finish("length"))
            it.event("[DONE]")
        }
        assertEquals(End.OUT_OF_ROOM, gateway.say().read {})
    }

    @Test
    fun aReplyThatBreaksOffIsNotAWholeOne() {
        val gateway = paired()
        reply = { it.event(delta("content", "Once")) }
        assertThrows(Failure.CutOff::class.java) { gateway.say().read {} }
    }

    @Test
    fun stopReachesLlamaServer() {
        val gateway = paired()
        reply = {
            while (true) {
                it.event(delta("content", "more "))
                Thread.sleep(20)
            }
        }
        val answer = gateway.say()
        assertEquals(End.STOPPED, answer.read { answer.stop() })
        assertTrue("llama-server went on writing", hungUp.await(10, TimeUnit.SECONDS))
    }

    @Test
    fun explainsWhyThereIsNoReply() {
        val gateway = paired()
        refusal = 400 to """{"error":{"type":"exceed_context_size_error","message":"too many"}}"""
        assertThrows(Failure.TooLong::class.java) { gateway.say().read {} }
        refusal = 500 to """{"error":{"type":"server_error","message":"out of memory"}}"""
        val failure = assertThrows(Failure.Unexpected::class.java) { gateway.say().read {} }
        assertEquals("out of memory", failure.what)
        refusal = null
        assertThrows(Failure.ModelChanged::class.java) { gateway.say("medium").read {} }
    }

    /** With the real engines: set LANTERN_SPEECH_DATA to where deploy/speech.sh put them. */
    @Test
    fun hearsWhatItSaid() {
        val data = System.getenv("LANTERN_SPEECH_DATA")
        assumeNotNull(data)
        restartWith(mapOf("XDG_DATA_HOME" to data))
        val gateway = paired()
        assertEquals(Speech(true, listOf("en", "pt")), gateway.speech())
        val english = gateway.transcribe(gateway.speak("Tomorrow we will walk along the river."), null)
        assertTrue(english, "river" in english.lowercase())
        val portuguese = gateway.transcribe(gateway.speak("Amanhã vamos caminhar perto do rio."), "pt")
        assertTrue(portuguese, "caminhar" in portuguese.lowercase())
    }

    @After
    fun stop() {
        served?.destroy()
        served?.waitFor(5, TimeUnit.SECONDS)
        if (program != null) {
            llama.stop(0)
            dir.deleteRecursively()
        }
    }

    private fun gateway(vararg args: String) = ProcessBuilder(program, *args)
        .redirectErrorStream(true)
        .apply { environment()["XDG_CONFIG_HOME"] = dir.path }

    /** A key and certificate for a pretend phone. */
    private fun phone(name: String): Pair<X509KeyManager, String> {
        fun openssl(vararg args: String) = check(
            ProcessBuilder("openssl", *args).directory(dir)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start().waitFor() == 0,
        )
        openssl(
            "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes",
            "-days", "2", "-subj", "/CN=$name", "-keyout", "$name.key", "-out", "$name.crt",
        )
        openssl("pkcs12", "-export", "-inkey", "$name.key", "-in", "$name.crt", "-out", "$name.p12", "-passout", "pass:test")
        val store = KeyStore.getInstance("PKCS12")
        File(dir, "$name.p12").inputStream().use { store.load(it, "test".toCharArray()) }
        val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        factory.init(store, "test".toCharArray())
        val certificate = store.getCertificate(store.aliases().nextElement()) as java.security.cert.X509Certificate
        return factory.keyManagers.filterIsInstance<X509KeyManager>().first() to fingerprintOf(certificate)
    }

    /** A running "pair" command, read up to the things a person would look for. */
    private inner class Pairing {
        private val process = gateway("pair", "--text").start()
        private val output = StringBuilder()

        fun readUntil(found: (String) -> Boolean): String {
            val input = process.inputStream
            while (!found(output.toString())) {
                val byte = input.read()
                check(byte >= 0) { "pair ended early:\n$output" }
                output.append(byte.toChar())
            }
            return output.toString()
        }

        val offer: Offer by lazy {
            val text = readUntil { Regex("""\n\{[^\n]*}\n""").containsMatchIn(it) }
            parseOffer(Regex("""\n(\{[^\n]*})\n""").find(text)!!.groupValues[1])!!
        }

        /** Answers the question, and returns the code the desktop showed. */
        fun answer(yes: Boolean): String {
            val asked = readUntil { "[y/N]" in it }
            process.outputStream.apply {
                write(if (yes) "y\n".toByteArray() else "n\n".toByteArray())
                flush()
            }
            check(process.waitFor(10, TimeUnit.SECONDS))
            return Regex("""Its code is ([0-9A-F-]+)\.""").find(asked)!!.groupValues[1]
        }

        fun end() = process.destroy()
    }

    private fun connect(offer: Offer, identity: X509KeyManager, pin: String = offer.fingerprint) =
        Gateway(pinnedClient(pin, identity), offer.hosts, offer.port)

    @Test
    fun pairsAndListsTheModel() {
        val (identity, print) = phone("mine")
        val pairing = Pairing()
        val gateway = connect(pairing.offer, identity)
        assertEquals(PairState.WAITING, gateway.pair(pairing.offer.token, "test phone"))
        assertEquals(PairState.WAITING, gateway.pairStatus())
        assertEquals(shortCode(print), pairing.answer(yes = true))
        assertEquals(PairState.PAIRED, gateway.pairStatus())
        val model = gateway.models().single()
        assertEquals("high", model.defaultLevel)
        assertEquals(listOf("off", "low", "high", "xhigh"), model.levels)

        llama.stop(0)
        assertThrows(Failure.NoModel::class.java) { gateway.models() }

        check(gateway("revoke", "test phone").start().waitFor() == 0)
        assertThrows(Failure.NotAccepted::class.java) { gateway.models() }
        // and again on a fresh connection
        assertThrows(Failure.NotAccepted::class.java) { connect(pairing.offer, identity).models() }
    }

    @Test
    fun sayingNoRefuses() {
        val (identity, _) = phone("stranger")
        val pairing = Pairing()
        val gateway = connect(pairing.offer, identity)
        assertEquals(PairState.WAITING, gateway.pair(pairing.offer.token, "stranger"))
        pairing.answer(yes = false)
        // the offer is gone with the command, so it can't even connect
        assertThrows(Failure.NotAccepted::class.java) { gateway.models() }
    }

    @Test
    fun refusesAnotherDesktop() {
        val (identity, _) = phone("careful")
        val pairing = Pairing()
        val wrong = connect(pairing.offer, identity, pin = "00".repeat(32))
        assertThrows(Failure.WrongDesktop::class.java) { wrong.pair(pairing.offer.token, "careful") }
        pairing.end()
    }

    @Test
    fun saysWhenNothingAnswers() {
        val (identity, _) = phone("lonely")
        val closed = ServerSocket(0).use { it.localPort }
        val gateway = Gateway(pinnedClient("00".repeat(32), identity), listOf("127.0.0.1"), closed)
        assertThrows(Failure.Unreachable::class.java) { gateway.models() }
    }
}
