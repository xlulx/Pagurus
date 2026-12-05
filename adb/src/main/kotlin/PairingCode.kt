package io.github.xlulx.pagurus.adb

/** The six digits Wireless debugging shows under "Pair device with pairing code". */
object PairingCode {
    const val LENGTH = 6

    /** null unless [text] is six digits, spaces and dashes aside. */
    fun parse(text: CharSequence?): String? {
        val digits = text?.filterNot { it.isWhitespace() || it == '-' }?.toString() ?: return null
        return digits.takeIf { it.length == LENGTH && it.all(Char::isDigit) }
    }
}
