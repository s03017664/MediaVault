package com.npl.mediavault

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class DownloadRecord(
    val id: String,
    val platform: String,
    val fileName: String,
    val filePath: String,
    val sourceUrl: String,
    val normalizedUrl: String = "",
    val quality: String,
    val timestamp: String,
    val timestampMillis: Long = System.currentTimeMillis(),
    val fileSizeText: String = "",
    val isSuccess: Boolean = true,
    val errorMessage: String = ""
)

object HistoryRepository {
    private const val HISTORY_FILE = "mediavault_history.json"
    private const val LEDGER_FILE = "mediavault_downloaded_ledger.json"
    private const val COOKIES_FILE = "user_cookies.txt"
    private const val PREFS_NAME = "mediavault_prefs"

    fun normalizeUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        return try {
            val uri = Uri.parse(trimmed)
            val host = (uri.host ?: "").lowercase().removePrefix("www.").removePrefix("m.")
            val path = (uri.path ?: "").trimEnd('/')
            when {
                "youtube.com" in host && path == "/watch" -> {
                    val v = uri.getQueryParameter("v")
                    if (!v.isNullOrBlank()) "youtube.com/watch?v=$v" else "$host$path"
                }
                "youtu.be" in host -> {
                    val vid = path.removePrefix("/")
                    if (vid.isNotBlank()) "youtube.com/watch?v=$vid" else "$host$path"
                }
                "youtube.com" in host && path.startsWith("/shorts/") -> {
                    val vid = path.removePrefix("/shorts/").substringBefore("/")
                    "youtube.com/watch?v=$vid"
                }
                "instagram.com" in host -> {
                    val unifiedPath = path.replace("/reels/", "/reel/")
                    "$host$unifiedPath"
                }
                "threads.com" in host || "threads.net" in host -> {
                    "threads.net$path"
                }
                else -> "$host$path"
            }
        } catch (_: Exception) {
            trimmed.substringBefore("?").lowercase()
        }
    }

    fun isAutoDetectClipboard(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean("auto_detect_clipboard", true)

    fun setAutoDetectClipboard(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean("auto_detect_clipboard", enabled).apply()
    }

    fun isWifiOnly(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean("wifi_only", false)

    fun setWifiOnly(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean("wifi_only", enabled).apply()
    }

    fun isDownloadSubtitles(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean("download_subtitles", false)

    fun setDownloadSubtitles(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean("download_subtitles", enabled).apply()
    }

    fun getCustomFolderName(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString("custom_folder_name", "MediaVault") ?: "MediaVault"

    fun setCustomFolderName(context: Context, name: String) {
        val clean = name.trim().replace(Regex("""[\/:*?"<>|]"""), "").ifBlank { "MediaVault" }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString("custom_folder_name", clean).apply()
    }

    fun saveCookiesContent(context: Context, content: String) {
        File(context.filesDir, COOKIES_FILE).writeText(content)
    }

    /**
     * 將 Cookies 轉成 HTTP Cookie Header 字串，供 HttpURLConnection / Jsoup 請求 DMM 或需登入網頁時附帶
     */
    fun getCookieHeaderString(context: Context): String? {
        val f = getCookiesFileIfExists(context) ?: return null
        return runCatching {
            val pairs = mutableListOf<String>()
            f.readLines().forEach { line ->
                val t = line.trim()
                if (t.isEmpty() || t.startsWith("#")) return@forEach
                val cols = t.split("	")
                if (cols.size >= 7) {
                    val name = cols[5].trim()
                    val value = cols[6].trim()
                    if (name.isNotEmpty()) pairs.add("$name=$value")
                }
            }
            if (pairs.isEmpty()) null else pairs.joinToString("; ")
        }.getOrNull()
    }

    fun getCookiesFileIfExists(context: Context): File? {
        val f = File(context.filesDir, COOKIES_FILE)
        return if (f.exists() && f.length() > 10) f else null
    }

    fun clearCookies(context: Context) {
        val f = File(context.filesDir, COOKIES_FILE)
        if (f.exists()) f.delete()
    }

    fun loadDownloadedLedger(context: Context): Map<String, JSONObject> {
        val file = File(context.filesDir, LEDGER_FILE)
        if (!file.exists()) return emptyMap()
        return try {
            val root = JSONObject(file.readText())
            val map = mutableMapOf<String, JSONObject>()
            root.keys().forEach { key -> map[key] = root.getJSONObject(key) }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun recordUrlAsDownloaded(context: Context, rawUrl: String, platform: String, fileName: String, timestamp: String) {
        val norm = normalizeUrl(rawUrl)
        val file = File(context.filesDir, LEDGER_FILE)
        val root = try {
            if (file.exists()) JSONObject(file.readText()) else JSONObject()
        } catch (_: Exception) {
            JSONObject()
        }
        root.put(norm, JSONObject().apply {
            put("rawUrl", rawUrl)
            put("platform", platform)
            put("fileName", fileName)
            put("timestamp", timestamp)
        })
        file.writeText(root.toString(2))
    }

    fun findPreviousDownload(context: Context, rawUrl: String): JSONObject? {
        val norm = normalizeUrl(rawUrl)
        return loadDownloadedLedger(context)[norm]
    }

    fun loadHistory(context: Context): List<DownloadRecord> {
        val file = File(context.filesDir, HISTORY_FILE)
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                DownloadRecord(
                    id = obj.optString("id"),
                    platform = obj.optString("platform"),
                    fileName = obj.optString("fileName"),
                    filePath = obj.optString("filePath"),
                    sourceUrl = obj.optString("sourceUrl"),
                    normalizedUrl = obj.optString("normalizedUrl", normalizeUrl(obj.optString("sourceUrl"))),
                    quality = obj.optString("quality"),
                    timestamp = obj.optString("timestamp"),
                    timestampMillis = obj.optLong("timestampMillis", System.currentTimeMillis()),
                    fileSizeText = obj.optString("fileSizeText", ""),
                    isSuccess = obj.optBoolean("isSuccess", true),
                    errorMessage = obj.optString("errorMessage", "")
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveHistory(context: Context, list: List<DownloadRecord>) {
        val arr = JSONArray()
        list.forEach { r ->
            arr.put(JSONObject().apply {
                put("id", r.id)
                put("platform", r.platform)
                put("fileName", r.fileName)
                put("filePath", r.filePath)
                put("sourceUrl", r.sourceUrl)
                put("normalizedUrl", r.normalizedUrl.ifBlank { normalizeUrl(r.sourceUrl) })
                put("quality", r.quality)
                put("timestamp", r.timestamp)
                put("timestampMillis", r.timestampMillis)
                put("fileSizeText", r.fileSizeText)
                put("isSuccess", r.isSuccess)
                put("errorMessage", r.errorMessage)
            })
        }
        File(context.filesDir, HISTORY_FILE).writeText(arr.toString(2))
    }

    fun cleanupOlderThan30Days(context: Context): Int {
        val thirtyDaysMs = 30L * 24 * 60 * 60 * 1000
        val cutoff = System.currentTimeMillis() - thirtyDaysMs
        val current = loadHistory(context)
        var deletedFiles = 0
        current.forEach { rec ->
            if (rec.timestampMillis < cutoff && rec.filePath.isNotBlank()) {
                val f = File(rec.filePath)
                if (f.exists() && f.isFile && f.delete()) {
                    deletedFiles++
                }
            }
        }
        return deletedFiles
    }

    fun exportFullBackupJson(context: Context, list: List<DownloadRecord>): String {
        val wrapper = JSONObject()
        val arr = JSONArray()
        list.forEach { r ->
            arr.put(JSONObject().apply {
                put("id", r.id)
                put("platform", r.platform)
                put("fileName", r.fileName)
                put("filePath", r.filePath)
                put("sourceUrl", r.sourceUrl)
                put("normalizedUrl", r.normalizedUrl)
                put("quality", r.quality)
                put("timestamp", r.timestamp)
                put("timestampMillis", r.timestampMillis)
                put("fileSizeText", r.fileSizeText)
                put("isSuccess", r.isSuccess)
                put("errorMessage", r.errorMessage)
            })
        }
        wrapper.put("history", arr)
        val ledgerFile = File(context.filesDir, LEDGER_FILE)
        wrapper.put("ledger", if (ledgerFile.exists()) JSONObject(ledgerFile.readText()) else JSONObject())
        return wrapper.toString(2)
    }

    fun importFullBackupJson(context: Context, jsonStr: String): List<DownloadRecord> {
        val trimmed = jsonStr.trim()
        val arr = if (trimmed.startsWith("{")) {
            val root = JSONObject(trimmed)
            if (root.has("ledger")) {
                val incomingLedger = root.getJSONObject("ledger")
                val ledgerFile = File(context.filesDir, LEDGER_FILE)
                val currentLedger = if (ledgerFile.exists()) JSONObject(ledgerFile.readText()) else JSONObject()
                incomingLedger.keys().forEach { k ->
                    if (!currentLedger.has(k)) currentLedger.put(k, incomingLedger.getJSONObject(k))
                }
                ledgerFile.writeText(currentLedger.toString(2))
            }
            root.getJSONArray("history")
        } else {
            JSONArray(trimmed)
        }

        return (0 until arr.length()).map { i ->
            val obj = arr.getJSONObject(i)
            val srcUrl = obj.getString("sourceUrl")
            val record = DownloadRecord(
                id = obj.getString("id"),
                platform = obj.getString("platform"),
                fileName = obj.getString("fileName"),
                filePath = obj.getString("filePath"),
                sourceUrl = srcUrl,
                normalizedUrl = obj.optString("normalizedUrl", normalizeUrl(srcUrl)),
                quality = obj.optString("quality", "最高原畫質 (預設)"),
                timestamp = obj.optString("timestamp", ""),
                timestampMillis = obj.optLong("timestampMillis", System.currentTimeMillis()),
                fileSizeText = obj.optString("fileSizeText", ""),
                isSuccess = obj.optBoolean("isSuccess", true),
                errorMessage = obj.optString("errorMessage", "")
            )
            if (record.isSuccess && srcUrl.isNotBlank()) {
                recordUrlAsDownloaded(context, srcUrl, record.platform, record.fileName, record.timestamp)
            }
            record
        }
    }
}
