package cn.roadmeter

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class QWeatherClientTest {
    @Test fun acceptsConsoleHostsWithOrWithoutHttps() {
        val host = "example.ab.qweatherapi.com"
        assertEquals(host, normalizeQWeatherHost(host))
        assertEquals(host, normalizeQWeatherHost("  HTTPS://EXAMPLE.ab.qweatherapi.com/  "))
    }

    @Test fun rejectsAddressesThatCouldSendTheKeyOutsideTheProjectHost() {
        for (input in listOf(
            "", "http://example.qweatherapi.com", "qweatherapi.com", "evilqweatherapi.com",
            "example.qweatherapi.com.example.org", "https://example.qweatherapi.com@other.org",
            "https://user@example.qweatherapi.com", "example.qweatherapi.com:443", "127.0.0.1",
            "example.qweatherapi.com/path", "example.qweatherapi.com?x=1", "example.qweatherapi.com#x",
            "bad..qweatherapi.com", "https://example.qweatherapi.com%2F@other.org"
        )) assertNull(input, normalizeQWeatherHost(input))
    }

    @Test fun decodesIdentityAndGzipAsUtf8() {
        val expected = """{"condition":{"text":"少云"}}"""
        val source = expected.toByteArray(Charsets.UTF_8)
        assertEquals(expected, readQWeatherResponse(source.inputStream(), null))
        assertEquals(expected, readQWeatherResponse(source.inputStream(), "identity"))
        assertEquals(expected, readQWeatherResponse(gzip(source).inputStream(), "GZip"))
    }

    @Test fun capsDecodedPayloadAndRejectsUnrecognisedEncodings() {
        val large = ByteArray(512 * 1024 + 1)
        assertFailure("response_size") { readQWeatherResponse(gzip(large).inputStream(), "gzip") }
        assertFailure("unsupported_encoding") { readQWeatherResponse(large.inputStream(), "br") }
    }

    @Test fun providerConditionsFeedLegacyChartsWithoutInventingAnEquivalent() {
        assertEquals(1, qWeatherToWmo(102))
        assertEquals(65, qWeatherToWmo(310))
        assertEquals(45, qWeatherToWmo(509))
        assertNull(qWeatherToWmo(404)) // Sleet has no matching WMO code in the app.
        assertNull(qWeatherToWmo(503)) // Blowing sand.
        assertNull(qWeatherToWmo(null))
    }

    private fun gzip(bytes: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        GZIPOutputStream(output).use { it.write(bytes) }
        return output.toByteArray()
    }

    private fun assertFailure(reason: String, action: () -> Unit) {
        try {
            action()
            fail("Expected QWeatherException")
        } catch (error: QWeatherException) {
            assertEquals(reason, error.reason)
        }
    }
}
