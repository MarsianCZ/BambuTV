package cz.marsian.bambutv.data.security

import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.security.auth.x500.X500Principal

/** Enforces the printer serial as TLS identity, independently of the TCP destination. */
internal object DeviceCertificateIdentity {
    fun verify(certificate: X509Certificate, expectedIdentity: String) {
        if (!matchesIdentity(
                subject = certificate.subjectX500Principal,
                subjectAlternativeNames = certificate.subjectAlternativeNames,
                expectedIdentity = expectedIdentity,
            )
        ) {
            throw CertificateException("Printer certificate identity does not match the entered serial number.")
        }
    }

    internal fun matchesIdentity(
        subject: X500Principal,
        subjectAlternativeNames: Collection<List<*>>?,
        expectedIdentity: String,
    ): Boolean {
        if (!subjectAlternativeNames.isNullOrEmpty()) {
            return subjectAlternativeNames.any { name ->
                name.size >= 2 && name[0] == 2 &&
                    (name[1] as? String).equals(expectedIdentity, ignoreCase = true)
            }
        }

        return splitRdnAttributes(subject.getName(X500Principal.RFC2253)).any { attribute ->
            val separatorIndex = indexOfUnescapedEquals(attribute)
            if (separatorIndex <= 0) false else {
                val type = attribute.substring(0, separatorIndex).trim()
                val value = attribute.substring(separatorIndex + 1)
                (type.equals("CN", ignoreCase = true) || type == "2.5.4.3") &&
                    value.equals(expectedIdentity, ignoreCase = true)
            }
        }
    }

    private fun splitRdnAttributes(distinguishedName: String): List<String> {
        val attributes = mutableListOf<String>()
        val current = StringBuilder()
        var escaped = false
        for (character in distinguishedName) {
            when {
                escaped -> { current.append(character); escaped = false }
                character == '\\' -> { current.append(character); escaped = true }
                character == ',' || character == '+' -> { attributes += current.toString(); current.clear() }
                else -> current.append(character)
            }
        }
        attributes += current.toString()
        return attributes
    }

    private fun indexOfUnescapedEquals(attribute: String): Int {
        var escaped = false
        for ((index, character) in attribute.withIndex()) {
            when {
                escaped -> escaped = false
                character == '\\' -> escaped = true
                character == '=' -> return index
            }
        }
        return -1
    }
}
