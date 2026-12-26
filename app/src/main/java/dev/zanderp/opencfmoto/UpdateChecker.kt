// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
// Adapted from ionutradu252/open-cflink.
package dev.zanderp.opencfmoto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks GitHub Releases for a newer APK. Automatic check at most once a day before connect;
 * failures are silent (bike Wi‑Fi has no internet). Manual check from Setup.
 */
object UpdateChecker {

    /**
     * RideScreen AA: releases are published as vN on this repo and signed with the fork's key, so an
     * upstream (zanderp) APK can't install over it — never offer one. See [isNewerFork].
     */
    const val REPO = "mgb1982/ridescreen-aa"

    private const val API = "https://api.github.com/repos/$REPO/releases/latest"
    /** The edition without Google ([Edition]) is published as pre-releases of its own: it looks for a newer one of those. */
    private const val EDITION_TAGS = "https://api.github.com/repos/$REPO/git/matching-refs/tags/test-china"
    private const val BY_TAG = "https://api.github.com/repos/$REPO/releases/tags/"
    private const val PREF = "updates"
    private const val KEY_LAST_CHECK = "lastCheckMs"
    private const val KEY_SKIPPED = "skippedVersion"
    private const val CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L

    data class Release(
        val version: String,
        val notes: String,
        val apkUrl: String?,
        val pageUrl: String,
    ) {
        val downloadUrl: String get() = apkUrl ?: pageUrl
    }

    /** Blocking; call off the main thread. Null = nothing newer / offline / rate-limited. */
    fun check(context: Context, manual: Boolean): Release? {
        if (!manual && !dueForCheck(context)) return null
        if (Edition.noGoogle) return checkEdition(context, manual)
        val release = fetch() ?: return null
        markChecked(context)
        val newer = isNewerFork(release.version, BuildConfig.VERSION_NAME, manual)
            ?: isNewer(release.version, BuildConfig.VERSION_NAME)
        if (!newer) return null
        if (!manual && release.version == skipped(context)) return null
        return release
    }

    /** Never the normal release: it would bring back what this edition leaves out. */
    private fun checkEdition(context: Context, manual: Boolean): Release? {
        val tags = getText(EDITION_TAGS) ?: return null
        val tag = newestEditionTag(refsIn(tags), BuildConfig.BUILD_TAG)
        if (tag == null) { markChecked(context); return null }
        val release = fetch(BY_TAG + tag) ?: return null
        markChecked(context)
        if (!manual && release.version == skipped(context)) return null
        return release
    }

    private fun refsIn(json: String): List<String> = try {
        val a = JSONArray(json)
        (0 until a.length()).map { a.getJSONObject(it).optString("ref") }
    } catch (_: Exception) {
        emptyList()
    }

    /** Build number of a tag of the edition ("test-china-slim-655" is 655; also as "refs/tags/..."), null for any other tag. */
    internal fun editionBuild(tag: String): Int? =
        Regex("^(?:refs/tags/)?test-china[A-Za-z0-9._-]*-(\\d+)$").find(tag.trim())?.groupValues?.get(1)?.toIntOrNull()

    /** The newest tag of the edition above the installed one, null when there is none. A build without a tag is older than any. */
    internal fun newestEditionTag(refs: List<String>, installedTag: String): String? {
        val mine = editionBuild(installedTag) ?: 0
        return refs.mapNotNull { ref -> editionBuild(ref)?.let { it to ref.trim().removePrefix("refs/tags/") } }
            .filter { it.first > mine }
            .maxByOrNull { it.first }
            ?.second
    }

    /** What GitHub answers, or null: no network, rate limit, not there. */
    private fun getText(url: String): String? = try {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "RideScreenAA")
        }
        try {
            if (conn.responseCode != 200) null else conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    } catch (_: Exception) {
        null
    }

    private fun fetch(url: String = API): Release? {
        val text = getText(url) ?: return null
        return try {
            val json = JSONObject(text)
            val assets = json.optJSONArray("assets")
            var apk: String? = null
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val name = a.optString("name")
                    // Releases also carry the Wear OS companion: never offer that to the phone.
                    if (name.endsWith(".apk", ignoreCase = true) && !name.contains("wear", ignoreCase = true)) {
                        apk = a.optString("browser_download_url")
                        break
                    }
                }
            }
            Release(
                version = json.optString("tag_name").ifBlank { json.optString("name") },
                notes = json.optString("body").trim(),
                apkUrl = apk,
                pageUrl = json.optString("html_url", "https://github.com/$REPO/releases"),
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * RideScreen AA versioning: tags "v1", "v1.1", … vs versionName "1", "1.1" (release) or "1-dev".
     * Null when the tag isn't one of ours (fall back to [isNewer]). A "-dev" build is never nagged
     * automatically; on a manual check it is offered the latest release. Builds from before the
     * rename ("…-zontesN") are always offered a RideScreen release.
     */
    internal fun isNewerFork(latestTag: String, currentVersion: String, manual: Boolean): Boolean? {
        val latest = Regex("^v(\\d+(?:\\.\\d+)*)$", RegexOption.IGNORE_CASE).find(latestTag.trim())
            ?.groupValues?.get(1) ?: return null
        if (currentVersion.contains("-dev", ignoreCase = true)) return manual   // "1-dev" or "1-dev.161"
        if (currentVersion.contains("zontes", ignoreCase = true)) return true
        return isNewer(latest, currentVersion)
    }

    /**
     * "2.5.1-rc2" is a release candidate OF 2.5.1, so it is older than the final "2.5.1" — not "2.5.1.2",
     * which is what reading every digit gave (2.5.1-rc2 testers would never have been offered 2.5.1).
     */
    internal fun isNewer(latest: String, current: String): Boolean {
        val rc = Regex("^(.*?)-rc\\d*$", RegexOption.IGNORE_CASE).find(current.trim())
        val a = numbers(latest)
        val b = numbers(rc?.groupValues?.get(1) ?: current)
        if (a.isEmpty()) return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return rc != null   // same numbers: the final beats its own release candidate
    }

    private fun numbers(v: String): List<Int> =
        Regex("\\d+").findAll(v).map { it.value.toIntOrNull() ?: 0 }.toList()

    private fun prefs(context: Context) = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private fun dueForCheck(context: Context): Boolean =
        System.currentTimeMillis() - prefs(context).getLong(KEY_LAST_CHECK, 0L) > CHECK_INTERVAL_MS

    private fun markChecked(context: Context) {
        prefs(context).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
    }

    private fun skipped(context: Context): String? = prefs(context).getString(KEY_SKIPPED, null)

    fun skip(context: Context, version: String) {
        prefs(context).edit().putString(KEY_SKIPPED, version).apply()
    }
}
