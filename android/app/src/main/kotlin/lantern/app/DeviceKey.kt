package lantern.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.X509KeyManager
import javax.security.auth.x500.X500Principal

/**
 * The phone's key. It is made inside the Android Keystore and can't be read out
 * of it, not even by this app.
 */
object DeviceKey : X509KeyManager {
    private const val ALIAS = "lantern-device"
    private const val PROVIDER = "AndroidKeyStore"

    private fun store() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    /** A fresh key for a new pairing, replacing any old one. */
    fun create() {
        delete()
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            // TLS hashes for itself and asks only for the signature
            .setDigests(
                KeyProperties.DIGEST_NONE,
                KeyProperties.DIGEST_SHA256,
                KeyProperties.DIGEST_SHA384,
                KeyProperties.DIGEST_SHA512,
            )
            .setCertificateSubject(X500Principal("CN=Lantern phone"))
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PROVIDER)
            .apply { initialize(spec) }
            .generateKeyPair()
    }

    fun exists(): Boolean = store().containsAlias(ALIAS)

    fun delete() = store().run { if (containsAlias(ALIAS)) deleteEntry(ALIAS) }

    fun certificate(): X509Certificate = store().getCertificate(ALIAS) as X509Certificate

    // what TLS asks of us

    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) =
        arrayOf(ALIAS)

    override fun chooseClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        socket: Socket?,
    ) = ALIAS

    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = null

    override fun chooseServerAlias(
        keyType: String?,
        issuers: Array<out Principal>?,
        socket: Socket?,
    ) = null

    override fun getCertificateChain(alias: String?) = arrayOf(certificate())

    override fun getPrivateKey(alias: String?) = store().getKey(ALIAS, null) as PrivateKey
}
