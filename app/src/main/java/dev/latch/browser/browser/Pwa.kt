package dev.latch.browser.browser

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.mutableStateListOf
import androidx.core.content.edit
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import dev.latch.browser.PwaActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.UUID

/** A web app manifest that can be installed as a standalone Latch app. */
data class PwaShareTarget(
    val action: String,
    val method: String,
    val enctype: String,
    val params: Map<String, String>,
)

data class Pwa(
    val id: String,
    val name: String,
    val shortName: String,
    val startUrl: String,
    val scope: String,
    val themeColor: String?,
    val backgroundColor: String?,
    val iconFile: String?,
    val display: String,
    val shareTarget: PwaShareTarget?,
    /** Where the icon can be fetched from; only used while installing, never persisted. */
    val iconUrl: String? = null,
)

/** The fields Latch needs from a page's web app manifest, with every URL already resolved. */
object PwaManifest {
    fun parse(baseUrl: String, manifest: JSONObject): Pwa? {
        val name = str(manifest, "name").ifBlank { str(manifest, "short_name") }.trim()
        if (name.isBlank()) return null
        val start = resolve(baseUrl, str(manifest, "start_url").ifBlank { baseUrl }) ?: return null
        if (!start.startsWith("http://") && !start.startsWith("https://")) return null
        val scope = resolve(baseUrl, str(manifest, "scope"))
            ?: runCatching { URI(start).resolve(".").toString() }.getOrNull()
            ?: start
        val theme = str(manifest, "theme_color").takeIf(::isColor)
        val bg = str(manifest, "background_color").takeIf(::isColor)
        val icon = bestIcon(baseUrl, manifest.optJSONArray("icons"))
        val share = parseShare(baseUrl, manifest.optJSONObject("share_target"))
        return Pwa(
            id = "pwa-" + UUID.randomUUID().toString().take(8),
            name = name,
            shortName = str(manifest, "short_name").ifBlank { name }.trim().take(32),
            startUrl = start,
            scope = scope,
            themeColor = theme,
            backgroundColor = bg,
            iconFile = null,
            display = str(manifest, "display").ifBlank { "standalone" },
            shareTarget = share,
            iconUrl = icon,
        )
    }

    /** JSON null must never become the string "null" in a shortcut or an install dialog. */
    private fun str(o: JSONObject, key: String): String {
        val v = o.opt(key) ?: return ""
        return if (v == JSONObject.NULL) "" else v.toString()
    }

    private fun isColor(s: String): Boolean = runCatching { android.graphics.Color.parseColor(s) }.isSuccess

    private fun resolve(base: String, value: String?): String? {
        if (value.isNullOrBlank()) return null
        return runCatching { URI(base).resolve(value).toString() }.getOrNull()
    }

    /** The biggest usable icon, preferring a normal square PNG. */
    private fun bestIcon(base: String, icons: JSONArray?): String? {
        if (icons == null) return null
        var best: String? = null
        var bestSize = -1
        for (i in 0 until icons.length()) {
            val o = icons.optJSONObject(i) ?: continue
            val src = resolve(base, str(o, "src")) ?: continue
            if (!src.startsWith("http")) continue
            val sizes = str(o, "sizes").split(' ').mapNotNull {
                val p = it.lowercase().split('x')
                if (p.size == 2) p[0].toIntOrNull() else if (it.endsWith("any")) 512 else null
            }.maxOrNull() ?: 0
            val type = str(o, "type")
            val score = sizes + if (type.contains("png", true) || src.contains(".png", true)) 32 else 0
            if (score > bestSize) { bestSize = score; best = src }
        }
        return best
    }

    private fun parseShare(base: String, o: JSONObject?): PwaShareTarget? {
        if (o == null) return null
        val action = resolve(base, str(o, "action")) ?: return null
        val params = LinkedHashMap<String, String>()
        o.optJSONObject("params")?.let { p ->
            for (key in listOf("title", "text", "url")) {
                val v = str(p, key)
                if (v.isNotBlank()) params[key] = v
            }
        }
        return PwaShareTarget(
            action = action,
            method = str(o, "method").ifBlank { "GET" }.uppercase(),
            enctype = str(o, "enctype").ifBlank { "application/x-www-form-urlencoded" },
            params = params,
        )
    }
}

/** Installed web apps. Device-local, like Spaces: never synced and never part of the browser's tabs. */
object Pwas {
    private const val FILE = "latch_pwas"
    private const val KEY = "installed"
    private lateinit var sp: android.content.SharedPreferences
    private lateinit var app: Context

    val installed = mutableStateListOf<Pwa>()

    fun init(ctx: Context) {
        if (::sp.isInitialized) return
        app = ctx.applicationContext
        sp = app.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        installed.clear()
        val raw = sp.getString(KEY, null) ?: return
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                installed += Pwa(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    shortName = o.optString("shortName", o.getString("name")),
                    startUrl = o.getString("startUrl"),
                    scope = o.optString("scope", o.getString("startUrl")),
                    themeColor = o.optString("themeColor").takeIf(String::isNotBlank),
                    backgroundColor = o.optString("backgroundColor").takeIf(String::isNotBlank),
                    iconFile = o.optString("iconFile").takeIf(String::isNotBlank),
                    display = o.optString("display", "standalone"),
                    shareTarget = o.optJSONObject("shareTarget")?.let { s ->
                        val params = LinkedHashMap<String, String>()
                        s.optJSONObject("params")?.let { p ->
                            p.keys().forEach { k -> params[k] = p.optString(k) }
                        }
                        PwaShareTarget(
                            action = s.optString("action"),
                            method = s.optString("method", "GET"),
                            enctype = s.optString("enctype", "application/x-www-form-urlencoded"),
                            params = params,
                        )
                    },
                    iconUrl = null,
                )
            }
        }
    }

    fun save() {
        val arr = JSONArray()
        installed.forEach { p ->
            val o = JSONObject()
                .put("id", p.id).put("name", p.name).put("shortName", p.shortName)
                .put("startUrl", p.startUrl).put("scope", p.scope)
                .put("themeColor", p.themeColor ?: "").put("backgroundColor", p.backgroundColor ?: "")
                .put("iconFile", p.iconFile ?: "").put("display", p.display)
            p.shareTarget?.let { s ->
                val params = JSONObject()
                s.params.forEach { (k, v) -> params.put(k, v) }
                o.put("shareTarget", JSONObject()
                    .put("action", s.action).put("method", s.method).put("enctype", s.enctype)
                    .put("params", params))
            }
            arr.put(o)
        }
        sp.edit { putString(KEY, arr.toString()) }
    }

    fun byId(id: String?): Pwa? = installed.firstOrNull { it.id == id }

    fun byStartUrl(url: String): Pwa? = installed.firstOrNull { it.startUrl.trimEnd('/') == url.trimEnd('/') }

    fun findForOrigin(origin: String?): Pwa? {
        val host = runCatching { URI(origin ?: return null).host }.getOrNull() ?: return null
        return installed.firstOrNull { runCatching { URI(it.scope).host }.getOrNull() == host }
    }

    fun shareTargets(): List<Pwa> = installed.filter { it.shareTarget != null }

    fun launch(ctx: Context, pwa: Pwa, url: String? = null, formHtml: String? = null) {
        val i = Intent(ctx, PwaActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .putExtra(PwaActivity.EXTRA_ID, pwa.id)
        url?.let { i.putExtra(PwaActivity.EXTRA_URL, it) }
        formHtml?.let { i.putExtra(PwaActivity.EXTRA_FORM_HTML, it) }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        ctx.startActivity(i)
    }

    /**
     * Stores the app (replacing an older copy with the same start URL), downloads its icon in the
     * background, and asks the launcher to pin a shortcut. Callback runs on the main thread.
     */
    fun install(ctx: Context, draft: Pwa, onDone: (Pwa?, Throwable?) -> Unit) {
        init(ctx)
        val old = byStartUrl(draft.startUrl)
        val pwa = draft.copy(id = old?.id ?: draft.id, iconFile = old?.iconFile)
        if (old != null) {
            val at = installed.indexOf(old)
            if (at >= 0) installed[at] = pwa else installed.add(pwa)
        } else installed.add(pwa)
        save()
        val iconUrl = draft.iconUrl
        if (iconUrl == null) { addShortcut(ctx, pwa); onDone(pwa, null); return }
        kotlin.concurrent.thread(name = "latch-pwa-icon") {
            val file = runCatching { downloadIcon(ctx, pwa.id, iconUrl) }.getOrNull()
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                val latest = byId(pwa.id)
                if (latest != null && file != null) {
                    val updated = latest.copy(iconFile = file.absolutePath)
                    val i = installed.indexOf(latest)
                    if (i >= 0) installed[i] = updated
                    save()
                    addShortcut(ctx, updated)
                    onDone(updated, null)
                } else {
                    addShortcut(ctx, latest ?: pwa)
                    onDone(latest ?: pwa, null)
                }
            }
        }
    }

    private fun downloadIcon(ctx: Context, id: String, url: String): File? {
        val dir = File(ctx.filesDir, "pwa").apply { mkdirs() }
        val out = File(dir, "$id.png")
        var target = URL(url)
        var conn: HttpURLConnection
        while (true) {
            conn = (target.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 12_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "Latch/${dev.latch.browser.BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                target = URL(target, conn.getHeaderField("Location") ?: return null)
                conn.disconnect(); continue
            }
            if (code != 200) return null
            break
        }
        return try {
            val all = conn.inputStream.use { it.readBytes() }
            val bytes = if (all.size > 4 * 1024 * 1024) all.copyOf(4 * 1024 * 1024) else all
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
            out
        } catch (_: Throwable) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun addShortcut(ctx: Context, pwa: Pwa) {
        val intent = Intent(ctx, PwaActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .putExtra(PwaActivity.EXTRA_ID, pwa.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val icon = pwa.iconFile?.takeIf { File(it).exists() }
            ?.let { runCatching { BitmapFactory.decodeFile(it) }.getOrNull() }
            ?.let { IconCompat.createWithBitmap(it) }
            ?: IconCompat.createWithResource(ctx, dev.latch.browser.R.mipmap.ic_launcher)
        val shortcut = ShortcutInfoCompat.Builder(ctx, pwa.id)
            .setShortLabel(pwa.shortName)
            .setLongLabel(pwa.name)
            .setIcon(icon)
            .setIntent(intent)
            .build()
        runCatching {
            if (ShortcutManagerCompat.isRequestPinShortcutSupported(ctx)) {
                ShortcutManagerCompat.requestPinShortcut(ctx, shortcut, null)
            } else {
                ShortcutManagerCompat.pushDynamicShortcut(ctx, shortcut)
            }
        }
    }

    fun uninstall(ctx: Context, pwa: Pwa) {
        installed.remove(pwa)
        save()
        pwa.iconFile?.let { runCatching { File(it).delete() } }
        runCatching { ShortcutManagerCompat.removeLongLivedShortcuts(ctx, listOf(pwa.id)) }
    }
}
