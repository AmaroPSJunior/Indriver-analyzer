package com.uberanalyzer.update

/** Read-only release-note metadata, independent of the install/download state.
 * A note is never attributed to a different installed build. Official APKs
 * carry their own generated notes, so the first offline launch also works. */
internal object InstalledReleaseNotes {
    data class Record(val code: Long, val text: String)
    fun assetPath(code: Long): String = "update-notes/$code.md"

    private fun curated(text: String?): String? {
        if (text == null || text.length > ReleaseNotes.MAX_DISPLAY_CHARS) return null
        val rows = text.lines()
        if (rows.isEmpty() || rows.size > 20 || rows.any { row ->
                !row.startsWith("• ") || row.length !in 3..240 ||
                    row.any { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() } ||
                    unsafeMarkup.containsMatchIn(row)
            }) return null
        return text
    }

    private val unsafeMarkup = Regex("https?://|www\\.|[<>\\[\\]`]", RegexOption.IGNORE_CASE)

    fun fromRelease(release: AppRelease): Record? {
        val code = ReleasePolicy.versionCode(release.tag) ?: return null
        // Same canonical URL, size and digest gate as the updater offer, but
        // independent of whether this exact version is already installed.
        if (!ReleasePolicy.validReleaseMetadata(release.tag, release.url, release.size, release.digest)) return null
        return curated(release.notes)?.let { Record(code, it) }
    }

    fun fromBundle(code: Long, body: String?): Record? =
        curated(ReleaseNotes.fromBody(body))?.let { Record(code, it) }

    fun fromCache(code: Long, text: String?): Record? =
        curated(text)?.let { Record(code, it) }

    fun select(installedCode: Long, cached: Record?, bundled: Record?): String =
        listOfNotNull(cached, bundled).firstNotNullOfOrNull { record ->
            curated(record.text).takeIf { record.code == installedCode }
        } ?: ReleaseNotes.UNAVAILABLE
}
