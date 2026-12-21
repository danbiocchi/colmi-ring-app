package dev.ringlab.app.ble

/**
 * Text of a Device Information characteristic (hardware revision 2A27,
 * firmware revision 2A26). No Android classes: unit-tested on the JVM.
 *
 * The same result as the Python tool's _text() for every value seen so far
 * (UTF-8, NULs / spaces / line ends stripped from both ends). In addition,
 * control characters INSIDE the value are dropped instead of kept: a ring that
 * pads a field with NULs in the middle must not end up with a string that a
 * text view or a C API cuts off at the first NUL.
 */
object DeviceInfoText {
    fun decode(raw: ByteArray?): String? {
        if (raw == null || raw.isEmpty()) return null
        val text = raw.toString(Charsets.UTF_8).filter { it.code >= 0x20 && it.code != 0x7F }.trim()
        return text.ifEmpty { null }
    }
}
