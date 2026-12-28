package app.tiviate.ivue

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class IvueProtocolTest {
    @Test fun sixDigitCodesOnly() {
        assertTrue(IvueProtocol.validCode("012345"))
        listOf("12345", "1234567", "AB1234", "１２３４５６", " 123456").forEach { assertFalse(IvueProtocol.validCode(it)) }
    }
    @Test fun readsExistingWorkerContract() {
        val result = IvueProtocol.playlist(JSONObject("""{"configuration":{"playlist":{"name":"Preview","server":"https://example.org","user":"u","pass":"p","ua":"AGE/v2.0","revision":"r"}}}"""))!!
        assertEquals("Preview", result.name)
        assertEquals("https://example.org", result.server)
        assertEquals("u", result.user)
        assertEquals("p", result.pass)
        assertEquals("r", result.revision)
        assertFalse(result.toString().contains("example.org"))
    }
    @Test fun nullPlaylistMeansWaiting() {
        assertNull(IvueProtocol.playlist(JSONObject("""{"configuration":{"playlist":null}}""")))
    }
    @Test fun missingOrUnavailableIsNotRevocation() {
        listOf("""{"configuration":{}}""", """{"configuration":{"playlist":null,"playlist_unavailable":true}}""").forEach {
            assertTrue(runCatching { IvueProtocol.playlist(JSONObject(it)) }.isFailure)
        }
    }
}
