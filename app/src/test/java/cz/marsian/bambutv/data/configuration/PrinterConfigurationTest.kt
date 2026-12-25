package cz.marsian.bambutv.data.configuration

import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

class PrinterConfigurationTest {
    private val config = PrinterConfiguration("192.0.2.10", "TVTEST123", "synthetic-code")

    @Test
    fun validationNormalizesIdentityAndRejectsMalformedInputs() {
        assertEquals(config, config.copy(host = " 192.0.2.10 ", serial = " TVTEST123 ").validated())
        assertEquals("2001:db8::1", config.copy(host = "2001:db8::1").validated().host)
        for (invalid in listOf(
            config.copy(host = "http://192.0.2.10"),
            config.copy(host = "192.0.2.10:8883"),
            config.copy(host = "bad..host"),
            config.copy(host = "192.0.2.999"),
            config.copy(host = "::::"),
            config.copy(serial = "TV/TEST"),
            config.copy(accessCode = " "),
            config.copy(accessCode = "code\n"),
        )) {
            assertThrows(IllegalArgumentException::class.java) { invalid.validated() }
        }
        assertFalse(config.toString().contains(config.accessCode))
    }

    @Test
    fun ciphertextUsesFreshIvAndAuthenticatesPrinterIdentity() {
        val key = KeyGenerator.getInstance("AES").generateKey()
        val cipher = CredentialCipher({ key })
        val first = cipher.encrypt(config)
        val second = cipher.encrypt(config)
        val packed = Base64.getDecoder().decode(first)
        assertFalse(packed.copyOf(12).contentEquals(Base64.getDecoder().decode(second).copyOf(12)))
        assertFalse(String(packed, StandardCharsets.ISO_8859_1).contains(config.accessCode))
        assertEquals(config.accessCode, cipher.decrypt(config.host, config.serial, first))
        assertThrows(AEADBadTagException::class.java) {
            cipher.decrypt("192.0.2.11", config.serial, first)
        }
        packed[packed.lastIndex] = (packed.last().toInt() xor 1).toByte()
        assertThrows(AEADBadTagException::class.java) {
            cipher.decrypt(config.host, config.serial, Base64.getEncoder().encodeToString(packed))
        }
    }

    @Test
    fun decryptionDoesNotCreateAMissingKey() {
        val cipher = CredentialCipher({ encrypting ->
            assertFalse(encrypting)
            throw CredentialUnavailable()
        })
        val encrypted = Base64.getEncoder().encodeToString(ByteArray(32))
        assertThrows(CredentialUnavailable::class.java) {
            cipher.decrypt(config.host, config.serial, encrypted)
        }
    }
}
