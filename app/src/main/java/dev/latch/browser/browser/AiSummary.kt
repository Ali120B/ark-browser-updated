package dev.latch.browser.browser

import dev.latch.browser.data.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * AI page summaries through Pollinations (https://pollinations.ai): free, open source, no account or key.
 * Only used when the user turns it on, and never for private tabs.
 */
object AiSummary {
    data class Result(val tldr: String, val points: List<String>, val topics: List<String>, val model: String)

    private const val ENDPOINT = "https://text.pollinations.ai/openai"
    private const val MAX_CHARS = 14_000

    private val SYSTEM = """
        You summarize web pages for a mobile browser. Read the page and explain what it is actually about and why it matters.
        Rules:
        - Focus on the main point of the page, not on navigation, ads, cookie notices, comments or related links.
        - Be specific: keep the key names, numbers, dates and conclusions.
        - Write in the same language as the page.
        - Reply with JSON only, no code fences, in exactly this shape:
          {"tldr": "one or two sentences with the core point", "points": ["3 to 6 short key points"], "topics": ["2 to 5 short topics"]}
    """.trimIndent()

    suspend fun summarize(title: String, url: String, text: String): Result {
        val page = text.replace(Regex("\\n{3,}"), "\n\n").trim().take(MAX_CHARS)
        val (content, model) = chat(SYSTEM, "Title: $title\nURL: $url\n\n$page")
        return parse(content, model)
    }

    /** One cited answer from several pages ("Browse for me"). */
    suspend fun browse(query: String, pages: List<Pair<BrowseForMe.Source, String>>): Pair<String, String> {
        val system = """
            You are the research assistant inside a mobile browser. Answer the user's question using ONLY the numbered sources.
            Write one direct answer: two to four sentences first, then three to six short bullet points.
            End every claim with the source numbers that support it, like [1][3].
            If the sources disagree, say so. If they do not contain the answer, say that plainly instead of guessing.
            Write in the same language as the question. Plain text only: no markdown headings, no code fences.
        """.trimIndent()
        val sb = StringBuilder()
        pages.forEachIndexed { i, (src, text) ->
            val body = if (text.length > 3_500) {
                runCatching { Summarizer.summarize(text, maxBullets = 5).bullets.joinToString(" ") }
                    .getOrDefault(text.take(3_500))
            } else text
            sb.append("[").append(i + 1).append("] ").append(src.title).append(" — ").append(src.url).append('\n')
            sb.append(body.take(3_500)).append("\n\n")
        }
        return chat(system, "Question: $query\n\nSources:\n$sb")
    }

    /** One selectable AI backend. `kind` is the wire format, not the vendor. */
    data class Provider(val id: String, val name: String, val base: String, val defaultModel: String, val kind: String)

    val providers = listOf(
        Provider("openai", "OpenAI", "https://api.openai.com/v1/chat/completions", "gpt-4.1-mini", "openai"),
        Provider("google", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", "gemini-2.5-flash", "openai"),
        Provider("anthropic", "Anthropic", "https://api.anthropic.com/v1/messages", "claude-sonnet-4-5", "anthropic"),
        Provider("openrouter", "OpenRouter", "https://openrouter.ai/api/v1/chat/completions", "openai/gpt-4.1-mini", "openai"),
        Provider("custom", "Custom", "", "", "openai"),
    )

    fun provider(id: String): Provider = providers.firstOrNull { it.id == id } ?: providers[0]
    fun defaultModel(id: String): String = provider(id).defaultModel

    private suspend fun chat(system: String, user: String): Pair<String, String> = withContext(Dispatchers.IO) {
        if (!Prefs.aiCustomEnabled) return@withContext pollinations(system, user)
        val p = provider(Prefs.aiProvider)
        val key = Prefs.aiApiKey.trim()
        if (key.isBlank()) error("Add an API key in Settings › Summarize › AI provider")
        val model = Prefs.aiModel.trim().ifBlank { p.defaultModel }
        if (model.isBlank()) error("Add a model name for this provider")
        val base = if (p.id == "custom") Prefs.aiBaseUrl.trim() else p.base
        if (base.isBlank()) error("Add the provider's endpoint URL")
        if (p.kind == "anthropic") anthropic(base, key, model, system, user)
        else openAiCompatible(base, key, model, system, user, p.id)
    }

    private fun openAiCompatible(base: String, key: String, model: String, system: String, user: String, id: String): Pair<String, String> {
        val url = if (base.endsWith("/chat/completions") || base.contains("/chat/completions?")) base
        else base.trimEnd('/') + "/chat/completions"
        val body = JSONObject()
            .put("model", model)
            .put("temperature", 0.2)
            .put(
                "messages", JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", user)),
            )
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 90_000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer $key")
            setRequestProperty("User-Agent", "Latch/${dev.latch.browser.BuildConfig.VERSION_NAME}")
            if (id == "openrouter") {
                setRequestProperty("HTTP-Referer", "https://github.com/Ali120B/ark-browser-updated")
                setRequestProperty("X-Title", "Latch")
            }
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val detail = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull()
                    ?.replace(Regex("\\s+"), " ")?.take(180)
                error("AI provider error (HTTP $code)" + if (detail.isNullOrBlank()) "" else ": $detail")
            }
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val message = json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            val content = when (val c = message?.opt("content")) {
                is String -> c
                is JSONArray -> (0 until c.length()).joinToString("") { i ->
                    c.optJSONObject(i)?.optString("text").orEmpty()
                }
                else -> ""
            }
            if (content.isBlank()) error("The AI provider returned an empty answer")
            return content to json.optString("model", model)
        } finally {
            conn.disconnect()
        }
    }

    private fun anthropic(base: String, key: String, model: String, system: String, user: String): Pair<String, String> {
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 4_096)
            .put("system", system)
            .put(
                "messages", JSONArray()
                    .put(JSONObject().put("role", "user").put("content", user)),
            )
        val conn = (URL(base).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 90_000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-api-key", key)
            setRequestProperty("anthropic-version", "2023-06-01")
            setRequestProperty("User-Agent", "Latch/${dev.latch.browser.BuildConfig.VERSION_NAME}")
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val detail = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull()
                    ?.replace(Regex("\\s+"), " ")?.take(180)
                error("Anthropic error (HTTP $code)" + if (detail.isNullOrBlank()) "" else ": $detail")
            }
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val content = json.optJSONArray("content")?.let { a ->
                (0 until a.length()).joinToString("") { i -> a.optJSONObject(i)?.optString("text").orEmpty() }
            }.orEmpty()
            if (content.isBlank()) error("Anthropic returned an empty answer")
            return content to json.optString("model", model)
        } finally {
            conn.disconnect()
        }
    }

    private fun pollinations(system: String, user: String): Pair<String, String> {
        val body = JSONObject()
            .put("model", "openai")
            .put("referrer", "latch-browser")
            .put("private", true)
            .put(
                "messages", JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", user)),
            )
        val conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 60_000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("User-Agent", "Latch/${dev.latch.browser.BuildConfig.VERSION_NAME}")
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (conn.responseCode == 429) error("The free AI service is busy — try again in a few seconds")
            if (conn.responseCode != 200) error("AI service error (HTTP ${conn.responseCode})")
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val msg = json.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            return msg.optString("content") to json.optString("model", "AI")
        } finally {
            conn.disconnect()
        }
    }

    /** Reads the model's JSON; falls back to treating "-" lines as points if it didn't follow the format. */
    internal fun parse(content: String, model: String): Result {
        val raw = content.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val start = raw.indexOf('{'); val end = raw.lastIndexOf('}')
        if (start >= 0 && end > start) runCatching {
            val o = JSONObject(raw.substring(start, end + 1))
            fun list(k: String) = o.optJSONArray(k)?.let { a ->
                (0 until a.length()).map { a.optString(it).trim().replace(Regex("^(\\d+[.)]|[-•*])\\s*"), "") }.filter { it.isNotBlank() }
            } ?: emptyList()
            val r = Result(o.optString("tldr").trim(), list("points"), list("topics").take(5), model)
            if (r.tldr.isNotBlank() || r.points.isNotEmpty()) return r
        }
        val lines = raw.lines().map { it.trim() }.filter { it.isNotBlank() }
        val points = lines.filter { it.startsWith("-") || it.startsWith("•") || it.startsWith("*") }.map { it.trimStart('-', '•', '*', ' ') }
        val tldr = lines.firstOrNull { !(it.startsWith("-") || it.startsWith("•") || it.startsWith("*")) } ?: ""
        if (tldr.isBlank() && points.isEmpty()) error("The AI didn't return a summary")
        return Result(tldr, points, emptyList(), model)
    }
}
