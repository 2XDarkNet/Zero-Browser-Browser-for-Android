package com.zero.browser.translate

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicReference

object PageTranslator {

    data class LanguageItem(val code: String, val name: String, val nativeName: String)

    data class TextNodeItem(val id: Int, val text: String)

    data class BatchResult(
        val items: List<Pair<Int, String>>,
        val detectedSourceCode: String?
    )

    val SUPPORTED_LANGUAGES: List<LanguageItem> = listOf(
        LanguageItem("en", "English", "English"),
        LanguageItem("ta", "Tamil", "தமிழ்"),
        LanguageItem("hi", "Hindi", "हिन्दी"),
        LanguageItem("ml", "Malayalam", "മലയാളം"),
        LanguageItem("te", "Telugu", "తెలుగు"),
        LanguageItem("kn", "Kannada", "ಕನ್ನಡ"),
        LanguageItem("bn", "Bengali", "বাংলা"),
        LanguageItem("mr", "Marathi", "मराठी"),
        LanguageItem("gu", "Gujarati", "ગુજરાતી"),
        LanguageItem("pa", "Punjabi", "ਪੰਜਾਬੀ"),
        LanguageItem("ur", "Urdu", "اردو"),
        LanguageItem("ar", "Arabic", "العربية"),
        LanguageItem("zh-CN", "Chinese (Simplified)", "简体中文"),
        LanguageItem("zh-TW", "Chinese (Traditional)", "繁體中文"),
        LanguageItem("ja", "Japanese", "日本語"),
        LanguageItem("ko", "Korean", "한국어"),
        LanguageItem("es", "Spanish", "Español"),
        LanguageItem("fr", "French", "Français"),
        LanguageItem("de", "German", "Deutsch"),
        LanguageItem("pt", "Portuguese", "Português"),
        LanguageItem("ru", "Russian", "Русский"),
        LanguageItem("it", "Italian", "Italiano"),
        LanguageItem("tr", "Turkish", "Türkçe"),
        LanguageItem("id", "Indonesian", "Bahasa Indonesia"),
        LanguageItem("ms", "Malay", "Bahasa Melayu"),
        LanguageItem("vi", "Vietnamese", "Tiếng Việt"),
        LanguageItem("th", "Thai", "ไทย"),
        LanguageItem("nl", "Dutch", "Nederlands"),
        LanguageItem("pl", "Polish", "Polski"),
        LanguageItem("uk", "Ukrainian", "Українська"),
        LanguageItem("sv", "Swedish", "Svenska"),
        LanguageItem("fi", "Finnish", "Suomi"),
        LanguageItem("el", "Greek", "Ελληνικά"),
        LanguageItem("he", "Hebrew", "עברית"),
        LanguageItem("fa", "Persian", "فارسی"),
        LanguageItem("fil", "Filipino", "Filipino")
    )

    fun getLanguageDisplayName(code: String?): String {
        if (code.isNullOrBlank()) return "Detected Language"
        val clean = code.trim()
        SUPPORTED_LANGUAGES.firstOrNull { it.code.equals(clean, ignoreCase = true) }?.let {
            return it.name
        }
        val primary = clean.substringBefore('-').substringBefore('_')
        SUPPORTED_LANGUAGES.firstOrNull {
            it.code.substringBefore('-').equals(primary, ignoreCase = true)
        }?.let {
            return it.name
        }
        return "Detected Language"
    }

    /**
     * Translates extracted DOM text nodes in smart parallel batches and streams each batch
     * back via [onBatchTranslated] for near-instant progressive page updates.
     */
    suspend fun translateNodesProgressive(
        nodes: List<TextNodeItem>,
        targetLang: String,
        onBatchTranslated: suspend (BatchResult) -> Unit
    ): String? = withContext(Dispatchers.IO) {
        if (nodes.isEmpty()) return@withContext null

        val batches = buildBatches(nodes, maxChars = 1500, maxItems = 35)
        val detectedRef = AtomicReference<String?>(null)
        val semaphore = Semaphore(3)

        coroutineScope {
            batches.map { batch ->
                async {
                    semaphore.withPermit {
                        val (translatedTexts, detected) = translateBatchReliable(batch.map { it.text }, targetLang)
                        if (!detected.isNullOrBlank() && detectedRef.get() == null) {
                            detectedRef.compareAndSet(null, detected)
                        }
                        if (translatedTexts.size == batch.size) {
                            val pairs = batch.indices.map { idx -> batch[idx].id to translatedTexts[idx] }
                            onBatchTranslated(BatchResult(pairs, detected ?: detectedRef.get()))
                        }
                    }
                }
            }.awaitAll()
        }
        detectedRef.get()
    }

    private fun buildBatches(
        nodes: List<TextNodeItem>,
        maxChars: Int,
        maxItems: Int
    ): List<List<TextNodeItem>> {
        val out = ArrayList<List<TextNodeItem>>()
        var current = ArrayList<TextNodeItem>()
        var charCount = 0
        for (item in nodes) {
            val len = item.text.length + 1
            if (current.isNotEmpty() && (charCount + len > maxChars || current.size >= maxItems)) {
                out.add(current)
                current = ArrayList()
                charCount = 0
            }
            current.add(item)
            charCount += len
        }
        if (current.isNotEmpty()) out.add(current)
        return out
    }

    private fun translateBatchReliable(texts: List<String>, targetLang: String): Pair<List<String>, String?> {
        if (texts.isEmpty()) return emptyList<String>() to null
        val normalized = texts.map { it.replace('\r', ' ').replace('\n', ' ').trim() }
        val joined = normalized.joinToString("\n")
        val (fullTranslated, detected) = callGoogleTranslateSingle(joined, targetLang)
        if (fullTranslated != null) {
            val split = fullTranslated.split("\n")
            if (split.size == texts.size) {
                return split to detected
            }
        }
        // Alignment fallback: split into smaller halves so 1-to-1 DOM mapping never corrupts
        if (texts.size > 1) {
            val mid = texts.size / 2
            val left = translateBatchReliable(texts.subList(0, mid), targetLang)
            val right = translateBatchReliable(texts.subList(mid, texts.size), targetLang)
            return (left.first + right.first) to (left.second ?: right.second ?: detected)
        }
        // Single item fallback
        val single = fullTranslated ?: texts[0]
        return listOf(single) to detected
    }

    private fun callGoogleTranslateSingle(text: String, targetLang: String): Pair<String?, String?> {
        var conn: HttpURLConnection? = null
        return try {
            val encodedLang = URLEncoder.encode(targetLang, "UTF-8")
            val endpoint = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$encodedLang&dt=t"
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 9000
                readTimeout = 12000
                doOutput = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
            }
            val body = "q=" + URLEncoder.encode(text, "UTF-8")
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(body)
                writer.flush()
            }
            if (conn.responseCode !in 200..299) {
                return null to null
            }
            val raw = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val root = JSONArray(raw)
            val segments = root.optJSONArray(0) ?: return null to null
            val sb = StringBuilder()
            for (i in 0 until segments.length()) {
                val seg = segments.optJSONArray(i) ?: continue
                val piece = seg.optString(0, "")
                if (piece.isNotEmpty()) sb.append(piece)
            }
            val detected = root.optString(2, "").takeIf { it.isNotBlank() && it != "null" }
            sb.toString() to detected
        } catch (_: Exception) {
            null to null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }
}
