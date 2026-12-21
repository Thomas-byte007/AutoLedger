package com.local.autoledger

import com.local.autoledger.update.ReleaseUpdates
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReleaseUpdatesTest {
    private fun release(tag: String, host: String = "github.com"): JSONObject =
        JSONObject().put("tag_name", tag)
            .put("body", "更新说明")
            .put("assets", JSONArray().put(JSONObject()
                .put("name", "AutoLedger-$tag-release.apk")
                .put("size", 12345)
                .put("browser_download_url", "https://$host/Thomas-byte007/AutoLedger/releases/download/$tag/AutoLedger-$tag-release.apk")))

    @Test
    fun onlyNewerStableVersionsAreOffered() {
        assertNull(ReleaseUpdates.parseRelease(release("v1.0.2"), "2.0.1"))
        assertNull(ReleaseUpdates.parseRelease(release("v2.0.1"), "2.0.1"))
        assertNull(ReleaseUpdates.parseRelease(release("v2.1.0").put("prerelease", true), "2.0.1"))
        val next = checkNotNull(ReleaseUpdates.parseRelease(release("v2.10.0"), "2.9.0"))
        assertEquals("2.10.0", next.version)
        assertEquals(12345L, next.size)
    }

    @Test(expected = IOException::class)
    fun externalMirrorCannotBeUsedAsReleaseSource() {
        ReleaseUpdates.parseRelease(release("v2.0.2", "example.com"), "2.0.1")
    }

    @Test
    fun mirrorMetadataUsesOriginalAssetAndRequiresDigest() {
        val json = release("v2.0.3")
        val hash = "a".repeat(64)
        json.getJSONArray("assets").getJSONObject(0).put("digest", "sha256:$hash")
        val next = checkNotNull(ReleaseUpdates.parseRelease(json, "2.0.2", viaMirror = true))
        assertTrue(next.viaMirror)
        assertEquals("github.com", next.url.host)
        assertEquals(hash, next.digest)
    }

    @Test(expected = IOException::class)
    fun mirrorMetadataCannotOmitDigest() {
        ReleaseUpdates.parseRelease(release("v2.0.3"), "2.0.2", viaMirror = true)
    }
}
