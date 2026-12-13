package app.skyplan.wpml

import java.util.Locale

internal class XmlWriter {
    private val sb = StringBuilder()
    private var depth = 0

    private fun indent() { repeat(depth) { sb.append("  ") } }

    fun header() { sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n") }
    fun rawLine(s: String) { indent(); sb.append(s).append('\n') }
    fun open(tag: String) { indent(); sb.append('<').append(tag).append(">\n"); depth++ }
    fun close(tag: String) { depth--; indent(); sb.append("</").append(tag).append(">\n") }
    fun leaf(tag: String, value: Any) {
        indent(); sb.append('<').append(tag).append('>').append(esc(value.toString())).append("</").append(tag).append(">\n")
    }
    inline fun block(tag: String, body: () -> Unit) { open(tag); body(); close(tag) }

    override fun toString() = sb.toString()

    companion object {
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&apos;")
        /** Siempre con punto decimal, sin depender del locale del dispositivo. */
        fun f(v: Double, decimals: Int = 3): String = String.format(Locale.ROOT, "%.${decimals}f", v)
    }
}
