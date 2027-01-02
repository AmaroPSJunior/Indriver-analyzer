package com.uberanalyzer.update

import org.junit.Assert.*
import org.junit.Test

class InstalledReleaseNotesTest {
    private val digest = "sha256:" + "a".repeat(64)
    private fun release(code: Long, notes: String? = "• Nota da versão $code") =
        AppRelease("v1.0.$code", "https://github.com/AmaroPSJunior/Indriver-analyzer/releases/download/v1.0.$code/app-v1.0.$code.apk", 1000L, digest, notes)

    @Test fun currentReleaseNotesAreBoundToInstalledCode() {
        val current = InstalledReleaseNotes.fromRelease(release(17501))!!
        assertEquals("• Nota da versão 17501", InstalledReleaseNotes.select(17501, current, null))
        assertEquals(ReleaseNotes.UNAVAILABLE, InstalledReleaseNotes.select(17401, current, null))
    }

    @Test fun cachedNotesWinAndOfflineBundleFallbackMatchesOnlyInstalledCode() {
        val cached = InstalledReleaseNotes.Record(17501, "• Nota em cache")
        val bundle = InstalledReleaseNotes.fromBundle(17501, "<!-- analyzer-release-notes:start -->\n- Nota do APK\n<!-- analyzer-release-notes:end -->")!!
        assertEquals("• Nota em cache", InstalledReleaseNotes.select(17501, cached, bundle))
        assertEquals("• Nota do APK", InstalledReleaseNotes.select(17501, null, bundle))
        assertEquals(ReleaseNotes.UNAVAILABLE, InstalledReleaseNotes.select(17601, cached, bundle))
    }

    @Test fun newerOlderInvalidAndMissingNotesNeverPretendToDescribeInstalledVersion() {
        val future = InstalledReleaseNotes.fromRelease(release(17601))!!
        val older = InstalledReleaseNotes.fromRelease(release(17401))!!
        assertEquals(ReleaseNotes.UNAVAILABLE, InstalledReleaseNotes.select(17501, future, older))
        assertNull(InstalledReleaseNotes.fromRelease(release(17501, null)))
        assertNull(InstalledReleaseNotes.fromRelease(release(17501).copy(digest = "")))
        assertNull(InstalledReleaseNotes.fromRelease(release(17501).copy(url = "https://other.example/app.apk")))
        assertNull(InstalledReleaseNotes.fromBundle(17501, "not curated"))
        assertNull(InstalledReleaseNotes.fromRelease(release(17501, "• <b>HTML</b>")))
        assertNull(InstalledReleaseNotes.fromRelease(release(17501, "• https://invalid.example")))
        assertNull(InstalledReleaseNotes.fromBundle(17501, "<!-- analyzer-release-notes:start -->\n- <b>HTML</b>\n<!-- analyzer-release-notes:end -->"))
        assertEquals("update-notes/17501.md",InstalledReleaseNotes.assetPath(17501))
    }

    @Test fun equalInstalledIsNeverDownloadOfferAndLaterVersionKeepsItsOwnPreview() {
        val current=release(17501)
        val candidate=release(17601)
        assertFalse(ReleasePolicy.validForegroundOffer(current.tag,current.url,current.size,current.digest,17501))
        assertTrue(ReleasePolicy.validForegroundOffer(candidate.tag,candidate.url,candidate.size,candidate.digest,17501))
        val installed=InstalledReleaseNotes.fromRelease(current)
        val future=InstalledReleaseNotes.fromRelease(candidate)
        assertEquals(current.notes,InstalledReleaseNotes.select(17501,installed,future))
        assertEquals(candidate.notes,InstalledReleaseNotes.select(17601,future,installed))
    }

    @Test fun malformedCacheFallsBackToExactBundledNotes() {
        val invalid=InstalledReleaseNotes.fromCache(17501,"• <b>malformed</b>")
        val bundle=InstalledReleaseNotes.fromBundle(17501,"<!-- analyzer-release-notes:start -->\n- Nota válida\n<!-- analyzer-release-notes:end -->")
        assertNull(invalid)
        assertEquals("• Nota válida",InstalledReleaseNotes.select(17501,invalid,bundle))
        assertEquals(ReleaseNotes.UNAVAILABLE,InstalledReleaseNotes.select(17401,invalid,bundle))
    }
}
