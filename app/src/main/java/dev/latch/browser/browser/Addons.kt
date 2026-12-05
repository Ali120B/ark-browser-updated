package dev.latch.browser.browser

import dev.latch.browser.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.WebExtension
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * The small part of addons.mozilla.org Latch needs: search, one add-on's detail, and the current
 * version of an installed add-on. Everything goes through AMO's public API v5; no account or key.
 */
object Addons {
    private const val UA = "Latch/${BuildConfig.VERSION_NAME} (Android)"

    data class Info(
        val slug: String,
        val name: String,
        val author: String,
        val summary: String,
        val iconUrl: String?,
        val users: Int,
        val rating: Double,
        val ratingCount: Int,
        val version: String,
        val xpiUrl: String?,
        val permissions: List<String>,
        val origins: List<String>,
        val optionalPermissions: List<String>,
        val listingUrl: String,
    )

    suspend fun search(query: String, limit: Int = 20): List<Info> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val json = getJson("https://addons.mozilla.org/api/v5/addons/search/?app=android&type=extension&page_size=$limit&q=$q")
        val out = ArrayList<Info>()
        val arr = json.optJSONArray("results") ?: JSONArray()
        for (i in 0 until arr.length()) parse(arr.optJSONObject(i) ?: continue)?.let { out += it }
        out
    }

    suspend fun detail(slug: String): Info? = withContext(Dispatchers.IO) {
        runCatching {
            parse(getJson("https://addons.mozilla.org/api/v5/addons/addon/${URLEncoder.encode(slug, "UTF-8")}/?app=android"))
        }.getOrNull()
    }

    /** The latest AMO version for an installed add-on, or null when it has no AMO listing. */
    suspend fun latestFor(ext: WebExtension): Info? {
        val slug = slugOf(ext.metaData.amoListingUrl) ?: return null
        return detail(slug)
    }

    fun slugOf(listingUrl: String?): String? {
        val u = listingUrl ?: return null
        val at = u.indexOf("/addon/")
        if (at < 0) return null
        return u.substring(at + 7).trim('/').substringBefore('/').takeIf { it.isNotBlank() }
    }

    fun isNewer(remote: String?, installed: String?): Boolean {
        if (remote.isNullOrBlank() || installed.isNullOrBlank()) return false
        fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val a = parts(remote); val b = parts(installed)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** Turns AMO's machine names into what the permission actually allows. */
    fun permissionLabel(raw: String): String = when (raw) {
        "<all_urls>", "*://*/*" -> "Read and change all your data on all websites"
        "tabs" -> "Read your open tabs and browsing activity"
        "activeTab" -> "Read the page you are on when you use the add-on"
        "storage", "unlimitedStorage" -> "Store data on this device"
        "cookies" -> "Read and change cookies and sign-ins"
        "contextMenus" -> "Add items to long-press and context menus"
        "alarms" -> "Schedule background work"
        "notifications" -> "Show notifications"
        "webRequest", "webRequestBlocking" -> "Block or change network requests"
        "clipboardWrite" -> "Write to the clipboard"
        "clipboardRead" -> "Read the clipboard"
        "downloads" -> "Manage downloads"
        "history" -> "Read and change browsing history"
        "bookmarks" -> "Read and change bookmarks"
        "topSites" -> "Read your most visited sites"
        "sessions" -> "Read and restore tabs"
        "scripting" -> "Run scripts on pages"
        "webNavigation" -> "See navigation between pages"
        "privacy" -> "Change privacy-related browser settings"
        "proxy" -> "Change proxy settings"
        "management" -> "Manage other add-ons"
        "nativeMessaging" -> "Talk to a companion app on this device"
        "theme" -> "Change the browser's theme"
        else -> when {
            raw.startsWith("http") || raw.startsWith("*") || raw.contains("://") -> "Access $raw"
            else -> raw.replace('_', ' ')
        }
    }

    private fun parse(o: JSONObject): Info? {
        val slug = o.optString("slug").takeIf { it.isNotBlank() } ?: return null
        val cv = o.optJSONObject("current_version")
        val file = cv?.optJSONObject("file")
        val perms = file?.optJSONArray("permissions")?.toStringList().orEmpty()
        val origins = file?.optJSONArray("host_permissions")?.toStringList().orEmpty()
        val optional = file?.optJSONArray("optional_permissions")?.toStringList().orEmpty()
        val ratings = o.optJSONObject("ratings")
        val authors = o.optJSONArray("authors")
        val author = authors?.optJSONObject(0)?.optString("name").orEmpty()
        return Info(
            slug = slug,
            name = localized(o.opt("name")).ifBlank { slug },
            author = author,
            summary = localized(o.opt("summary")),
            iconUrl = o.optString("icon_url").takeIf { it.startsWith("http") },
            users = o.optInt("average_daily_users", 0),
            rating = ratings?.optDouble("average", 0.0) ?: 0.0,
            ratingCount = ratings?.optInt("count", 0) ?: 0,
            version = cv?.optString("version").orEmpty(),
            xpiUrl = file?.optString("url")?.takeIf { it.startsWith("https") },
            permissions = perms,
            origins = origins,
            optionalPermissions = optional,
            listingUrl = "https://addons.mozilla.org/android/addon/$slug/",
        )
    }

    private fun localized(v: Any?): String = when (v) {
        is String -> v
        is JSONObject -> v.optString("en-US").ifBlank {
            v.keys().asSequence().firstOrNull()?.let { v.optString(it) }.orEmpty()
        }
        else -> ""
    }

    private fun JSONArray.toStringList(): List<String> = (0 until length()).mapNotNull { optString(it).takeIf(String::isNotBlank) }

    private fun getJson(url: String): JSONObject {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", UA)
        }
        try {
            if (conn.responseCode != 200) error("AMO HTTP ${conn.responseCode}")
            return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }
}
