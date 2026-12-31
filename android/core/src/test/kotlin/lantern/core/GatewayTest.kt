package lantern.core

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.security.KeyStore
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.X509KeyManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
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
        llama.createContext("/") { exchange ->
            val answer = when (exchange.requestURI.path) {
                "/v1/models" -> """{"data":[{"id":"/m/Qwen4-35B-Q4_K_M.gguf"}]}"""
                else -> """{"chat_template":""}"""
            }.toByteArray()
            exchange.sendResponseHeaders(200, answer.size.toLong())
            exchange.responseBody.use { it.write(answer) }
        }
        llama.start()
        port = ServerSocket(0).use { it.localPort }
        served = gateway(
            "serve", "--listen", "127.0.0.1", "--port", "$port",
            "--upstream-port", "${llama.address.port}",
        ).redirectOutput(File(dir, "serve.log")).start()
        val deadline = System.currentTimeMillis() + 10_000
        while (!File(dir, "lantern/serving.json").exists()) {
            check(System.currentTimeMillis() < deadline) { "the gateway didn't start" }
            Thread.sleep(50)
        }
        Thread.sleep(200)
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
