package com.jarvis.assistant.ai

import android.text.Html
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Live knowledge from the internet, for every model including the small one on the phone: web results, news, Wikipedia, weather and
 * the text of the top pages. The results are put in front of the model with the question, so it answers from what the internet says
 * right now instead of from what it memorised. Needs no account or key. Call from a background thread.
 */
object WebKnowledge {
    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).callTimeout(7, TimeUnit.SECONDS).build()
    }
    private val pool = Executors.newFixedThreadPool(4)
    private const val UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    class Hit(val title: String, val snippet: String, val url: String)

    // ---- deciding ----

    private val SMALL_TALK = Regex("""^(hi|hello|hey|thanks|thank you|good (morning|night|evening|afternoon)|ok|okay|nice|great|cool|bye|goodbye|you are|you're|i am|i'm|i feel|tell (me )?a joke|joke|sing|motivate)\b""")
    private val ARITHMETIC = Regex("""^[\d\s+\-*/x×÷().%^]+$|^(calculate|what is|what's) [\d\s+\-*/x×÷().%^]+$""")

    /** Whether a question should be answered with live internet knowledge. Nearly everything except small talk and sums should. */
    fun needsWeb(question: String): Boolean {
        val t = question.lowercase().trim().trimEnd('.', '?', '!')
        if (t.split(' ').size < 2) return false
        if (SMALL_TALK.containsMatchIn(t) && t.split(' ').size < 6) return false
        if (ARITHMETIC.matches(t)) return false
        return true
    }

    // ---- the one entry point ----

    /** A block of text for the model: today's date, and what the internet says about [question]. Null if nothing was found. */
    fun contextFor(question: String, maxChars: Int): String? {
        val t = question.lowercase()
        val jobs = ArrayList<Callable<String?>>()
        if (Regex("""\b(weather|temperature|rain|forecast|humid)\b""").containsMatchIn(t)) jobs += Callable { weather(question) }
        if (Regex("""\b(news|headlines?|latest|breaking|happened|happening|today's|update on)\b""").containsMatchIn(t)) jobs += Callable { news(question) }
        jobs += Callable { webResults(question) }
        val parts = runCatching { pool.invokeAll(jobs, 8, TimeUnit.SECONDS) }.getOrDefault(emptyList())
            .mapNotNull { f -> runCatching { if (f.isCancelled) null else f.get() }.getOrNull() }
            .filter { it.isNotBlank() }
        if (parts.isEmpty()) return null
        val today = SimpleDateFormat("EEEE d MMMM yyyy, h:mm a", Locale.ENGLISH).format(Date())
        return ("WEB RESULTS (fetched live just now; today is $today):\n" + parts.joinToString("\n\n")).take(maxChars)
    }

    /** Opens a web address (a smart-home webhook) and returns the HTTP status code, or null if it could not be reached. */
    fun ping(url: String): Int? = runCatching {
        client.newCall(Request.Builder().url(url).header("User-Agent", UA).build()).execute().use { it.code }
    }.getOrNull()

    /** For the phone agent's web_search tool: the same results, as plain text. */
    fun search(query: String): String = contextFor(query, 6000) ?: "The internet search returned nothing (maybe there is no connection)."

    // ---- sources ----

    private fun get(url: String, accept: String = "*/*"): String? = runCatching {
        client.newCall(Request.Builder().url(url).header("User-Agent", UA).header("Accept", accept).header("Accept-Language", "en-IN,en;q=0.9").build()).execute().use { r ->
            if (r.isSuccessful) r.body?.string() else null
        }
    }.getOrNull()

    private fun clean(html: String): String =
        Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY).toString().replace(Regex("\\s+"), " ").trim()

    private fun webResults(question: String): String? {
        var hits = parseDuckDuckGo(get("https://html.duckduckgo.com/html/?q=" + URLEncoder.encode(question, "UTF-8")).orEmpty())
        if (hits.isEmpty()) hits = parseBing(get("https://www.bing.com/search?setlang=en&q=" + URLEncoder.encode(question, "UTF-8")).orEmpty())
        val wiki = wikipedia(question)
        if (hits.isEmpty() && wiki == null) return null
        val out = StringBuilder()
        if (wiki != null) out.append("Wikipedia: ").append(wiki).append("\n")
        hits.take(5).forEachIndexed { i, h -> out.append("${i + 1}. ${h.title}: ${h.snippet} (${host(h.url)})\n") }
        // The text of the two best pages, fetched side by side, for details the snippets leave out.
        val pages = hits.take(2).map { h -> pool.submit(Callable { pageText(h.url) }) }
        pages.forEachIndexed { i, f ->
            val text = runCatching { f.get(5, TimeUnit.SECONDS) }.getOrNull()
            if (!text.isNullOrBlank()) out.append("\nPAGE ${i + 1} (${host(hits[i].url)}): ").append(text).append("\n")
        }
        return out.toString().trim()
    }

    fun parseDuckDuckGo(html: String): List<Hit> {
        val links = Regex("""<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).findAll(html).toList()
        val snippets = Regex("""<a[^>]*class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).findAll(html).toList()
        return links.mapIndexedNotNull { i, m ->
            val url = realUrl(m.groupValues[1]) ?: return@mapIndexedNotNull null
            Hit(clean(m.groupValues[2]), snippets.getOrNull(i)?.let { clean(it.groupValues[1]) }.orEmpty(), url)
        }.filter { it.title.isNotBlank() && !it.url.contains("duckduckgo.com/y.js") }
    }

    fun parseBing(html: String): List<Hit> =
        Regex("""<li class="b_algo"[^>]*>(.*?)</li>""", RegexOption.DOT_MATCHES_ALL).findAll(html).mapNotNull { m ->
            val block = m.groupValues[1]
            val a = Regex("""<h2[^>]*><a[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).find(block) ?: return@mapNotNull null
            val snippet = Regex("""<p[^>]*>(.*?)</p>""", RegexOption.DOT_MATCHES_ALL).find(block)?.let { clean(it.groupValues[1]) }.orEmpty()
            Hit(clean(a.groupValues[2]), snippet, a.groupValues[1])
        }.toList()

    private fun realUrl(href: String): String? {
        val h = href.replace("&amp;", "&")
        val uddg = Regex("""[?&]uddg=([^&]+)""").find(h)?.groupValues?.get(1)
        val url = if (uddg != null) runCatching { URLDecoder.decode(uddg, "UTF-8") }.getOrNull() else if (h.startsWith("//")) "https:$h" else h
        return url?.takeIf { it.startsWith("http") }
    }

    private fun host(url: String) = runCatching { java.net.URI(url).host?.removePrefix("www.") }.getOrNull() ?: url

    private fun pageText(url: String): String? {
        val html = get(url, "text/html") ?: return null
        val body = html.replace(Regex("(?is)<(script|style|noscript|svg|nav|footer|header)[^>]*>.*?</\\1>"), " ")
        val paragraphs = Regex("(?is)<p[^>]*>(.*?)</p>").findAll(body).map { clean(it.groupValues[1]) }.filter { it.length > 60 }.toList()
        return paragraphs.joinToString(" ").take(1400).ifBlank { null }
    }

    private fun wikipedia(question: String): String? {
        val q = question.replace(Regex("(?i)^(who|what|when|where|why|how)( is| was| are| were| did| does| do)?( the| a| an)? "), "").trim().trimEnd('?', '.')
        val search = get("https://en.wikipedia.org/w/api.php?action=query&list=search&format=json&srlimit=1&srsearch=" + URLEncoder.encode(q, "UTF-8")) ?: return null
        val title = Regex(""""title":"([^"]+)"""").find(search)?.groupValues?.get(1) ?: return null
        val summary = get("https://en.wikipedia.org/api/rest_v1/page/summary/" + URLEncoder.encode(title.replace(' ', '_'), "UTF-8")) ?: return null
        val extract = Regex(""""extract":"((?:[^"\\]|\\.)*)"""").find(summary)?.groupValues?.get(1) ?: return null
        return "$title: " + extract.replace("\\\"", "\"").replace("\\n", " ").replace(Regex("\\\\u([0-9a-fA-F]{4})")) { it.groupValues[1].toInt(16).toChar().toString() }.take(700)
    }

    private fun news(question: String): String? {
        val t = question.lowercase()
        val wanted = Regex("""\btop (\d{1,2})\b|\b(\d{1,2}) (?:news|headlines|stories|updates)\b""").find(t)
            ?.let { (it.groupValues[1].ifEmpty { it.groupValues[2] }).toIntOrNull() }?.coerceIn(3, 15) ?: 8
        val inTamil = Regex("""\bin tamil\b|\btamil news\b|தமிழ்""").containsMatchIn(t)
        val recent = Regex("""\b(today|latest|now|breaking|current|todays|today's|tonight|this morning)\b""").containsMatchIn(t)
        var topic = t.replace(Regex("""\b(top \d+|\d+ (news|headlines|stories|updates)|latest|news|headlines?|about|on|in tamil|in english|today|todays|today's|what's|whats|what is|the|tell me|give me|any|update|updates|breaking|happening|happened|now|current|please|in|for|of|from)\b"""), " ")
            .replace(Regex("\\s+"), " ").trim()
        topic = topic.replace("tamilnadu", "Tamil Nadu").replace("tamil nadu", "Tamil Nadu").replace("chennai", "Chennai").replace("india", "India")
        val edition = if (inTamil) "hl=ta&gl=IN&ceid=IN:ta" else "hl=en-IN&gl=IN&ceid=IN:en"
        fun fetch(query: String): List<String> {
            val url = if (query.isBlank()) "https://news.google.com/rss?$edition"
            else "https://news.google.com/rss/search?$edition&q=" + URLEncoder.encode(query, "UTF-8")
            return parseNews(get(url) ?: return emptyList())
        }
        var items = fetch(if (topic.length >= 3) topic + if (recent) " when:1d" else "" else "")
        if (items.size < 3 && topic.length >= 3) items = fetch(topic) // nothing in the last day: take the newest there is
        items = items.take(wanted)
        if (items.isEmpty()) return null
        return "NEWS${if (topic.length >= 3) " about $topic" else " (top stories in India)"}, newest first, ${items.size} items. When asked for a list, give each as a numbered one-line item with its source:\n" +
            items.mapIndexed { i, it -> "${i + 1}. $it" }.joinToString("\n")
    }

    fun parseNews(xml: String): List<String> =
        Regex("""<item>(.*?)</item>""", RegexOption.DOT_MATCHES_ALL).findAll(xml).mapNotNull { m ->
            val title = Regex("""<title>(.*?)</title>""", RegexOption.DOT_MATCHES_ALL).find(m.groupValues[1])?.groupValues?.get(1)?.let { clean(it.replace("<![CDATA[", "").replace("]]>", "")) }
            val date = Regex("""<pubDate>(.*?)</pubDate>""").find(m.groupValues[1])?.groupValues?.get(1)?.substringBefore(" +")?.substringBefore(" GMT")
            title?.let { if (date != null) "$it ($date)" else it }
        }.toList()

    private fun weather(question: String): String? {
        val city = Regex("""(?i)\b(?:in|at|for|of)\s+([a-z][a-z .'-]{2,30}?)(?:\s+(?:today|tomorrow|now|tonight|this|next|right)\b|[?.!]|$)""").find(question)?.groupValues?.get(1)?.trim()
        var lat: String?
        var lon: String?
        var place: String
        if (city != null) {
            val geo = get("https://geocoding-api.open-meteo.com/v1/search?count=1&name=" + URLEncoder.encode(city, "UTF-8")) ?: return null
            lat = Regex(""""latitude":(-?[\d.]+)""").find(geo)?.groupValues?.get(1)
            lon = Regex(""""longitude":(-?[\d.]+)""").find(geo)?.groupValues?.get(1)
            place = Regex(""""name":"([^"]+)"""").find(geo)?.groupValues?.get(1) ?: city
        } else {
            val ip = get("https://ipwho.is/") ?: return null
            lat = Regex(""""latitude":(-?[\d.]+)""").find(ip)?.groupValues?.get(1)
            lon = Regex(""""longitude":(-?[\d.]+)""").find(ip)?.groupValues?.get(1)
            place = Regex(""""city":"([^"]+)"""").find(ip)?.groupValues?.get(1) ?: "your area"
        }
        if (lat == null || lon == null) return null
        val f = get("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&timezone=auto&forecast_days=3" +
            "&current=temperature_2m,relative_humidity_2m,wind_speed_10m,weather_code" +
            "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max") ?: return null
        fun num(key: String, from: String = f) = Regex(""""$key":(-?[\d.]+)""").find(from)?.groupValues?.get(1)
        fun list(key: String) = Regex(""""$key":\[([^\]]*)]""").find(f)?.groupValues?.get(1)?.split(',').orEmpty()
        val code = num("weather_code")?.toDoubleOrNull()?.toInt()
        return "Weather in $place now: ${num("temperature_2m")}°C, ${weatherWords(code)}, humidity ${num("relative_humidity_2m")}%, wind ${num("wind_speed_10m")} km/h. " +
            "Next days (max/min °C, rain chance): " + list("temperature_2m_max").indices.joinToString("; ") { i ->
                "${list("temperature_2m_max").getOrNull(i)}/${list("temperature_2m_min").getOrNull(i)}, ${list("precipitation_probability_max").getOrNull(i)}%"
            }
    }

    private fun weatherWords(code: Int?) = when (code) {
        0 -> "clear sky"; 1, 2 -> "mostly clear"; 3 -> "overcast"; 45, 48 -> "fog"; in 51..57 -> "drizzle"; in 61..67 -> "rain"
        in 71..77 -> "snow"; in 80..82 -> "rain showers"; in 95..99 -> "thunderstorm"; else -> "unsettled"
    }
}
