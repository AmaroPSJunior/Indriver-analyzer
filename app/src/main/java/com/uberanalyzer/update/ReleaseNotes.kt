package com.uberanalyzer.update

/** Only the explicitly curated, user-facing section is displayed; it is never HTML. */
internal object ReleaseNotes {
    const val MAX_DISPLAY_CHARS = 2400
    const val UNAVAILABLE = "As notas desta versão ainda não foram disponibilizadas."
    private const val START = "<!-- analyzer-release-notes:start -->"
    private const val END = "<!-- analyzer-release-notes:end -->"

    fun fromBody(body: String?): String? {
        if (body == null) return null
        val start = body.indexOf(START)
        if (start < 0) return null
        val contentStart = start + START.length
        val end = body.indexOf(END, contentStart)
        if (end < 0) return null
        val content = body.substring(contentStart, minOf(end, contentStart + MAX_DISPLAY_CHARS * 2))
            .replace("\r\n", "\n").replace('\r', '\n').replace('\t', ' ')
            .filter { it == '\n' || (!it.isISOControl() && Character.getType(it) != Character.FORMAT.toInt()) }
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .map { if (it.startsWith("- ")) "• " + it.drop(2) else it }
            .joinToString("\n")
        if (content.isBlank()) return null
        return if (content.length > MAX_DISPLAY_CHARS || end - contentStart > MAX_DISPLAY_CHARS * 2)
            content.take(MAX_DISPLAY_CHARS - 1).dropLastWhile { it.isHighSurrogate() }.trimEnd() + "…"
        else content
    }
}
