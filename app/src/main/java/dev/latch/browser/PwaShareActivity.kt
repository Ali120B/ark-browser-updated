package dev.latch.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import dev.latch.browser.browser.Pwa
import dev.latch.browser.browser.PwaShareTarget
import dev.latch.browser.browser.Pwas

/**
 * Android's share sheet entry for installed web apps. A manifest that declares a share_target can
 * receive shared text or links here, either as a GET URL or as the POST form the manifest asks for.
 * With one matching app there is no extra tap; with several, a small chooser appears first.
 */
class PwaShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Pwas.init(this)
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
            ?: intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            ?: intent.dataString
            ?: ""
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: ""
        val targets = Pwas.shareTargets()
        when {
            targets.isEmpty() -> { forwardToBrowser(text); return }
            targets.size == 1 -> { deliver(targets[0], subject, text); return }
            else -> AlertDialog.Builder(this)
                .setTitle("Share with")
                .setItems(targets.map { it.name }.toTypedArray()) { _, which ->
                    deliver(targets[which], subject, text)
                }
                .setOnCancelListener { finish() }
                .show()
        }
    }

    private fun deliver(pwa: Pwa, subject: String, text: String) {
        val target = pwa.shareTarget ?: run { forwardToBrowser(text); return }
        val isUrl = runCatching { Uri.parse(text).scheme in setOf("http", "https") }.getOrDefault(false)
        when (target.method) {
            "POST" -> Pwas.launch(this, pwa, formHtml = form(target, subject, text, if (isUrl) text else ""))
            else -> Pwas.launch(this, pwa, url = getUrl(target, subject, text, if (isUrl) text else ""))
        }
        finish()
    }

    private fun getUrl(t: PwaShareTarget, subject: String, text: String, url: String): String {
        val b = Uri.parse(t.action).buildUpon()
        t.params.forEach { (kind, field) ->
            val value = when (kind) {
                "title" -> subject
                "text" -> text
                "url" -> url
                else -> ""
            }
            if (value.isNotBlank()) b.appendQueryParameter(field, value)
        }
        return b.build().toString()
    }

    private fun form(t: PwaShareTarget, subject: String, text: String, url: String): String {
        val fields = t.params.entries.joinToString("") { (kind, field) ->
            val value = when (kind) {
                "title" -> subject
                "text" -> text
                "url" -> url
                else -> ""
            }
            """<input type="hidden" name="${escape(field)}" value="${escape(value)}">"""
        }
        return """<!doctype html><meta charset="utf-8"><title>Sharing…</title>
<body style="font:16px system-ui;padding:24px">Sharing with ${escape("Latch")}…
<form id="s" method="POST" enctype="${escape(t.enctype)}" action="${escape(t.action)}">$fields</form>
<script>document.getElementById('s').submit()</script></body>"""
    }

    private fun escape(s: String): String = s
        .replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")

    private fun forwardToBrowser(text: String) {
        val i = Intent(this, MainActivity::class.java)
            .setAction(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, text)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        runCatching { startActivity(i) }
        finish()
    }
}
