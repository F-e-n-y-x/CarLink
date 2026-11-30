package com.carlink.app.update

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Where CarLink's releases are published (built locally and uploaded; docs/RELEASING.md). */
object ReleaseRepo {
    const val OWNER_REPO = "F-e-n-y-x/CarLink"
    const val LATEST_URL = "https://api.github.com/repos/$OWNER_REPO/releases/latest"
    /** The newest releases, pre-releases included (drafts are visible only when signed in): "Get test versions". */
    const val LIST_URL = "https://api.github.com/repos/$OWNER_REPO/releases?per_page=20"
    const val DOWNLOAD_PREFIX = "https://github.com/$OWNER_REPO/releases/download/"
    const val ACCEPT = "application/vnd.github+json"

    /** The universal APK (every ABI; the only name 1.0.x copies know), or the one for [abi]. */
    fun apkName(version: AppVersion, abi: String? = null) =
        if (abi == null) "CarLink-$version.apk" else "CarLink-$version-$abi.apk"
    fun checksumName(version: AppVersion, abi: String? = null) = "${apkName(version, abi)}.sha256"
}

/** A published release that carries an installable APK and its checksum. */
data class ReleaseInfo(
    val tag: String,
    val version: AppVersion,
    val title: String,
    /** The release notes (Markdown as written on GitHub). */
    val notes: String,
    val apkUrl: String,
    /** The APK's size in bytes, or 0 when GitHub did not say. */
    val apkSize: Long,
    val checksumUrl: String,
)

/** The result of reading GitHub's "latest release" answer. */
sealed interface ParsedRelease {
    data class Usable(val release: ReleaseInfo) : ParsedRelease
    data class Unusable(val reason: Reason) : ParsedRelease

    enum class Reason { NOT_JSON, DRAFT, PRERELEASE, MALFORMED_TAG, NO_APK, NO_CHECKSUM }
}

/**
 * Parses `GET /repos/{owner}/{repo}/releases/latest`. That endpoint already skips drafts and
 * pre-releases; they are rejected here as well. A release is usable only when its tag is
 * `vX.Y.Z` and it has the assets `CarLink-X.Y.Z.apk` and `CarLink-X.Y.Z.apk.sha256`, both
 * served from this repository's release downloads.
 *
 * [abis] is the device's `Build.SUPPORTED_ABIS`, preferred first: when the primary ABI has both
 * an APK and its checksum (`CarLink-X.Y.Z-<abi>.apk[.sha256]`), they are taken instead of the
 * universal pair (smaller download); releases up to 1.0.18 have only the universal pair.
 */
object ReleaseParser {
    fun parse(json: String, abis: List<String> = emptyList()): ParsedRelease {
        val release = try { JSONObject(json) } catch (_: JSONException) {
            return ParsedRelease.Unusable(ParsedRelease.Reason.NOT_JSON)
        }
        return parse(release, allowPrerelease = false, abis)
    }

    /**
     * "Get test versions": the highest usable version in `GET /repos/{owner}/{repo}/releases` (a
     * JSON array), pre-releases included; drafts never. A pre-release uses the same `vX.Y.Z` tag and
     * assets as a release, so it is verified exactly the same way. [ParsedRelease.Unusable] when none is.
     */
    fun newest(json: String, abis: List<String> = emptyList()): ParsedRelease {
        val list = try { JSONArray(json) } catch (_: JSONException) {
            return ParsedRelease.Unusable(ParsedRelease.Reason.NOT_JSON)
        }
        val parsed = (0 until list.length()).mapNotNull { list.optJSONObject(it) }.map { parse(it, allowPrerelease = true, abis) }
        return parsed.filterIsInstance<ParsedRelease.Usable>().maxByOrNull { it.release.version }
            ?: parsed.firstOrNull() ?: ParsedRelease.Unusable(ParsedRelease.Reason.NO_APK)
    }

    private fun parse(release: JSONObject, allowPrerelease: Boolean, abis: List<String>): ParsedRelease {
        if (release.optBoolean("draft")) return ParsedRelease.Unusable(ParsedRelease.Reason.DRAFT)
        if (!allowPrerelease && release.optBoolean("prerelease")) return ParsedRelease.Unusable(ParsedRelease.Reason.PRERELEASE)
        val tag = release.optString("tag_name")
        val version = AppVersion.parseTag(tag) ?: return ParsedRelease.Unusable(ParsedRelease.Reason.MALFORMED_TAG)
        val assets = release.optJSONArray("assets")
        val found = HashMap<String, Pair<String, Long>>() // asset name -> (url, size)
        for (i in 0 until (assets?.length() ?: 0)) {
            val asset = assets!!.optJSONObject(i) ?: continue
            val url = asset.optString("browser_download_url")
            if (!url.startsWith(ReleaseRepo.DOWNLOAD_PREFIX)) continue
            found[asset.optString("name")] = url to asset.optLong("size", 0L)
        }
        // Only the primary ABI: a later one could move an x86_64 unit off translated arm64, or an
        // arm64 unit to 32-bit. Its APK only with its own checksum, never the universal one's.
        val abi = abis.firstOrNull()?.takeIf { ReleaseRepo.apkName(version, it) in found && ReleaseRepo.checksumName(version, it) in found }
        val apk = found[ReleaseRepo.apkName(version, abi)] ?: return ParsedRelease.Unusable(ParsedRelease.Reason.NO_APK)
        val checksum = found[ReleaseRepo.checksumName(version, abi)]?.first
            ?: return ParsedRelease.Unusable(ParsedRelease.Reason.NO_CHECKSUM)
        return ParsedRelease.Usable(ReleaseInfo(
            tag = tag.trim(),
            version = version,
            title = release.optString("name").takeIf { it.isNotBlank() && it != "null" } ?: "CarLink $version",
            notes = release.optString("body").takeIf { it != "null" }.orEmpty(),
            apkUrl = apk.first,
            apkSize = apk.second.coerceAtLeast(0L),
            checksumUrl = checksum,
        ))
    }

    /**
     * The hex SHA-256 from a `.sha256` file: the bare digest, or `sha256sum` output
     * (`<digest>  CarLink-X.Y.Z.apk`). Null when the file holds anything else.
     */
    fun parseChecksum(text: String): String? =
        text.trim().split(Regex("\\s+")).firstOrNull()?.lowercase()?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
}

/**
 * Release notes as plain text for the update dialog: Markdown marks removed, lists as bullets.
 * Only the part before a line that is exactly [MORE_MARKER] is shown, so the release page can
 * carry install steps, screenshots and checksums below it. A leading "What's new" heading is
 * dropped: the dialog already labels the notes with it.
 */
object ReleaseNotes {
    const val MORE_MARKER = "<!-- more -->"
    private val LEADING_HEADING = Regex("""^\s{0,3}#{1,6}\s+What['’]s new\s*$""", RegexOption.IGNORE_CASE)

    fun plain(markdown: String, maxChars: Int = 4_000): String {
        val all = markdown.replace("\r\n", "\n").lines()
        val cut = all.indexOfFirst { it.trim() == MORE_MARKER }
        val kept = (if (cut < 0) all else all.take(cut)).toMutableList()
        val first = kept.indexOfFirst { it.isNotBlank() }
        if (first >= 0 && LEADING_HEADING.matches(kept[first])) kept.removeAt(first)
        val lines = kept.map { raw ->
            var line = raw.trimEnd()
            line = line.replace(Regex("""^\s{0,3}#{1,6}\s+"""), "")
            line = line.replace(Regex("""^(\s*)[-*+]\s+"""), "$1• ")
            line = line.replace(Regex("""\*\*(.+?)\*\*"""), "$1").replace(Regex("""__(.+?)__"""), "$1")
            line = line.replace(Regex("""`([^`]*)`"""), "$1")
            line = line.replace(Regex("""!?\[([^\]]*)]\([^)]*\)"""), "$1")
            line
        }
        // No more than one blank line in a row, none at the ends.
        val text = lines.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
        return if (text.length <= maxChars) text else text.take(maxChars).trimEnd() + "…"
    }
}
