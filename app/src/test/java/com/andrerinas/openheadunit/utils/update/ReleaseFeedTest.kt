package com.andrerinas.openheadunit.utils.update

import android.app.Application
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** Robolectric only for org.json, which is a stub in plain unit tests. */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE)
class ReleaseFeedTest {

    private fun asset(name: String, state: String = "uploaded", url: String? = null, size: Long = 100) =
        """{"name":"$name","state":"$state","size":$size,
           "browser_download_url":"${url ?: "https://github.com/Ausama0/BLYD/releases/download/x/$name"}"}"""

    private fun release(tag: String, draft: Boolean = false, prerelease: Boolean = true, body: String? = "notes", assets: Array<String>) =
        """{"tag_name":"$tag","draft":$draft,"prerelease":$prerelease,
           "body":${if (body == null) "null" else "\"$body\""},
           "assets":[${assets.joinToString(",")}]}"""

    private fun both(version: String) = arrayOf(asset("BLYD-$version.apk"), asset(ReleaseFeed.SUMS_NAME))

    /** Newest first, as GitHub lists them: a draft, a release missing its checksums, then the one to pick. */
    private val sample = "[" + listOf(
        release("v1.0.6", draft = true, prerelease = false, body = "draft", assets = both("1.0.6")),
        release("v1.0.5", assets = arrayOf(asset("BLYD-1.0.5.apk"))),
        release(
            "v1.0.4",
            body = "**Experimental.** Installs over earlier versions.\\r\\n\\r\\n### Fixed\\r\\n- The [hotspot](https://example.org) keeps its layout",
            assets = arrayOf(
                asset(ReleaseFeed.SUMS_NAME, url = "https://github.com/Ausama0/BLYD/releases/download/v1.0.4/SHA256SUMS.txt", size = 81),
                asset("BLYD-1.0.4.apk", url = "https://github.com/Ausama0/BLYD/releases/download/v1.0.4/BLYD-1.0.4.apk", size = 11590809),
            ),
        ),
        release("v1.0.3", prerelease = false, assets = both("1.0.3")),
    ).joinToString(",") + "]"

    @Test
    fun `drafts and releases without both assets are skipped, pre-releases are taken`() {
        val picked = ReleaseFeed.pick(sample)
        assertNotNull(picked)
        picked!!
        assertEquals("v1.0.4", picked.tag)
        assertEquals("1.0.4", picked.version)
        assertTrue(picked.prerelease)
        assertEquals("BLYD-1.0.4.apk", picked.apkName)
        assertEquals("https://github.com/Ausama0/BLYD/releases/download/v1.0.4/BLYD-1.0.4.apk", picked.apkUrl)
        assertEquals("https://github.com/Ausama0/BLYD/releases/download/v1.0.4/SHA256SUMS.txt", picked.sumsUrl)
        assertEquals(11590809L, picked.apkSize)
        assertEquals("Experimental. Installs over earlier versions.\nFixed\n• The hotspot keeps its layout", picked.notes)
    }

    @Test
    fun `a stable release is taken too`() {
        val json = "[" + release("v1.0.3", prerelease = false, assets = both("1.0.3")) + "]"
        val picked = ReleaseFeed.pick(json)!!
        assertEquals("1.0.3", picked.version)
        assertEquals(false, picked.prerelease)
    }

    @Test
    fun `an APK named for another version does not count`() {
        val json = "[" + release("v1.0.4", assets = arrayOf(asset("BLYD-1.0.3.apk"), asset(ReleaseFeed.SUMS_NAME))) + "," +
            release("v1.0.3", assets = both("1.0.3")) + "]"
        assertEquals("v1.0.3", ReleaseFeed.pick(json)!!.tag)
    }

    @Test
    fun `a release missing its APK is skipped`() {
        val json = "[" + release("v1.0.4", assets = arrayOf(asset(ReleaseFeed.SUMS_NAME))) + "]"
        assertNull(ReleaseFeed.pick(json))
    }

    @Test
    fun `an asset still uploading is not usable`() {
        val json = "[" + release("v1.0.4", assets = arrayOf(asset("BLYD-1.0.4.apk", state = "starter"), asset(ReleaseFeed.SUMS_NAME))) + "," +
            release("v1.0.3", assets = both("1.0.3")) + "]"
        assertEquals("v1.0.3", ReleaseFeed.pick(json)!!.tag)
    }

    @Test
    fun `an asset served over plain http is not usable`() {
        val json = "[" + release(
            "v1.0.4",
            assets = arrayOf(asset("BLYD-1.0.4.apk", url = "http://example.org/BLYD-1.0.4.apk"), asset(ReleaseFeed.SUMS_NAME)),
        ) + "]"
        assertNull(ReleaseFeed.pick(json))
    }

    @Test
    fun `a tag that is not a version is skipped`() {
        val json = "[" + release("nightly", assets = both("nightly")) + "," + release("v1.0.3", assets = both("1.0.3")) + "]"
        assertEquals("v1.0.3", ReleaseFeed.pick(json)!!.tag)
    }

    @Test
    fun `no releases gives null`() {
        assertNull(ReleaseFeed.pick("[]"))
        assertNull(ReleaseFeed.pick("[" + release("v1.0.4", draft = true, assets = both("1.0.4")) + "]"))
    }

    @Test
    fun `missing notes give an empty summary`() {
        val json = "[" + release("v1.0.4", body = null, assets = both("1.0.4")) + "]"
        assertEquals("", ReleaseFeed.pick(json)!!.notes)
    }

    @Test(expected = JSONException::class)
    fun `an answer that is not a list throws`() {
        ReleaseFeed.pick("""{"message":"API rate limit exceeded"}""")
    }

    @Test
    fun `long notes are cut to a few lines`() {
        val body = (1..20).joinToString("\n") { "- Change number $it" }
        val summary = ReleaseNotes.summarize(body)
        assertEquals(ReleaseNotes.MAX_LINES, summary.lines().size)
        assertTrue(summary.startsWith("• Change number 1\n"))
        assertTrue(summary.endsWith("…"))
    }

    @Test
    fun `very long notes are cut to the character limit`() {
        val summary = ReleaseNotes.summarize("x".repeat(5000))
        assertTrue(summary.length <= ReleaseNotes.MAX_CHARS + 1)
        assertTrue(summary.endsWith("…"))
    }
}
