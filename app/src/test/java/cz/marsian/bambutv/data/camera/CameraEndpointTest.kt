package cz.marsian.bambutv.data.camera

import androidx.media3.exoplayer.rtsp.RtspMediaSource.RtspPlaybackException
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraEndpointTest {
    @Test
    fun usesDirectRtspsAddressAndKeepsSerialAsTlsIdentity() {
        val endpoint = CameraEndpoint.create(" 192.0.2.10 ", "TVTEST123", "synthetic-code")
        val uri = URI(endpoint.mediaUri())

        assertEquals("192.0.2.10", endpoint.destinationHost)
        assertEquals("TVTEST123", endpoint.deviceIdentity)
        assertEquals("rtsps", uri.scheme)
        assertEquals("192.0.2.10", uri.host)
        assertEquals(322, uri.port)
        assertEquals("/streaming/live/1", uri.path)
    }

    @Test
    fun bracketsIpv6AddressInRtspsUri() {
        val endpoint = CameraEndpoint.create("2001:db8::10", "TVTEST123", "synthetic-code")

        assertTrue(endpoint.mediaUri().contains("@[2001:db8::10]:322/streaming/live/1"))
    }

    @Test
    fun encodesReservedAccessCodeCharactersInMemoryUri() {
        val endpoint = CameraEndpoint.create("printer.local", "TVTEST123", "test@code: 7%")
        val uri = URI(endpoint.mediaUri())

        assertEquals("bblp:test@code: 7%", uri.userInfo)
        assertTrue(uri.rawUserInfo.contains("%40"))
        assertTrue(uri.rawUserInfo.contains("%3A"))
        assertTrue(uri.rawUserInfo.contains("%20"))
        assertTrue(uri.rawUserInfo.contains("%25"))
    }

    @Test
    fun rejectsUrlOrPortInDestinationField() {
        val error = runCatching {
            CameraEndpoint.create("rtsp://printer.local", "TVTEST123", "synthetic-code")
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun doesNotRevealAccessCodeInToStringOrPlaybackDiagnostic() {
        val endpoint = CameraEndpoint.create("printer.local", "TVTEST123", "synthetic-code")
        val diagnostic = CameraFailureClassifier.classify(RtspPlaybackException(endpoint.mediaUri())).diagnostic

        assertFalse(endpoint.toString().contains("synthetic-code"))
        assertFalse(diagnostic.contains("synthetic-code"))
        assertFalse(diagnostic.contains("rtsps://"))
    }
}
