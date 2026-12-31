package lantern.app

import android.content.Context
import androidx.core.content.edit
import lantern.core.Gateway
import lantern.core.pinnedClient

/** The computer this phone is paired with. Nothing here is secret. */
data class Desktop(val fingerprint: String, val hosts: List<String>, val port: Int) {
    fun gateway() = Gateway(pinnedClient(fingerprint, DeviceKey), hosts, port)
}

class DesktopStore(context: Context) {
    private val prefs = context.getSharedPreferences("desktop", Context.MODE_PRIVATE)

    fun load(): Desktop? {
        val fingerprint = prefs.getString("fingerprint", null) ?: return null
        val hosts = prefs.getString("hosts", null)?.split(',') ?: return null
        return Desktop(fingerprint, hosts, prefs.getInt("port", 8443))
    }

    fun save(desktop: Desktop) = prefs.edit {
        putString("fingerprint", desktop.fingerprint)
        putString("hosts", desktop.hosts.joinToString(","))
        putInt("port", desktop.port)
    }

    fun clear() = prefs.edit { clear() }
}
