package com.npl.mediavault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Environment
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class QualityOption(val label: String, val formatSelector: String) {
    MAX("最高原畫質 (預設)", "bestvideo+bestaudio/best"),
    FHD_1080("1080p FHD", "bestvideo[height<=1080]+bestaudio/best[height<=1080]/best"),
    HD_720("720p 省流", "bestvideo[height<=720]+bestaudio/best[height<=720]/best"),
    AUDIO_MP3("純音訊 MP3", "bestaudio/best")
}

data class DuplicateCheckResult(
    val newUrls: List<String>,
    val duplicateItems: List<Triple<String, String, String>>
)

data class ScannedImageCandidate(
    val id: String,
    val imageUrl: String,
    val title: String,
    val sourcePageUrl: String,
    val alreadyDownloaded: Boolean = false
)

enum class QueueItemStatus(val label: String) {
    PENDING("排隊中"),
    DOWNLOADING("下載中"),
    DONE("已完成"),
    FAILED("失敗")
}

data class QueueTaskItem(
    val url: String,
    val platform: String,
    val status: QueueItemStatus,
    val progress: Float = 0f,
    val detail: String = ""
)

object DownloadEngine {
    private var isInitialized = false

    suspend fun initEngine(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            if (!isInitialized) {
                YoutubeDL.getInstance().init(context.applicationContext)
                FFmpeg.getInstance().init(context.applicationContext)
                isInitialized = true
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun updateEngine(context: Context): String = withContext(Dispatchers.IO) {
        try {
            initEngine(context)
            val status = YoutubeDL.getInstance().updateYoutubeDL(context.applicationContext)
            "解析引擎更新狀態：${status?.name ?: "已是最新版本"}"
        } catch (e: Exception) {
            "更新失敗：${e.message}"
        }
    }

    fun isConnectedToWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    fun detectPlatform(url: String): String {
        val u = url.lowercase()
        return when {
            "threads.net" in u || "threads.com" in u -> "Threads"
            "tiktok.com" in u -> "TikTok"
            "mixch.tv" in u -> "MixChannel"
            "instagram.com" in u -> "Instagram"
            "facebook.com" in u || "fb.watch" in u || "fb.com" in u -> "Facebook"
            "youtube.com" in u || "youtu.be" in u -> "YouTube"
            "dmm.com" in u || "dmm.co.jp" in u -> "DMM"
            "x.com" in u || "twitter.com" in u -> "X (Twitter)"
            "xiaohongshu.com" in u || "xhslink.com" in u -> "小紅書"
            "bilibili.com" in u || "b23.tv" in u -> "Bilibili"
            "reddit.com" in u || "redd.it" in u -> "Reddit"
            "twitch.tv" in u -> "Twitch"
            "vimeo.com" in u -> "Vimeo"
            else -> "WebAlbum"
        }
    }

    fun isSupportedMediaUrl(text: String): Boolean = extractUrls(text).isNotEmpty()

    /**
     * 將 Threads (/share/)、Facebook (/share/、fb.watch) 等分享短網址解析為標準貼文／影片網址，方便 yt-dlp 辨識
     */
    suspend fun resolveShareShortUrl(context: Context, rawUrl: String): String = withContext(Dispatchers.IO) {
        val lower = rawUrl.lowercase()
        val isShortShare = (
            "threads.net/share/" in lower ||
            "threads.com/share/" in lower ||
            "facebook.com/share/" in lower ||
            "fb.watch/" in lower ||
            "vm.tiktok.com/" in lower ||
            "vt.tiktok.com/" in lower ||
            "xhslink.com/" in lower
        )
        if (!isShortShare) return@withContext rawUrl

        val cookieHeader = HistoryRepository.getCookieHeaderString(context)
        runCatching {
            var current = rawUrl
            var finalHtml = ""
            // 最多手動追蹤 6 層 HTTP 301/302/307/308 跳轉，避免跨網域或帶 Cookie 時系統自動跳轉中斷
            for (hop in 0 until 6) {
                val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 9000
                    readTimeout = 11000
                    instanceFollowRedirects = false
                    setRequestProperty(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 15; Pixel 9 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
                    )
                    setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    setRequestProperty("Accept-Language", "zh-HK,zh-TW;q=0.9,en-US;q=0.8,en;q=0.7")
                    if (!cookieHeader.isNullOrBlank()) {
                        setRequestProperty("Cookie", cookieHeader)
                    }
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location").orEmpty()
                    if (loc.isBlank()) break
                    current = if (loc.startsWith("http")) loc else URL(URL(current), loc).toString()
                    continue
                }
                finalHtml = runCatching {
                    conn.inputStream.bufferedReader().use { it.readText() }
                }.getOrDefault("")
                break
            }

            val currentLower = current.lowercase()
            if (current.startsWith("http") &&
                "/share/" !in currentLower &&
                "fb.watch/" !in currentLower &&
                "vm.tiktok.com/" !in currentLower &&
                "vt.tiktok.com/" !in currentLower
            ) {
                return@runCatching current
            }

            if (finalHtml.isNotBlank()) {
                val doc = Jsoup.parse(finalHtml, current)
                val canonical = doc.select("link[rel=canonical], meta[property=og:url]")
                    .mapNotNull { it.attr("href").ifBlank { it.attr("content") }.takeIf { u -> u.isNotBlank() } }
                    .firstOrNull { u ->
                        val ul = u.lowercase()
                        "/post/" in ul || "/reel/" in ul || "/videos/" in ul || "/watch" in ul || "/posts/" in ul || "/permalink.php" in ul
                    }
                if (!canonical.isNullOrBlank()) {
                    return@runCatching if (canonical.startsWith("http")) canonical else URL(URL(current), canonical).toString()
                }

                // Threads 標準貼文正則
                val threadsMatch = Regex("""https?://(?:www\.)?threads\.(?:net|com)/@[^/"'\s<>]+/post/[^/"'\s<>?#]+""").find(finalHtml)
                if (threadsMatch != null) return@runCatching threadsMatch.value

                // Facebook 標準影片/貼文正則
                val fbMatch = Regex("""https?://(?:www\.|m\.)?facebook\.com/(?:reel/[^/"'\s<>?#]+|watch/?\?v=\d+|[^/"'\s<>]+/(?:videos|posts)/[^/"'\s<>?#]+|permalink\.php\?[^"'\s<>]+)""").find(finalHtml)
                if (fbMatch != null) return@runCatching fbMatch.value
            }
            if (current.startsWith("http")) current else rawUrl
        }.getOrDefault(rawUrl)
    }

    fun extractUrls(rawText: String): List<String> {
        val regex = Regex("""https?://[^\s一-龥"'<>]+""")
        return regex.findAll(rawText).map { it.value.trimEnd('.', ',', ')', ']') }.distinct().toList()
    }

    fun checkDuplicates(context: Context, rawInput: String): DuplicateCheckResult {
        val urls = extractUrls(rawInput)
        val newUrls = mutableListOf<String>()
        val duplicates = mutableListOf<Triple<String, String, String>>()

        urls.forEach { url ->
            val prev = HistoryRepository.findPreviousDownload(context, url)
            if (prev != null) {
                duplicates.add(
                    Triple(
                        url,
                        prev.optString("fileName", "未知檔名"),
                        prev.optString("timestamp", "較早時間")
                    )
                )
            } else {
                newUrls.add(url)
            }
        }
        return DuplicateCheckResult(newUrls, duplicates)
    }

    private fun formatFileSize(bytes: Long): String {
        if (bytes <= 0) return ""
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) String.format(Locale.getDefault(), "%.1f MB", mb)
        else String.format(Locale.getDefault(), "%.0f KB", bytes / 1024.0)
    }

    suspend fun scanImagesFromWebPage(context: Context, rawInput: String): Result<List<ScannedImageCandidate>> = withContext(Dispatchers.IO) {
        try {
            val urls = extractUrls(rawInput)
            if (urls.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("請先貼上有效網址"))
            }

            val cookieHeader = HistoryRepository.getCookieHeaderString(context)
            val found = linkedMapOf<String, ScannedImageCandidate>()

            urls.forEach { pageUrl ->
                val cleanLower = pageUrl.substringBefore("?").lowercase()
                if (cleanLower.endsWith(".jpg") || cleanLower.endsWith(".jpeg") || cleanLower.endsWith(".png") || cleanLower.endsWith(".webp")) {
                    val isDup = HistoryRepository.findPreviousDownload(context, pageUrl) != null
                    found[pageUrl] = ScannedImageCandidate(
                        id = pageUrl,
                        imageUrl = pageUrl,
                        title = pageUrl.substringAfterLast("/").substringBefore("?").ifBlank { "圖片" },
                        sourcePageUrl = pageUrl,
                        alreadyDownloaded = isDup
                    )
                    return@forEach
                }

                val conn = Jsoup.connect(pageUrl)
                    .userAgent("Mozilla/5.0 (Linux; Android 15; Pixel 9 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
                    .referrer(pageUrl)
                    .timeout(12000)
                    .followRedirects(true)
                if (!cookieHeader.isNullOrBlank()) {
                    conn.header("Cookie", cookieHeader)
                }
                val doc = conn.get()

                doc.select("meta[property=og:image], meta[name=twitter:image]").forEach { meta ->
                    val absUrl = meta.absUrl("content").ifBlank { meta.attr("content") }
                    if (absUrl.startsWith("http") && !isNoiseIconUrl(absUrl)) {
                        val isDup = HistoryRepository.findPreviousDownload(context, absUrl) != null
                        found.putIfAbsent(
                            absUrl,
                            ScannedImageCandidate(
                                id = absUrl,
                                imageUrl = absUrl,
                                title = "精選原圖_${found.size + 1}",
                                sourcePageUrl = pageUrl,
                                alreadyDownloaded = isDup
                            )
                        )
                    }
                }

                doc.select("img").forEach { img ->
                    val parentHref = img.parent()?.absUrl("href").orEmpty()
                    val bestFromSrcset = img.attr("srcset")
                        .split(",")
                        .mapNotNull { entry ->
                            val parts = entry.trim().split(Regex("""\s+"""))
                            val candidate = parts.firstOrNull().orEmpty()
                            if (candidate.startsWith("http")) candidate else null
                        }
                        .lastOrNull()

                    val candidates = listOf(
                        parentHref.takeIf { it.substringBefore("?").lowercase().matches(Regex(""".*\.(jpg|jpeg|png|webp)$""")) },
                        img.absUrl("data-original"),
                        img.absUrl("data-full-url"),
                        img.absUrl("data-lazy-src"),
                        img.absUrl("data-src"),
                        bestFromSrcset,
                        img.absUrl("src")
                    ).filterNotNull().filter { it.startsWith("http") }

                    val chosenUrl = candidates.firstOrNull { !isNoiseIconUrl(it) } ?: return@forEach

                    val w = img.attr("width").toIntOrNull() ?: 999
                    val h = img.attr("height").toIntOrNull() ?: 999
                    if (w < 90 || h < 90) return@forEach

                    val altTitle = img.attr("alt").trim().take(28).ifBlank { "相簿圖片_${found.size + 1}" }
                    val isDup = HistoryRepository.findPreviousDownload(context, chosenUrl) != null
                    found.putIfAbsent(
                        chosenUrl,
                        ScannedImageCandidate(
                            id = chosenUrl,
                            imageUrl = chosenUrl,
                            title = altTitle,
                            sourcePageUrl = pageUrl,
                            alreadyDownloaded = isDup
                        )
                    )
                }
            }

            if (found.isEmpty()) {
                val isDmm = urls.any { "dmm.com" in it.lowercase() || "dmm.co.jp" in it.lowercase() }
                val msg = if (isDmm) {
                    "未能從 DMM 網址抓出公開靜態圖片（DMM 購買／閱讀器頁面多數受加密串流保護，可嘗試於設定匯入 cookies.txt）"
                } else {
                    "此頁面未能掃描到公開圖片（可能為純影片貼文，請直接按「立即下載」）"
                }
                Result.failure(IllegalStateException(msg))
            } else {
                Result.success(found.values.toList())
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun isNoiseIconUrl(url: String): Boolean {
        val u = url.lowercase()
        return "favicon" in u || "avatar" in u || "emoji" in u || "icon" in u || "logo" in u ||
                u.endsWith(".svg") || u.endsWith(".gif") || "data:image" in u || "pixel" in u || "1x1" in u
    }

    suspend fun loadRemoteThumbnail(imageUrl: String, cookieHeader: String? = null): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val conn = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 7000
                readTimeout = 7000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15)")
                if (!cookieHeader.isNullOrBlank()) setRequestProperty("Cookie", cookieHeader)
            }
            conn.inputStream.use { stream ->
                val options = BitmapFactory.Options().apply { inSampleSize = 2 }
                BitmapFactory.decodeStream(stream, null, options)
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun loadFullResolutionImage(imageUrl: String, cookieHeader: String? = null): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val conn = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10000
                readTimeout = 15000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15)")
                if (!cookieHeader.isNullOrBlank()) setRequestProperty("Cookie", cookieHeader)
            }
            conn.inputStream.use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun downloadSelectedImages(
        context: Context,
        selectedItems: List<ScannedImageCandidate>,
        onProgress: (Float, String) -> Unit
    ): Result<List<DownloadRecord>> = withContext(Dispatchers.IO) {
        try {
            if (selectedItems.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("請至少勾選一張圖片"))
            }
            val folderName = HistoryRepository.getCustomFolderName(context)
            val baseDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                folderName
            )
            val cookieHeader = HistoryRepository.getCookieHeaderString(context)
            val records = mutableListOf<DownloadRecord>()
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
            val stampPrefix = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())

            selectedItems.forEachIndexed { idx, item ->
                val platform = detectPlatform(item.sourcePageUrl)
                val targetDir = File(baseDir, platform)
                if (!targetDir.exists()) targetDir.mkdirs()

                onProgress((idx + 1).toFloat() / selectedItems.size, "正在儲存第 ${idx + 1}/${selectedItems.size} 張圖片...")

                try {
                    val conn = (URL(item.imageUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10000
                        readTimeout = 15000
                        setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15)")
                        if (!cookieHeader.isNullOrBlank()) setRequestProperty("Cookie", cookieHeader)
                    }
                    val contentType = conn.contentType.orEmpty().lowercase()
                    val ext = when {
                        "png" in contentType || item.imageUrl.lowercase().contains(".png") -> "png"
                        "webp" in contentType || item.imageUrl.lowercase().contains(".webp") -> "webp"
                        else -> "jpg"
                    }
                    val safeTitle = item.title.replace(Regex("""[\/:*?"<>|\s]+"""), "_").take(24)
                    val outFile = File(targetDir, "${stampPrefix}_${idx + 1}_${safeTitle}.$ext")

                    conn.inputStream.use { input ->
                        outFile.outputStream().use { output -> input.copyTo(output) }
                    }

                    if (outFile.exists() && outFile.length() > 256) {
                        MediaScannerConnection.scanFile(context, arrayOf(outFile.absolutePath), null, null)
                        HistoryRepository.recordUrlAsDownloaded(context, item.imageUrl, platform, outFile.name, timestamp)
                        records.add(
                            DownloadRecord(
                                id = "${System.currentTimeMillis()}_${outFile.name}",
                                platform = platform,
                                fileName = outFile.name,
                                filePath = outFile.absolutePath,
                                sourceUrl = item.imageUrl,
                                normalizedUrl = HistoryRepository.normalizeUrl(item.imageUrl),
                                quality = "原圖相片",
                                timestamp = timestamp,
                                fileSizeText = formatFileSize(outFile.length()),
                                isSuccess = true
                            )
                        )
                    }
                } catch (e: Exception) {
                    records.add(
                        DownloadRecord(
                            id = "${System.currentTimeMillis()}_img_fail_$idx",
                            platform = platform,
                            fileName = "圖片下載失敗：${item.title}",
                            filePath = targetDir.absolutePath,
                            sourceUrl = item.imageUrl,
                            quality = "原圖相片",
                            timestamp = timestamp,
                            isSuccess = false,
                            errorMessage = e.message ?: "圖片連線逾時"
                        )
                    )
                }
            }
            Result.success(records)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun downloadUrls(
        context: Context,
        urls: List<String>,
        quality: QualityOption,
        includeThreadReplies: Boolean = true,
        onQueueUpdate: (List<QueueTaskItem>) -> Unit = {},
        onProgress: (progress: Float, statusText: String) -> Unit
    ): Result<List<DownloadRecord>> = withContext(Dispatchers.IO) {
        try {
            if (HistoryRepository.isWifiOnly(context) && !isConnectedToWifi(context)) {
                return@withContext Result.failure(IllegalStateException("目前已開啟「僅在 Wi-Fi 下下載」，請連接 Wi-Fi 或關閉該限制。"))
            }

            initEngine(context).getOrThrow()
            if (urls.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("沒有需要下載的新網址。"))
            }

            val folderName = HistoryRepository.getCustomFolderName(context)
            val baseDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                folderName
            )
            if (!baseDir.exists()) baseDir.mkdirs()

            val cookiesFile = HistoryRepository.getCookiesFileIfExists(context)
            val downloadSubs = HistoryRepository.isDownloadSubtitles(context)
            val records = mutableListOf<DownloadRecord>()

            val queueList = urls.map { QueueTaskItem(it, detectPlatform(it), QueueItemStatus.PENDING) }.toMutableList()
            onQueueUpdate(queueList.toList())

            urls.forEachIndexed { index, rawUrl ->
                val url = resolveShareShortUrl(context, rawUrl)
                val platform = detectPlatform(url)
                val platformDir = File(baseDir, platform)
                if (!platformDir.exists()) platformDir.mkdirs()

                queueList[index] = queueList[index].copy(status = QueueItemStatus.DOWNLOADING, detail = "正在解析...")
                onQueueUpdate(queueList.toList())

                val beforeFiles = platformDir.listFiles()?.map { it.absolutePath }?.toSet() ?: emptySet()
                val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())

                onProgress(0f, "正在解析 [$platform] (${index + 1}/${urls.size})...")

                val request = YoutubeDLRequest(url).apply {
                    if (includeThreadReplies) {
                        addOption("--yes-playlist")
                    } else {
                        addOption("--no-playlist")
                    }
                    if (platform == "MixChannel") {
                        addOption("--live-from-start")
                    }
                    if (cookiesFile != null) {
                        addOption("--cookies", cookiesFile.absolutePath)
                    }
                    if (downloadSubs && (platform == "YouTube" || platform == "Bilibili")) {
                        addOption("--write-subs")
                        addOption("--write-auto-subs")
                        addOption("--sub-langs", "zh-Hant,zh-TW,zh-HK,ja,en")
                        addOption("--convert-subs", "srt")
                    }
                    if (quality == QualityOption.AUDIO_MP3) {
                        addOption("-x")
                        addOption("--audio-format", "mp3")
                    } else {
                        addOption("-f", quality.formatSelector)
                        addOption("--merge-output-format", "mp4")
                    }
                    addOption("-o", "${platformDir.absolutePath}/%(upload_date>%Y%m%d)s_%(title).40s_%(autonumber)s.%(ext)s")
                    addOption("--no-mtime")
                }

                var errorDetail = ""
                val fullTraceLines = mutableListOf<String>()
                try {
                    YoutubeDL.getInstance().execute(request) { progress, _, line ->
                        if (line.isNotBlank()) {
                            fullTraceLines.add(line)
                            if (fullTraceLines.size > 40) fullTraceLines.removeAt(0)
                        }
                        val pct = if (progress >= 0f) progress else 0f
                        val shortLine = line.takeLast(50)
                        queueList[index] = queueList[index].copy(progress = (pct / 100f).coerceIn(0f, 1f), detail = shortLine)
                        onQueueUpdate(queueList.toList())
                        onProgress(pct, "[$platform] $shortLine")
                    }
                } catch (e: Exception) {
                    errorDetail = e.message ?: "解析失敗"
                    val traceReport = "[$platform] URL: $url\n錯誤訊息: $errorDetail\n--- 引擎日誌 ---\n${fullTraceLines.joinToString("\n")}"
                    HistoryRepository.setLastErrorLog(context, traceReport)
                }

                val afterFiles = platformDir.listFiles()?.filter { it.absolutePath !in beforeFiles } ?: emptyList()

                if (afterFiles.isNotEmpty()) {
                    queueList[index] = queueList[index].copy(status = QueueItemStatus.DONE, progress = 1f, detail = "完成 (${afterFiles.size} 個檔案)")
                    onQueueUpdate(queueList.toList())

                    MediaScannerConnection.scanFile(
                        context,
                        afterFiles.map { it.absolutePath }.toTypedArray(),
                        null,
                        null
                    )
                    afterFiles.forEach { file ->
                        HistoryRepository.recordUrlAsDownloaded(context, url, platform, file.name, timestamp)
                        records.add(
                            DownloadRecord(
                                id = "${System.currentTimeMillis()}_${file.name}",
                                platform = platform,
                                fileName = file.name,
                                filePath = file.absolutePath,
                                sourceUrl = url,
                                normalizedUrl = HistoryRepository.normalizeUrl(url),
                                quality = quality.label,
                                timestamp = timestamp,
                                fileSizeText = formatFileSize(file.length()),
                                isSuccess = true
                            )
                        )
                    }
                } else {
                    queueList[index] = queueList[index].copy(status = QueueItemStatus.FAILED, detail = "失敗")
                    onQueueUpdate(queueList.toList())
                    records.add(
                        DownloadRecord(
                            id = "${System.currentTimeMillis()}_fail_$index",
                            platform = platform,
                            fileName = "下載未完成（可按右側重試或改用「掃描相簿圖片」）",
                            filePath = platformDir.absolutePath,
                            sourceUrl = url,
                            normalizedUrl = HistoryRepository.normalizeUrl(url),
                            quality = quality.label,
                            timestamp = timestamp,
                            isSuccess = false,
                            errorMessage = errorDetail.ifBlank { "若此為純圖片網頁，請改按「掃描網頁／相簿圖片」" }
                        )
                    )
                }
            }

            Result.success(records)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
