package com.uberanalyzer.update

import org.json.JSONArray
import org.json.JSONObject

/** Display-only records; the installed build is always represented and the
 * future offer never enters its history. All notes remain bound to a build. */
internal object VersionHistory {
    const val MAX_ENTRIES = 10
    const val MAX_DOCUMENT_CHARS = 100_000
    data class Entry(val code: Long, val notes: String?)
    fun assetPath(code: Long) = "update-notes/$code.history.json"

    private fun validCode(code: Long) = code in 1..2100000000L
    private fun validNotes(code: Long, raw: String?) = InstalledReleaseNotes.fromCache(code, raw)?.text

    /** Sources are ordered by trust/freshness; a known valid note takes precedence
     * over unavailable text, but never over a note of another version. */
    fun select(installedCode: Long, vararg sources: List<Entry>): List<Entry> {
        if (!validCode(installedCode)) return emptyList()
        val entries = linkedMapOf<Long, Entry>()
        sources.forEach { source -> source.forEach { entry ->
            if (validCode(entry.code) && entry.code <= installedCode) {
                val safe = Entry(entry.code, validNotes(entry.code, entry.notes))
                if (entries[entry.code]?.notes == null) entries[entry.code] = safe
            }
        } }
        if (installedCode !in entries) entries[installedCode] = Entry(installedCode, null)
        return entries.values.sortedByDescending { it.code }.take(MAX_ENTRIES)
    }

    fun visibleRows(history: List<Entry>, installedCode: Long, installedCardVisible: Boolean): List<Entry> =
        history.filter { it.code <= installedCode && (!installedCardVisible || it.code != installedCode) }
            .distinctBy { it.code }.sortedByDescending { it.code }
            .take(if (installedCardVisible) MAX_ENTRIES - 1 else MAX_ENTRIES)

    fun encode(installedCode: Long, entries: List<Entry>): String =
        JSONObject().put("installedCode", installedCode).put("releases", JSONArray().apply {
            select(installedCode, entries).forEach { entry ->
                put(JSONObject().put("code", entry.code).put("notes", entry.notes ?: JSONObject.NULL))
            }
        }).toString()

    /** Either cache (already curated text) or the signed APK asset (exact release
     * body). The envelope must match this APK's actual version. */
    fun decode(installedCode: Long, json: String?): List<Entry> {
        if (json == null || json.length > MAX_DOCUMENT_CHARS) return emptyList()
        return runCatching {
            val root = JSONObject(json)
            if (root.optLong("installedCode", -1L) != installedCode) return emptyList()
            val array = root.getJSONArray("releases")
            val records = (0 until minOf(array.length(), 100)).mapNotNull { index ->
                val row = array.optJSONObject(index) ?: return@mapNotNull null
                val code = row.optLong("code", -1L)
                if (!validCode(code) || code > installedCode) return@mapNotNull null
                val note = validNotes(code, row.opt("notes") as? String)
                    ?: InstalledReleaseNotes.fromBundle(code, row.opt("body") as? String)?.text
                Entry(code, note)
            }
            select(installedCode, records)
        }.getOrDefault(emptyList())
    }

    /** A manually audited legacy note may fill a missing note only for an actual
     * version in the selected history. Origins are versioned alongside the notes. */
    fun applyBackfill(entries: List<Entry>, json: String?): List<Entry> {
        if (json == null || json.length > MAX_DOCUMENT_CHARS) return entries
        val backfill = runCatching {
            val array=JSONArray(json)
            (0 until minOf(array.length(), 100)).mapNotNull { index ->
                val row=array.optJSONObject(index) ?: return@mapNotNull null
                val code=row.optLong("code",-1L)
                val commit=row.optString("commitSha")
                if (!validCode(code) || !commit.matches(Regex("[a-fA-F0-9]{40}"))) return@mapNotNull null
                val pr=row.optInt("pr",-1)
                if (pr<=0 || row.optString("source")!="https://github.com/${ReleasePolicy.REPOSITORY}/pull/$pr") return@mapNotNull null
                val lines=row.optJSONArray("notes") ?: return@mapNotNull null
                if (lines.length() !in 1..20 || (0 until lines.length()).any { lines.opt(it) !is String }) return@mapNotNull null
                val note=(0 until lines.length()).map { lines.getString(it) }.joinToString("\n") { "• $it" }
                validNotes(code,note)?.let { Entry(code,it) }
            }.groupBy { it.code }.mapValues { (_,values)->values.singleOrNull()?.notes }
        }.getOrDefault(emptyMap())
        return entries.map { entry -> if (entry.notes==null) entry.copy(notes=backfill[entry.code]) else entry }
    }

    /** Stable official release list, used solely for presentation. It cannot
     * create a candidate or authorize a download. Only curated notes from the
     * same release object are considered. */
    fun fromReleasePage(installedCode: Long, array: JSONArray): List<Entry> =
        (0 until array.length()).mapNotNull { index ->
            val release=array.optJSONObject(index) ?: return@mapNotNull null
            if (release.opt("draft") != false || release.opt("prerelease") != false ||
                (release.opt("published_at") as? String).isNullOrBlank()) return@mapNotNull null
            val code=ReleasePolicy.versionCode(release.optString("tag_name")) ?: return@mapNotNull null
            if (code>installedCode) return@mapNotNull null
            Entry(code,InstalledReleaseNotes.fromBundle(code,release.opt("body") as? String)?.text)
        }
}
