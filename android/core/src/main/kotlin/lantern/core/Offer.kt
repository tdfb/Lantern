package lantern.core

import org.json.JSONException
import org.json.JSONObject

/** What the QR code says. */
data class Offer(
    val hosts: List<String>,
    val port: Int,
    val fingerprint: String,
    val token: String,
)

private val hex64 = Regex("[0-9a-f]{64}")

/**
 * Reads the text of a pairing QR code, or returns null if it isn't one. Only
 * addresses of a private network are accepted, so that no code can point the
 * app at a server out on the internet.
 */
fun parseOffer(text: String): Offer? = try {
    val json = JSONObject(text)
    val listed = json.getJSONArray("hosts")
    val offer = Offer(
        hosts = (0 until listed.length()).map { listed.getString(it) },
        port = json.getInt("port"),
        fingerprint = json.getString("fingerprint"),
        token = json.getString("token"),
    )
    offer.takeIf {
        json.getInt("v") == 1 &&
            it.hosts.isNotEmpty() && it.hosts.all(::isPrivateAddress) &&
            it.port in 1..65535 &&
            hex64.matches(it.fingerprint) &&
            it.token.isNotEmpty()
    }
} catch (_: JSONException) {
    null
}

/** A numeric IPv4 address that never leaves a private network. No names. */
fun isPrivateAddress(host: String): Boolean {
    val parts = host.split('.')
    if (parts.size != 4) return false
    val n = parts.map { part ->
        if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return false
        if (part.length > 1 && part[0] == '0') return false
        part.toInt().also { if (it > 255) return false }
    }
    return n[0] == 10 ||
        n[0] == 127 ||
        (n[0] == 172 && n[1] in 16..31) ||
        (n[0] == 192 && n[1] == 168) ||
        (n[0] == 100 && n[1] in 64..127) // VPNs such as Tailscale
}
