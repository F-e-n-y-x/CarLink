package com.carlink.app.update

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** org.json is Android's, so these run on Robolectric. Fixtures: src/test/resources/update/. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class ReleaseParserTest {

    private fun fixture(name: String): String =
        checkNotNull(javaClass.classLoader!!.getResource("update/$name")) { "missing fixture $name" }.readText()

    private fun unusable(name: String): ParsedRelease.Reason? =
        (ReleaseParser.parse(fixture(name)) as? ParsedRelease.Unusable)?.reason

    @Test fun parsesAUsableRelease() {
        val release = (ReleaseParser.parse(fixture("release_ok.json")) as ParsedRelease.Usable).release
        assertEquals("v1.1.0", release.tag)
        assertEquals(AppVersion(1, 1, 0), release.version)
        assertEquals("CarLink 1.1.0", release.title)
        assertEquals("https://github.com/F-e-n-y-x/CarLink/releases/download/v1.1.0/CarLink-1.1.0.apk", release.apkUrl)
        assertEquals("https://github.com/F-e-n-y-x/CarLink/releases/download/v1.1.0/CarLink-1.1.0.apk.sha256", release.checksumUrl)
        assertEquals(48_234_567L, release.apkSize)
        assertTrue(release.notes.contains("Faster"))
    }

    @Test fun releaseWithoutApkIsUnusable() = assertEquals(ParsedRelease.Reason.NO_APK, unusable("release_no_apk.json"))

    @Test fun releaseWithoutChecksumIsUnusable() = assertEquals(ParsedRelease.Reason.NO_CHECKSUM, unusable("release_no_sha.json"))

    @Test fun preReleaseIsUnusable() = assertEquals(ParsedRelease.Reason.PRERELEASE, unusable("release_prerelease.json"))

    @Test fun malformedTagIsIgnored() = assertEquals(ParsedRelease.Reason.MALFORMED_TAG, unusable("release_malformed_tag.json"))

    @Test fun assetsFromAnotherRepositoryAreIgnored() =
        assertEquals(ParsedRelease.Reason.NO_APK, unusable("release_foreign_assets.json"))

    @Test fun draftAndGarbageAreUnusable() {
        assertEquals(ParsedRelease.Reason.DRAFT,
            (ReleaseParser.parse(fixture("release_ok.json").replace("\"draft\": false", "\"draft\": true")) as ParsedRelease.Unusable).reason)
        assertEquals(ParsedRelease.Reason.NOT_JSON, (ReleaseParser.parse("<html>rate limited</html>") as ParsedRelease.Unusable).reason)
        assertEquals(ParsedRelease.Reason.MALFORMED_TAG, (ReleaseParser.parse("{}") as ParsedRelease.Unusable).reason)
    }

    /** release_ok.json (universal pair) plus per-ABI assets: [apks] with a checksum, [apkOnly] without one. */
    private fun withAbiAssets(apks: List<String>, apkOnly: List<String> = emptyList(), base: String = fixture("release_ok.json")): String {
        fun asset(name: String, size: Long) =
            """{"name": "$name", "size": $size, "browser_download_url": "https://github.com/F-e-n-y-x/CarLink/releases/download/v1.1.0/$name"}"""
        val extra = (apks + apkOnly).map { asset("CarLink-1.1.0-$it.apk", 1_000L + it.length) } +
            apks.map { asset("CarLink-1.1.0-$it.apk.sha256", 83) }
        return base.replace("\"assets\": [", "\"assets\": [" + extra.joinToString(",") + ",")
    }

    private fun picked(json: String, vararg abis: String) =
        (ReleaseParser.parse(json, abis.toList()) as ParsedRelease.Usable).release

    @Test fun takesTheApkForThePrimaryAbi() {
        val all = withAbiAssets(listOf("arm64-v8a", "armeabi-v7a", "x86"))
        val arm64 = picked(all, "arm64-v8a", "armeabi-v7a", "armeabi")
        assertEquals("https://github.com/F-e-n-y-x/CarLink/releases/download/v1.1.0/CarLink-1.1.0-arm64-v8a.apk", arm64.apkUrl)
        assertEquals("https://github.com/F-e-n-y-x/CarLink/releases/download/v1.1.0/CarLink-1.1.0-arm64-v8a.apk.sha256", arm64.checksumUrl)
        assertEquals(1_009L, arm64.apkSize) // the chosen asset's size, not the universal one's
        assertTrue(picked(all, "armeabi-v7a", "armeabi").apkUrl.endsWith("/CarLink-1.1.0-armeabi-v7a.apk"))
        assertTrue(picked(all, "x86", "armeabi-v7a").apkUrl.endsWith("/CarLink-1.1.0-x86.apk"))
        // An x86_64 unit has no x86_64 APK: the universal one (it may run arm64 translated), not x86.
        assertTrue(picked(all, "x86_64", "x86", "arm64-v8a").apkUrl.endsWith("/CarLink-1.1.0.apk"))
    }

    @Test fun fallsBackToTheUniversalApk() {
        val all = withAbiAssets(listOf("arm64-v8a", "armeabi-v7a", "x86"))
        // No matching ABI, no ABI list (the default), or a release from before per-ABI APKs.
        for (release in listOf(picked(all, "armeabi", "mips"), picked(all), picked(fixture("release_ok.json"), "arm64-v8a"))) {
            assertTrue(release.apkUrl.endsWith("/CarLink-1.1.0.apk"))
            assertTrue(release.checksumUrl!!.endsWith("/CarLink-1.1.0.apk.sha256"))
            assertEquals(48_234_567L, release.apkSize)
        }
    }

    @Test fun aPrimaryAbiApkWithoutItsOwnChecksumFallsBackToTheUniversalPair() {
        // Never the arm64 APK with the universal checksum (it could only fail verification), and
        // never a step down to 32-bit armeabi-v7a.
        val json = withAbiAssets(apks = listOf("armeabi-v7a"), apkOnly = listOf("arm64-v8a"))
        val release = picked(json, "arm64-v8a", "armeabi-v7a")
        assertTrue(release.apkUrl.endsWith("/CarLink-1.1.0.apk"))
        assertTrue(release.checksumUrl!!.endsWith("/CarLink-1.1.0.apk.sha256"))
    }

    @Test fun testVersionsPickTheAbiApkToo() {
        val list = "[" + withAbiAssets(listOf("arm64-v8a")).replace("1.1.0", "1.2.0").replace("\"prerelease\": false", "\"prerelease\": true") +
            "," + fixture("release_ok.json") + "]"
        val release = (ReleaseParser.newest(list, listOf("arm64-v8a")) as ParsedRelease.Usable).release
        assertEquals(AppVersion(1, 2, 0), release.version)
        assertTrue(release.apkUrl.endsWith("/CarLink-1.2.0-arm64-v8a.apk"))
        val source = GitHubReleaseSource(FakeHttp(HttpText(200, withAbiAssets(listOf("x86")))), AppVersion(1, 0, 0), listOf("x86"))
        assertTrue((source.latest() as CheckOutcome.Newer).release.apkUrl.endsWith("/CarLink-1.1.0-x86.apk"))
    }

    /** What releases after 1.1.0 look like: a digest on every asset, one `.sha256`, for the universal APK. */
    private fun withDigests(digest: String = "sha256:" + "AB".repeat(32)): String =
        withAbiAssets(emptyList(), apkOnly = listOf("arm64-v8a", "x86"))
            .replace("\"size\":", "\"digest\": \"$digest\", \"size\":")

    @Test fun gitHubsDigestReplacesTheChecksumFile() {
        val arm64 = picked(withDigests(), "arm64-v8a", "armeabi-v7a")
        assertTrue(arm64.apkUrl.endsWith("/CarLink-1.1.0-arm64-v8a.apk"))
        assertEquals("ab".repeat(32), arm64.sha256)
        assertNull(arm64.checksumUrl)
        // No checksum file at all is fine too, once GitHub gives the digest.
        val noFile = fixture("release_no_sha.json").replace("\"size\":", "\"digest\": \"sha256:${"cd".repeat(32)}\", \"size\":")
        assertEquals("cd".repeat(32), picked(noFile).sha256)
    }

    @Test fun anUnusableDigestCountsAsNone() {
        for (digest in listOf("", "null", "sha512:" + "ab".repeat(64), "sha256:abc", "ab".repeat(32))) {
            val release = picked(withDigests(digest), "arm64-v8a")
            assertTrue(digest, release.apkUrl.endsWith("/CarLink-1.1.0.apk"))
            assertNull(digest, release.sha256)
            assertTrue(digest, release.checksumUrl!!.endsWith("/CarLink-1.1.0.apk.sha256"))
        }
    }

    @Test fun parsesChecksumFiles() {
        val hex = "a".repeat(64)
        assertEquals(hex, ReleaseParser.parseChecksum(hex))
        assertEquals(hex, ReleaseParser.parseChecksum("${hex.uppercase()}  CarLink-1.1.0.apk\n"))
        assertNull(ReleaseParser.parseChecksum("not a digest"))
        assertNull(ReleaseParser.parseChecksum("abc123"))
        assertNull(ReleaseParser.parseChecksum(""))
    }

    @Test fun releaseNotesBecomePlainText() {
        val notes = ReleaseNotes.plain((ReleaseParser.parse(fixture("release_ok.json")) as ParsedRelease.Usable).release.notes)
        // The dialog has its own "What's new" label, so a leading heading saying the same is dropped.
        assertEquals("• Faster wireless CarPlay\n• Fixed Android Auto audio\n\nSee the changelog.", notes)
        assertEquals("• Faster", ReleaseNotes.plain("\n### What’s New\n- Faster"))
        assertEquals("What's new: faster", ReleaseNotes.plain("What's new: faster"))
        assertEquals("Fixes\n\n• What's new", ReleaseNotes.plain("## Fixes\n\n- What's new"))
        assertTrue(ReleaseNotes.plain("x".repeat(5000)).endsWith("…"))
    }

    @Test fun popupStopsAtTheMoreMarker() {
        val body = "## What's new\r\n\r\n- Faster CarPlay\r\n\r\n<!-- more -->\r\n\r\n## Install\r\n![shot](x.webp)"
        assertEquals("• Faster CarPlay", ReleaseNotes.plain(body))
        // An indented marker counts; text that merely mentions it does not cut.
        assertEquals("a", ReleaseNotes.plain("a\n  <!-- more -->  \nb"))
        assertEquals("a <!-- more --> b", ReleaseNotes.plain("a <!-- more --> b"))
    }

    @Test fun gitHubSourceAnswers() {
        val current = AppVersion(1, 0, 0)
        fun source(answer: HttpText) = GitHubReleaseSource(FakeHttp(answer), current).latest()
        val ok = fixture("release_ok.json")
        assertTrue(source(HttpText(200, ok)) is CheckOutcome.Newer)
        assertEquals(CheckOutcome.UpToDate, GitHubReleaseSource(FakeHttp(HttpText(200, ok)), AppVersion(1, 1, 0)).latest())
        assertEquals(CheckOutcome.UpToDate, source(HttpText(200, fixture("release_no_apk.json"))))
        assertEquals(CheckOutcome.UpToDate, source(HttpText(404, "{\"message\":\"Not Found\"}")))
        assertEquals(CheckOutcome.RateLimited, source(HttpText(403, "{}", rateLimited = true)))
        assertEquals(CheckOutcome.RateLimited, source(HttpText(429, "", rateLimited = true)))
        assertTrue(source(HttpText(500, "")) is CheckOutcome.Failed)
        assertTrue(GitHubReleaseSource(FakeHttp(null), current).latest() is CheckOutcome.Failed)
    }

    /** [fixture] as version [v] (tag, assets), a pre-release or draft when asked. */
    private fun release(v: String, prerelease: Boolean = false, draft: Boolean = false): String =
        fixture("release_ok.json").replace("1.1.0", v)
            .replace("\"prerelease\": false", "\"prerelease\": $prerelease").replace("\"draft\": false", "\"draft\": $draft")

    private fun versionOf(parsed: ParsedRelease) = (parsed as ParsedRelease.Usable).release.version

    @Test fun testVersionsTakeTheHighestUsableReleaseOrPreRelease() {
        // GitHub lists newest first by date, not by version: the highest version wins.
        val list = "[" + listOf(release("1.0.16"), release("1.0.17", prerelease = true), release("1.0.18", draft = true),
            fixture("release_no_apk.json").replace("1.1.0", "1.0.19")).joinToString(",") + "]"
        assertEquals(AppVersion(1, 0, 17), versionOf(ReleaseParser.newest(list)))
        // A stable release newer than every pre-release is still offered.
        assertEquals(AppVersion(1, 1, 0), versionOf(ReleaseParser.newest("[${release("1.0.17", prerelease = true)},${release("1.1.0")}]")))
        assertTrue(ReleaseParser.newest("[]") is ParsedRelease.Unusable)
        assertTrue(ReleaseParser.newest("{}") is ParsedRelease.Unusable)
        assertEquals(ParsedRelease.Reason.DRAFT, (ReleaseParser.newest("[${release("1.2.0", draft = true)}]") as ParsedRelease.Unusable).reason)
        // Without test versions a pre-release is never usable.
        assertEquals(ParsedRelease.Reason.PRERELEASE,
            (ReleaseParser.parse(release("1.0.17", prerelease = true)) as ParsedRelease.Unusable).reason)
    }

    @Test fun gitHubSourceAsksForTheListOnlyWithTestVersions() {
        val list = "[${release("1.0.17", prerelease = true)},${release("1.0.16")}]"
        var beta = true
        val source = GitHubReleaseSource(FakeHttp(HttpText(200, list), ReleaseRepo.LIST_URL), AppVersion(1, 0, 16)) { beta }
        assertEquals(AppVersion(1, 0, 17), (source.latest() as CheckOutcome.Newer).release.version)
        assertEquals(CheckOutcome.UpToDate,
            GitHubReleaseSource(FakeHttp(HttpText(200, list), ReleaseRepo.LIST_URL), AppVersion(1, 0, 17)) { true }.latest())
        beta = false
        assertEquals(CheckOutcome.UpToDate,
            GitHubReleaseSource(FakeHttp(HttpText(200, release("1.0.16"))), AppVersion(1, 0, 16)) { beta }.latest())
    }

    private class FakeHttp(private val answer: HttpText?, private val expectedUrl: String = ReleaseRepo.LATEST_URL) : UpdateHttp {
        override fun getText(url: String, accept: String?): HttpText {
            assertEquals(expectedUrl, url)
            assertEquals("application/vnd.github+json", accept)
            return answer ?: throw java.io.IOException("offline")
        }
        override fun download(url: String, destination: File, isCancelled: () -> Boolean, onProgress: (Long, Long?) -> Unit) =
            error("not used")
    }
}
