package dev.yusufaf.wren.mailkit

private val WHITESPACE_OR_CONTROL = Regex("""[\s\p{Cntrl}]+""")

/** Collapses whitespace, line breaks and control characters to single spaces; null if nothing is left. */
fun cleanSearchQuery(raw: String): String? =
    raw.replace(WHITESPACE_OR_CONTROL, " ").trim().ifEmpty { null }
