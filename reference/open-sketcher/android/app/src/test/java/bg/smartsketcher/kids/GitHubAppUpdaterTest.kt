package bg.smartsketcher.kids

import bg.smartsketcher.kids.update.GitHubReleaseParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubAppUpdaterTest {

    @Test
    fun comparesSemanticVersionsAndIgnoresPreReleases() {
        assertTrue(GitHubReleaseParser.isNewerRelease("v0.4.0", "0.3.1"))
        assertTrue(GitHubReleaseParser.isNewerRelease("v1.0.0", "0.9.9"))
        assertFalse(GitHubReleaseParser.isNewerRelease("v0.4.0", "0.4.0"))
        assertFalse(GitHubReleaseParser.isNewerRelease("v0.3.1", "0.4.0"))
        assertFalse(GitHubReleaseParser.isNewerRelease("v0.5.0-beta.1", "0.4.0"))
    }

    @Test
    fun enforcesHttpsAndGitHubHostAllowlist() {
        assertTrue(GitHubReleaseParser.isTrustedHttpsUrl("https://github.com/zhikom/open-sketcher/releases/download/v0.4.0/open-sketcher-v0.4.0.apk"))
        assertTrue(GitHubReleaseParser.isTrustedHttpsUrl("https://objects.githubusercontent.com/github-production-release-asset-2e65be/123"))
        assertTrue(GitHubReleaseParser.isTrustedHttpsUrl("https://release-assets.githubusercontent.com/some-file"))
        assertFalse(GitHubReleaseParser.isTrustedHttpsUrl("http://github.com/zhikom/open-sketcher/releases/download/v0.4.0/app.apk"))
        assertFalse(GitHubReleaseParser.isTrustedHttpsUrl("https://evil.example.com/app.apk"))
    }

    @Test
    fun parsesReleaseApkAndMatchingSha256Asset() {
        val sampleJson = """
            {
              "tag_name": "v0.4.0",
              "draft": false,
              "prerelease": false,
              "html_url": "https://github.com/zhikom/open-sketcher/releases/tag/v0.4.0",
              "body": "Added GitHub self-updater",
              "assets": [
                {
                  "name": "open-sketcher-v0.4.0.apk",
                  "size": 17123456,
                  "browser_download_url": "https://github.com/zhikom/open-sketcher/releases/download/v0.4.0/open-sketcher-v0.4.0.apk"
                },
                {
                  "name": "open-sketcher-v0.4.0.apk.sha256",
                  "size": 92,
                  "browser_download_url": "https://github.com/zhikom/open-sketcher/releases/download/v0.4.0/open-sketcher-v0.4.0.apk.sha256"
                }
              ]
            }
        """.trimIndent()

        val parsed = GitHubReleaseParser.parseLatestReleaseJson(sampleJson)
        assertNotNull(parsed)
        assertEquals("v0.4.0", parsed!!.tagName)
        assertEquals("0.4.0", parsed.versionName)
        assertEquals("open-sketcher-v0.4.0.apk", parsed.apkName)
        assertEquals(
            "https://github.com/zhikom/open-sketcher/releases/download/v0.4.0/open-sketcher-v0.4.0.apk.sha256",
            parsed.sha256DownloadUrl,
        )
    }

    @Test
    fun ignoresDraftOrPreReleaseAndParsesSha256SumFormat() {
        val draftJson = """{"tag_name":"v0.5.0","draft":true,"prerelease":false,"assets":[]}"""
        assertNull(GitHubReleaseParser.parseLatestReleaseJson(draftJson))

        val shaLine = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855  open-sketcher-v0.4.0.apk\n"
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            GitHubReleaseParser.parseSha256Hex(shaLine),
        )
    }
}
