package xin.origo.money

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerPolicyTest {
    @Test fun serverAndModelPathsDiffer() {
        assertEquals("https://example.org:9443", serverRoot("https://example.org:9443/"))
        assertEquals("https://example.org/v1", serverRoot("https://example.org/v1/", true))
        listOf("http://example.org", "https://example.org/api", "https://a@b.com",
            "https://example.org?key=bad", "https://example.org/#data").forEach {
            assertThrows(IllegalArgumentException::class.java) { serverRoot(it) }
        }
    }

    @Test fun oldStandaloneConnectionCannotReviveOnPrivateServer() {
        val old = ChatConfig(false, "https://example.org/v1", "demo", "test-key", true)
        assertFalse(old.forAccount(false).yuan)
        assertTrue(old.forAccount(true).yuan)
        val custom = old.copy(custom = true)
        assertEquals(custom.copy(yuan = false), custom.forAccount(false))
        assertFalse(custom.forAccount(true).yuan)
    }
}
