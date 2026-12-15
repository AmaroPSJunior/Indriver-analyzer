package com.uberanalyzer.update

import org.junit.Assert.*
import org.junit.Test

class ForegroundUpdateSessionTest {
    @Test fun coldAndGenuineReturnCheckOnceAndRejectOldResult() {
        val s = ForegroundUpdateSession<String>()
        val first = s.enter()!!
        assertNull(s.enter())
        s.leave()
        val second = s.enter()!!
        assertNotEquals(first, second)
        s.complete(first, "old")
        assertNull(s.take())
        s.complete(second, "newest")
        assertEquals("newest", s.take())
        assertNull(s.take())
    }
    @Test fun internalUpdaterOrPriorLaunchConsumesTheCurrentForegroundEntry() {
        val s = ForegroundUpdateSession<String>()
        val token = s.enter()!!
        s.suppress()
        s.complete(token, "never open over manual")
        assertNull(s.take())
        assertNull(s.enter())
        s.leave()
        val next = s.enter()!!
        s.complete(next, "resume")
        assertEquals("resume", s.take())
    }
    @Test fun offlineOrSameVersionKeepsNormalScreen() {
        val s = ForegroundUpdateSession<String>()
        s.complete(s.enter()!!, null)
        assertNull(s.take())
    }
    @Test fun autoOfferNeedsExactTaggedArtifactNewerAndVerifiedDigest() {
        val url = "https://github.com/AmaroPSJunior/Indriver-analyzer/releases/download/v1.0.15101/app-v1.0.15101.apk"
        val digest = "sha256:" + "a".repeat(64)
        assertTrue(ReleasePolicy.validForegroundOffer("v1.0.15101",url,4096,digest,15100))
        assertFalse(ReleasePolicy.validForegroundOffer("v1.0.15101",url,4096,digest,15101))
        assertFalse(ReleasePolicy.validForegroundOffer("v1.0.15101",url,4096,"",15100))
        assertFalse(ReleasePolicy.validForegroundOffer("v1.0.15101",url.replace("15101.apk","15102.apk"),4096,digest,15100))
        assertFalse(ReleasePolicy.validForegroundOffer("v1.0.15101",url,0,digest,15100))
        assertFalse(ReleasePolicy.validForegroundOffer("v1.0.15101",url.replace("github.com","evil.example"),4096,digest,15100))
    }
}
