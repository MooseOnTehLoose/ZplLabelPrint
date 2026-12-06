package io.github.mooseontehloose.zplprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
    private fun release(tag: String, pre: Boolean = tag.contains('-'), draft: Boolean = false, apk: Boolean = true) = """
        {"tag_name": "$tag", "prerelease": $pre, "draft": $draft,
         "html_url": "https://github.com/o/r/releases/tag/$tag", "body": "**New**\n- Things\n\nSHA-256: `abc`",
         "assets": [${if (apk) """{"name": "App-$tag.apk", "browser_download_url": "https://github.com/o/r/releases/download/$tag/App.apk"}""" else ""}]}
    """

    private fun list(vararg r: String) = "[" + r.joinToString(",") + "]"

    @Test
    fun versionsCompareAsSemanticVersions() {
        val order = listOf("0.1.0-alpha", "0.1.0-alpha.1", "0.1.0-alpha.2", "0.1.0-alpha.10", "0.1.0-beta", "0.1.0-beta.2", "0.1.0", "0.1.1", "0.2.0", "1.0.0")
        for (i in order.indices) for (j in order.indices) {
            assertEquals("${order[i]} vs ${order[j]}", i.compareTo(j), Updates.compare(order[i], order[j]).coerceIn(-1, 1))
        }
        assertEquals(0, Updates.compare("v1.2.0", "1.2"))
    }

    @Test
    fun aPrereleaseUserIsOfferedTheNewestPrerelease() {
        val json = list(release("v0.1.0-beta.4"), release("v0.1.0-beta.10"), release("v0.1.0-beta.3"))
        val r = Updates.newest(json, "0.1.0-beta.4")!!
        assertEquals("0.1.0-beta.10", r.version)
        assertEquals("https://github.com/o/r/releases/download/v0.1.0-beta.10/App.apk", r.apkUrl)
    }

    @Test
    fun aStableUserIsOnlyOfferedStableReleases() {
        val json = list(release("v1.1.0-beta"), release("v1.0.1"), release("v1.0.0"))
        assertEquals("1.0.1", Updates.newest(json, "1.0.0")!!.version)
        assertNull(Updates.newest(json, "1.0.1"))
    }

    @Test
    fun aPrereleaseUserIsOfferedTheStableRelease() {
        assertEquals("0.1.0", Updates.newest(list(release("v0.1.0"), release("v0.1.0-beta.4")), "0.1.0-beta.4")!!.version)
    }

    @Test
    fun draftsAndOlderReleasesAreNotOffered() {
        assertNull(Updates.newest(list(release("v0.2.0", draft = true), release("v0.0.9")), "0.1.0"))
        assertNull(Updates.newest(list(release("nightly")), "0.1.0"))
    }

    @Test
    fun withoutAnApkTheReleasePageIsOffered() {
        val r = Updates.newest(list(release("v0.2.0", apk = false)), "0.1.0")!!
        assertNull(r.apkUrl)
        assertEquals("https://github.com/o/r/releases/tag/v0.2.0", r.pageUrl)
    }

    @Test
    fun notesLoseChecksumsAndMarkdown() {
        val s = Updates.summary(Updates.newest(list(release("v0.2.0")), "0.1.0")!!.notes)
        assertEquals("New\n• Things", s)
        assertTrue(Updates.summary("word ".repeat(400)).endsWith("…"))
    }
}
