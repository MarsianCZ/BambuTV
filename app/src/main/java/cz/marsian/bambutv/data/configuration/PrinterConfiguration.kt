package cz.marsian.bambutv.data.configuration

import java.net.URI

internal data class PrinterConfiguration(
    val host: String,
    val serial: String,
    val accessCode: String,
) {
    override fun toString(): String = "PrinterConfiguration(<redacted>)"

    fun validated(): PrinterConfiguration {
        val normalized = copy(host = host.trim(), serial = serial.trim())
        require(isValidHost(normalized.host)) {
            "Enter a printer IP address or hostname without a port or URL scheme."
        }
        require(normalized.serial.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,62}"))) {
            "Enter the printer serial used as its TLS certificate name."
        }
        require(accessCode.isNotBlank() && accessCode.none(Char::isISOControl)) {
            "Enter a LAN access code without control characters."
        }
        return normalized
    }

    private fun isValidHost(host: String): Boolean {
        if (host.isEmpty() || host.length > 253) return false
        if (':' in host) {
            return host.matches(Regex("[0-9A-Fa-f:.]+")) &&
                runCatching { URI("https://[$host]").host != null }.getOrDefault(false)
        }
        val labels = host.split('.')
        if (labels.size == 4 && labels.all { it.isNotEmpty() && it.all(Char::isDigit) }) {
            return labels.all { it.length <= 3 && (it.toIntOrNull() ?: -1) in 0..255 }
        }
        return labels.all {
            it.matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?"))
        }
    }
}
