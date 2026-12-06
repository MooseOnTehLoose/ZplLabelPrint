package io.github.mooseontehloose.zplprint

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Looks on GitHub for a newer release of this app and offers to download it.
 *
 * It asks GitHub's public releases API for the repository's releases; nothing
 * about the phone or its user is sent. Someone on a pre-release (such as
 * 0.1.0-beta.4) is offered newer pre-releases too; someone on a stable
 * release, only stable ones.
 */
object Updates {
    data class Release(val version: String, val pageUrl: String, val apkUrl: String?, val notes: String)

    /** Compares versions as semantic versioning does: 0.1.0-beta < 0.1.0-beta.2 < 0.1.0-beta.10 < 0.1.0. */
    fun compare(a: String, b: String): Int {
        val va = Version.parse(a) ?: return if (Version.parse(b) == null) 0 else -1
        val vb = Version.parse(b) ?: return 1
        return va.compareTo(vb)
    }

    fun isPrerelease(version: String) = Version.parse(version)?.pre?.isNotEmpty() == true

    /**
     * The newest release in [json] (GitHub's list of releases) that's newer
     * than [current], or null. Drafts are never offered, and pre-releases
     * only to someone already on one.
     */
    fun newest(json: String, current: String): Release? {
        val releases = JSONArray(json)
        val allowPre = isPrerelease(current)
        var best: Release? = null
        for (i in 0 until releases.length()) {
            val r = releases.getJSONObject(i)
            if (r.optBoolean("draft")) continue
            val version = r.optString("tag_name").removePrefix("v")
            if (Version.parse(version) == null) continue
            if ((r.optBoolean("prerelease") || isPrerelease(version)) && !allowPre) continue
            if (compare(version, current) <= 0) continue
            if (best != null && compare(version, best.version) <= 0) continue
            val assets = r.optJSONArray("assets") ?: JSONArray()
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.optString("name").endsWith(".apk") }
                ?.optString("browser_download_url")?.takeIf { it.startsWith("https://") }
            best = Release(version, r.optString("html_url"), apk, r.optString("body"))
        }
        return best
    }

    /** The release notes as plain text, without checksums, shortened for a dialog. */
    fun summary(notes: String, max: Int = 900): String {
        val text = notes.lineSequence()
            .filterNot { it.startsWith("SHA-256") || it.startsWith("Signing certificate") }
            .joinToString("\n")
            .replace("**", "").replace("`", "")
            .replace(Regex("(?m)^[-*] "), "• ")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
        return if (text.length <= max) text else text.take(max).substringBeforeLast(' ') + "…"
    }

    /** GitHub's list of releases for [repo] ("owner/name"). Call off the main thread. */
    fun fetch(repo: String, userAgent: String): String {
        val c = URL("https://api.github.com/repos/$repo/releases?per_page=20").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 10_000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", userAgent)
            if (c.responseCode != 200) throw IOException("GitHub answered ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private class Version(val core: List<Long>, val pre: List<String>) : Comparable<Version> {
        override fun compareTo(other: Version): Int {
            for (i in 0 until 3) core[i].compareTo(other.core[i]).let { if (it != 0) return it }
            // A pre-release comes before the release itself.
            when {
                pre.isEmpty() && other.pre.isEmpty() -> return 0
                pre.isEmpty() -> return 1
                other.pre.isEmpty() -> return -1
            }
            for (i in 0 until minOf(pre.size, other.pre.size)) {
                val a = pre[i]
                val b = other.pre[i]
                val na = a.toLongOrNull()
                val nb = b.toLongOrNull()
                val c = when {
                    na != null && nb != null -> na.compareTo(nb)
                    na != null -> -1 // numbers come before words
                    nb != null -> 1
                    else -> a.compareTo(b)
                }
                if (c != 0) return c
            }
            return pre.size.compareTo(other.pre.size)
        }

        companion object {
            private val PATTERN = Regex("""^v?(\d+)(?:\.(\d+))?(?:\.(\d+))?(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$""")

            fun parse(s: String): Version? {
                val m = PATTERN.matchEntire(s.trim()) ?: return null
                val core = (1..3).map { m.groupValues[it].ifEmpty { "0" }.toLongOrNull() ?: return null }
                val pre = m.groupValues[4].takeIf { it.isNotEmpty() }?.split('.') ?: emptyList()
                return Version(core, pre)
            }
        }
    }
}

/**
 * Checks for updates for an activity: [checkIfDue] at most once a day (if
 * turned on), or from the menu ([addTo], [onItem]). A newer release is
 * offered in a dialog: download it, not now, or skip that version.
 */
class UpdateCheck(private val activity: Activity, private val repo: String) {
    private val prefs = activity.getSharedPreferences("updates", Context.MODE_PRIVATE)

    var automatic: Boolean
        get() = prefs.getBoolean("automatic", true)
        set(v) = prefs.edit().putBoolean("automatic", v).apply()

    val currentVersion: String =
        runCatching { activity.packageManager.getPackageInfo(activity.packageName, 0).versionName }.getOrNull() ?: "0"

    private val userAgent = repo.substringAfter('/') + "/" + currentVersion

    fun addTo(menu: Menu) {
        menu.add(Menu.NONE, MENU_CHECK, 100, R.string.update_check)
        menu.add(Menu.NONE, MENU_AUTOMATIC, 101, R.string.update_automatic).apply {
            isCheckable = true
            isChecked = automatic
        }
    }

    /** Handles the menu items from [addTo]; false for any other. */
    fun onItem(item: MenuItem): Boolean = when (item.itemId) {
        MENU_CHECK -> {
            Toast.makeText(activity, R.string.update_checking, Toast.LENGTH_SHORT).show()
            checkNow { Toast.makeText(activity, it, Toast.LENGTH_LONG).show() }
            true
        }
        MENU_AUTOMATIC -> {
            automatic = !automatic
            item.isChecked = automatic
            true
        }
        else -> false
    }

    fun checkIfDue() {
        if (!automatic) return
        if (System.currentTimeMillis() - prefs.getLong("lastCheck", 0) < DAY_MS) return
        check(manual = false) {}
    }

    /** Checks now and reports the outcome through [report] if there's no update to offer. */
    fun checkNow(report: (String) -> Unit) = check(manual = true, report)

    private fun check(manual: Boolean, report: (String) -> Unit) {
        Thread {
            val result = runCatching { Updates.newest(Updates.fetch(repo, userAgent), currentVersion) }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                result.onSuccess { release ->
                    prefs.edit().putLong("lastCheck", System.currentTimeMillis()).apply()
                    when {
                        release == null -> report(activity.getString(R.string.update_none, currentVersion))
                        !manual && release.version == prefs.getString("skip", null) -> {}
                        else -> offer(release)
                    }
                }.onFailure { e ->
                    if (manual) report(activity.getString(R.string.update_failed, e.message ?: e.toString()))
                }
            }
        }.start()
    }

    private fun offer(release: Updates.Release) {
        val notes = Updates.summary(release.notes)
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.update_title, release.version))
            .setMessage(activity.getString(R.string.update_message, currentVersion) + if (notes.isEmpty()) "" else "\n\n$notes")
            .setPositiveButton(R.string.update_download) { _, _ ->
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.apkUrl ?: release.pageUrl)))
            }
            .setNeutralButton(R.string.update_skip) { _, _ -> prefs.edit().putString("skip", release.version).apply() }
            .setNegativeButton(R.string.update_later, null)
            .show()
    }

    private companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000
        const val MENU_CHECK = 0x75701
        const val MENU_AUTOMATIC = 0x75702
    }
}
