package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Test

class WearUpdaterTest {
    @Test fun latestStableWithoutTag() {
        assertEquals("https://api.github.com/repos/a/b/releases/latest", WearReleaseUrl.of("a/b", null))
        assertEquals("https://api.github.com/repos/a/b/releases/latest", WearReleaseUrl.of("a/b", ""))
    }

    @Test fun thisBuildsPreReleaseByTag() {
        assertEquals("https://api.github.com/repos/a/b/releases/tags/test-v25-rc4-slim-556",
            WearReleaseUrl.of("a/b", "test-v25-rc4-slim-556"))
    }
}

class WearApkRulesTest {
    @Test fun packageMustBeThePhonesOwn() {
        org.junit.Assert.assertTrue(WearApkRules.packageOk("a.b", "a.b"))
        org.junit.Assert.assertFalse(WearApkRules.packageOk("x.y", "a.b"))
        org.junit.Assert.assertFalse(WearApkRules.packageOk(null, "a.b"))
    }

    @Test fun signers() {
        org.junit.Assert.assertTrue(WearApkRules.signersCompatible(setOf("aa"), setOf("aa")))
        org.junit.Assert.assertFalse(WearApkRules.signersCompatible(setOf("aa"), setOf("bb")))
        org.junit.Assert.assertTrue(WearApkRules.signersCompatible(null, setOf("bb")))
        org.junit.Assert.assertTrue(WearApkRules.signersCompatible(setOf("aa"), emptySet()))
    }

    @Test fun httpsOnly() {
        org.junit.Assert.assertTrue(WearApkRules.httpsOnly("https://github.com/x"))
        org.junit.Assert.assertFalse(WearApkRules.httpsOnly("http://github.com/x"))
        org.junit.Assert.assertFalse(WearApkRules.httpsOnly("file:///x"))
        org.junit.Assert.assertFalse(WearApkRules.httpsOnly(null))
    }
}
