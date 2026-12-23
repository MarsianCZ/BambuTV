package cz.marsian.bambutv.data.security

import javax.security.auth.x500.X500Principal
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceCertificateIdentityTest {
    @Test
    fun acceptsSerialCommonNameWhenCertificateHasNoSubjectAltName() {
        val matches = DeviceCertificateIdentity.matchesIdentity(
            subject = X500Principal("CN=TVTEST123,O=Example Printer CA,C=CN"),
            subjectAlternativeNames = null,
            expectedIdentity = "tvtest123",
        )

        assertTrue(matches)
    }

    @Test
    fun rejectsDifferentCommonName() {
        val matches = DeviceCertificateIdentity.matchesIdentity(
            subject = X500Principal("CN=OTHER123,O=Example Printer CA,C=CN"),
            subjectAlternativeNames = null,
            expectedIdentity = "TVTEST123",
        )

        assertFalse(matches)
    }

    @Test
    fun usesDnsSubjectAltNameWhenPresent() {
        val matches = DeviceCertificateIdentity.matchesIdentity(
            subject = X500Principal("CN=OTHER123,O=Example Printer CA,C=CN"),
            subjectAlternativeNames = listOf(listOf(2, "TVTEST123")),
            expectedIdentity = "tvtest123",
        )

        assertTrue(matches)
    }

    @Test
    fun doesNotFallBackToCommonNameWhenSubjectAltNameDoesNotMatch() {
        val matches = DeviceCertificateIdentity.matchesIdentity(
            subject = X500Principal("CN=TVTEST123,O=Example Printer CA,C=CN"),
            subjectAlternativeNames = listOf(listOf(2, "OTHER123")),
            expectedIdentity = "TVTEST123",
        )

        assertFalse(matches)
    }

    @Test
    fun acceptsCommonNameWhenParsedSubjectAltNameListIsEmpty() {
        val matches = DeviceCertificateIdentity.matchesIdentity(
            subject = X500Principal("CN=TVTEST123,O=Example Printer CA,C=CN"),
            subjectAlternativeNames = emptyList(),
            expectedIdentity = "TVTEST123",
        )

        assertTrue(matches)
    }

    @Test
    fun findsCommonNameWhenOtherRdnContainsEscapedComma() {
        val matches = DeviceCertificateIdentity.matchesIdentity(
            subject = X500Principal("O=Example\\, Printer CA,CN=TVTEST123,C=CN"),
            subjectAlternativeNames = null,
            expectedIdentity = "TVTEST123",
        )

        assertTrue(matches)
    }
}
