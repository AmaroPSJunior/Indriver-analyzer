package com.uberanalyzer.update

import org.junit.Assert.*
import org.junit.Test

class ReleaseNotesTest {
    @Test fun extractsCuratedNotesWithoutInstallationBoilerplate() {
        val body = """
            APK para testes.
            <!-- analyzer-release-notes:start -->
            - Corrigimos a lista de viagens.
            - A recuperação ficou mais rápida.
            <!-- analyzer-release-notes:end -->
            Instale sobre a versão anterior.
        """.trimIndent()
        assertEquals("• Corrigimos a lista de viagens.\n• A recuperação ficou mais rápida.", ReleaseNotes.fromBody(body))
    }

    @Test fun legacyMissingAndMalformedNotesUseFallback() {
        listOf(null, "", " \n\t", "APK de testes com assinatura persistente.",
            "<!-- analyzer-release-notes:start -->\nSem final",
            "<!-- analyzer-release-notes:start -->\n<!-- analyzer-release-notes:end -->")
            .forEach { assertNull(ReleaseNotes.fromBody(it)) }
    }

    @Test fun keepsRemoteContentAsBoundedPlainTextAndDropsInvisibleControls() {
        val notes = ReleaseNotes.fromBody(
            "<!-- analyzer-release-notes:start -->\r\n- \\u202E".replace("\\u202E", "\u202E") +
            "<b>não executar</b> " + "a".repeat(3000) + "\r\n<!-- analyzer-release-notes:end -->"
        )!!
        assertTrue(notes.startsWith("• <b>não executar</b> "))
        assertFalse(notes.contains("\u202E"))
        assertTrue(notes.length <= ReleaseNotes.MAX_DISPLAY_CHARS)
        assertTrue(notes.endsWith("…"))
    }
}
