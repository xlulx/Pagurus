package io.github.xlulx.pagurus.adb

object PairingCode {
    const val LENGTH = 6

    fun parse(text: CharSequence?): String? {
        val digits = text?.filterNot { it.isWhitespace() || it == '-' }?.toString() ?: return null
        return digits.takeIf { it.length == LENGTH && it.all(Char::isDigit) }
    }
}
