package com.uberanalyzer.update

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

/** Independent read-only lookup; never feeds a release to DownloadManager. */
internal object ReleaseHistoryClient {
    private const val PAGE_SIZE = 100
    private const val MAX_PAGES = 10
    fun recent(installedCode: Long): List<VersionHistory.Entry> {
        val found = mutableListOf<VersionHistory.Entry>()
        for (page in 1..MAX_PAGES) {
            val url = "https://api.github.com/repos/${ReleasePolicy.REPOSITORY}/releases?per_page=$PAGE_SIZE&page=$page"
            val connection = URL(url).openConnection() as HttpURLConnection
            val array = try {
                connection.connectTimeout = 10000
                connection.readTimeout = 10000
                connection.setRequestProperty("Accept", "application/vnd.github+json")
                connection.setRequestProperty("User-Agent", "inDrive-Mapa-Updater")
                check(connection.responseCode == 200) { "Histórico indisponível." }
                JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
            } finally { connection.disconnect() }
            found += VersionHistory.fromReleasePage(installedCode,array)
            if (array.length() < PAGE_SIZE || found.map { it.code }.distinct().size >= VersionHistory.MAX_ENTRIES) break
        }
        return VersionHistory.select(installedCode, found)
    }
}
