package lantern.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfferTest {
    private val print = "ab".repeat(32)

    private fun text(host: String = "192.168.18.16", v: Int = 1, fingerprint: String = print) =
        """{"v":$v,"hosts":["$host"],"port":8443,"fingerprint":"$fingerprint","token":"t"}"""

    @Test
    fun readsTheGatewaysCode() {
        assertEquals(Offer(listOf("192.168.18.16"), 8443, print, "t"), parseOffer(text()))
    }

    @Test
    fun refusesWhatIsNotOne() {
        assertNull(parseOffer("https://example.com"))
        assertNull(parseOffer("{}"))
        assertNull(parseOffer(text(v = 2)))
        assertNull(parseOffer(text(fingerprint = "ab")))
    }

    @Test
    fun refusesAnAddressOutsideYourNetwork() {
        assertNull(parseOffer(text(host = "8.8.8.8")))
        assertNull(parseOffer(text(host = "desktop.example.com")))
    }

    @Test
    fun knowsPrivateAddresses() {
        listOf("10.0.0.1", "172.16.0.1", "172.31.255.1", "192.168.18.16", "100.64.0.1", "127.0.0.1")
            .forEach { assertTrue(it, isPrivateAddress(it)) }
        listOf("172.32.0.1", "192.169.0.1", "100.128.0.1", "1.1.1.1", "10.0.0", "10.0.0.256", "010.0.0.1", "10.0.0.1.example.com", "::1")
            .forEach { assertFalse(it, isPrivateAddress(it)) }
    }

    @Test
    fun codeMatchesTheDesktops() {
        assertEquals("ABAB-ABAB-ABAB", shortCode(print))
    }
}
