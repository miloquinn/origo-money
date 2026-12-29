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
        listOf(
            "http://example.org", "https://example.org/api", "https://a@b.com",
            "https://example.org?key=bad", "https://example.org/#data"
        ).forEach {
            assertThrows(IllegalArgumentException::class.java) { serverRoot(it) }
        }
    }

    @Test fun origoProviderStrippedOnPrivateServer() {
        val legacyJson = """{"custom":false,"base":"https://example.org/v1","model":"demo","key":"test-key","yuan":true}"""
        val onPrivate = AIModelSettings.fromJson(legacyJson, origoUser = false)
        assertTrue(onPrivate.providers.none { it.isOrigo })
        assertEquals(listOf("legacy-custom"), onPrivate.runnableProviders(AISlot.VISION, origoUser = false).map { it.id })

        val onOfficial = AIModelSettings.fromJson(legacyJson, origoUser = true)
        assertTrue(onOfficial.providers.any { it.isOrigo && it.enabled })
        assertEquals(AIProvider.ORIGO_ID, onOfficial.runnableProviders(AISlot.VISION, origoUser = true).first().id)

        val v2WithOrigo = AIModelSettings.initial(origoUser = true)
        val normalizedPrivate = v2WithOrigo.normalized(origoUser = false)
        assertTrue(normalizedPrivate.providers.none { it.isOrigo })
        assertFalse(normalizedPrivate.isEnabled(AIProvider.ORIGO_ID, AISlot.VISION, origoUser = false))
    }
}
