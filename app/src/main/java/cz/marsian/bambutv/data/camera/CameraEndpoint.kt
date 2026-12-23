package cz.marsian.bambutv.data.camera

import java.nio.charset.StandardCharsets

/** Values are entered for one in-memory playback session and are never persisted. */
internal class CameraEndpoint private constructor(
    val destinationHost: String,
    val deviceIdentity: String,
    private val accessCode: String,
) {
    /** Starts directly at the RTSPS endpoint so the printer cannot redirect to a different path. */
    fun mediaUri(): String =
        "rtsps://bblp:${encodeUserInfoComponent(accessCode)}@${uriHost(destinationHost)}:322/streaming/live/1"

    override fun toString(): String =
        "CameraEndpoint(destinationHost=$destinationHost, deviceIdentity=$deviceIdentity, accessCode=<redacted>)"

    companion object {
        fun create(host: String, serial: String, accessCode: String): CameraEndpoint {
            val normalizedHost = host.trim()
            val normalizedSerial = serial.trim()

            require(isValidHost(normalizedHost)) {
                "Enter a printer IP address or hostname without a port or URL scheme."
            }
            require(normalizedSerial.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,62}"))) {
                "Enter the printer serial used as its TLS certificate name."
            }
            require(accessCode.isNotEmpty() && accessCode.none { it.code < 0x20 || it.code == 0x7f }) {
                "Enter a LAN access code without control characters."
            }

            return CameraEndpoint(normalizedHost, normalizedSerial, accessCode)
        }

        private fun isValidHost(host: String): Boolean {
            if (host.isEmpty() || host.length > 253) return false
            return if (host.contains(':')) {
                host.matches(Regex("[0-9A-Fa-f:]+"))
            } else {
                host.matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9.-]{0,251}[A-Za-z0-9])?"))
            }
        }

        private fun encodeUserInfoComponent(value: String): String {
            val hex = "0123456789ABCDEF"
            return buildString {
                for (byte in value.toByteArray(StandardCharsets.UTF_8)) {
                    val unsigned = byte.toInt() and 0xff
                    val character = unsigned.toChar()
                    if (character.isLetterOrDigit() && unsigned < 128 || character in "-._~") {
                        append(character)
                    } else {
                        append('%')
                        append(hex[unsigned ushr 4])
                        append(hex[unsigned and 0x0f])
                    }
                }
            }
        }

        private fun uriHost(host: String): String =
            if (host.contains(':')) "[$host]" else host
    }
}

internal fun sanitizeCameraError(message: String?, secrets: Collection<String>): String {
    var sanitized = message.orEmpty()
        .replace(Regex("(?i)rtsps?://[^\\s\\\"']+"), "RTSP endpoint [redacted]")
    for (secret in secrets.filter(String::isNotEmpty).sortedByDescending(String::length)) {
        sanitized = sanitized.replace(secret, "[redacted]", ignoreCase = false)
    }
    return sanitized.trim().take(280)
}
