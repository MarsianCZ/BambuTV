package cz.marsian.bambutv.data.camera

import cz.marsian.bambutv.data.configuration.PrinterConfiguration
import java.nio.charset.StandardCharsets

/** In-memory connection parameters for playback. */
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
            val config = PrinterConfiguration(host, serial, accessCode).validated()
            return CameraEndpoint(config.host, config.serial, config.accessCode)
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
