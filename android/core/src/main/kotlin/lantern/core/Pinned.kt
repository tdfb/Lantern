package lantern.core

import java.net.Proxy
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.TlsVersion

/** SHA-256 of a certificate, in hex, as the gateway writes it. */
fun fingerprintOf(certificate: X509Certificate): String =
    MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
        .joinToString("") { "%02x".format(it) }

/** The code the desktop shows before you say yes. */
fun shortCode(fingerprint: String): String =
    fingerprint.take(12).uppercase().chunked(4).joinToString("-")

class NotTheDesktop : CertificateException("not the paired desktop")

/** Trusts one certificate, the one named in the QR code, and no authority. */
private class Pin(private val fingerprint: String) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw NotTheDesktop()
        if (fingerprintOf(leaf) != fingerprint) throw NotTheDesktop()
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        throw CertificateException("this is not a server")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/**
 * A client that speaks TLS 1.3 to the gateway with that fingerprint and to
 * nothing else, proving who it is with [identity].
 */
fun pinnedClient(fingerprint: String, identity: X509KeyManager): OkHttpClient {
    val trust = Pin(fingerprint)
    val tls = SSLContext.getInstance("TLSv1.3")
    tls.init(arrayOf(identity), arrayOf(trust), null)
    return OkHttpClient.Builder()
        .sslSocketFactory(tls.socketFactory, trust)
        // the certificate names no address: the pin is the whole check
        .hostnameVerifier { _, session ->
            val leaf = session.peerCertificates.firstOrNull() as? X509Certificate
            leaf != null && fingerprintOf(leaf) == fingerprint
        }
        .connectionSpecs(
            listOf(
                ConnectionSpec.Builder(ConnectionSpec.RESTRICTED_TLS)
                    .tlsVersions(TlsVersion.TLS_1_3)
                    .build(),
            ),
        )
        // plain HTTP/1.1, as the gateway's own tests speak it: one request to a
        // connection, and giving up on a reply closes it
        .protocols(listOf(Protocol.HTTP_1_1))
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
}
