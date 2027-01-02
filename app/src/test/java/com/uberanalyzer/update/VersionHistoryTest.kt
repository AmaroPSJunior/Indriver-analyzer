package com.uberanalyzer.update

import org.junit.Assert.*
import org.junit.Test

class VersionHistoryTest {
    private fun entry(code: Long, text: String? = "• Alteração $code") = VersionHistory.Entry(code, text)

    @Test fun tenInstalledAndPriorOnlyUniqueDescending() {
        val mixed = (1L..15).map { entry(it) }.reversed() + entry(15, "• Duplicada") + entry(13)
        val selected = VersionHistory.select(13, mixed)
        assertEquals((13L downTo 4).toList(), selected.map { it.code })
        assertEquals(10, selected.size)
        assertEquals(1, selected.count { it.code == 13L })
    }

    @Test fun installedRetainedEvenIfMissingAndPriorNotesAreExact() {
        val selected = VersionHistory.select(5, listOf(entry(8), entry(4), entry(3, null)))
        assertEquals(listOf(5L,4L,3L), selected.map { it.code })
        assertNull(selected[0].notes)
        assertEquals("• Alteração 4",selected[1].notes)
        assertNull(selected[2].notes)
    }

    @Test fun cacheAndBundleAreVersionBoundAndPreferValidSameVersionNotes() {
        val fromCache=VersionHistory.encode(5, listOf(entry(5),entry(4,null)))
        assertTrue(VersionHistory.decode(6, fromCache).isEmpty())
        val cached=VersionHistory.decode(5,fromCache)
        val bundle="""{"installedCode":5,"releases":[{"code":4,"body":"<!-- analyzer-release-notes:start -->\n- Nota do APK\n<!-- analyzer-release-notes:end -->"},{"code":3,"notes":"• <b>falsa</b>"},{"code":6,"notes":"• futura"}]}"""
        val selected=VersionHistory.select(5,cached,VersionHistory.decode(5,bundle))
        assertEquals(listOf(5L,4L,3L),selected.map { it.code })
        assertEquals("• Nota do APK",selected[1].notes)
        assertNull(selected[2].notes)
    }

    @Test fun installedMainCardIsNotDuplicatedButFuturePreviewShowsWholeHistory() {
        val selected=VersionHistory.select(10,(1L..10).map{entry(it)})
        assertEquals((9L downTo 1).toList(),VersionHistory.visibleRows(selected,10,true).map{it.code})
        assertEquals((10L downTo 1).toList(),VersionHistory.visibleRows(selected,10,false).map{it.code})
    }

    @Test fun stableOfficialPageRejectsDraftPrereleaseFutureAndMissingPublication() {
        val page=org.json.JSONArray("""[
            {"tag_name":"v1.0.8","draft":false,"prerelease":false,"published_at":"2027-01-01","body":"<!-- analyzer-release-notes:start -->\n- Oito\n<!-- analyzer-release-notes:end -->"},
            {"tag_name":"v1.0.7","draft":true,"prerelease":false,"published_at":"2027-01-01"},
            {"tag_name":"v1.0.6","draft":false,"prerelease":true,"published_at":"2027-01-01"},
            {"tag_name":"v1.0.9","draft":false,"prerelease":false,"published_at":"2027-01-01"},
            {"tag_name":"v1.0.5","draft":false,"prerelease":false,"published_at":"2027-01-01","body":"sem notas"},
            {"tag_name":"v1.0.4","draft":false,"prerelease":false},
            {"tag_name":"v1.0.3","published_at":"2027-01-01"}
        ]""")
        val rows=VersionHistory.fromReleasePage(8,page)
        assertEquals(listOf(8L,5L),rows.map{it.code})
        assertEquals("• Oito",rows.first().notes)
        assertNull(rows.last().notes)
    }

    @Test fun backfillMatchesExistingVersionOnlyAndNeverOverwritesCuratedNotes() {
        val sha="a".repeat(40)
        val backfill="""[
          {"code":10,"commitSha":"$sha","pr":42,"source":"https://github.com/AmaroPSJunior/Indriver-analyzer/pull/42","notes":["Legado 10"]},
          {"code":9,"commitSha":"$sha","pr":41,"source":"https://github.com/AmaroPSJunior/Indriver-analyzer/pull/41","notes":["Legado 9"]},
          {"code":8,"commitSha":"$sha","pr":40,"source":"https://github.com/AmaroPSJunior/Indriver-analyzer/pull/40","notes":["Legado 8"]},
          {"code":7,"commitSha":"bad","pr":39,"source":"bad","notes":["Não comprovada"]}
        ]"""
        val rows=VersionHistory.applyBackfill(listOf(entry(10),entry(9,null),entry(7,null)),backfill)
        assertEquals(listOf(10L,9L,7L),rows.map{it.code})
        assertEquals("• Alteração 10",rows[0].notes)
        assertEquals("• Legado 9",rows[1].notes)
        assertNull(rows[2].notes)
    }
}
