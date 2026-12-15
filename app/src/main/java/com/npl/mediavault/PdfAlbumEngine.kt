package com.npl.mediavault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ComicScanMode(val title: String, val desc: String) {
    ALBUM_OR_SCROLL("相簿／直落長卷漫畫", "單頁或多條連結內含多張圖片，分批抓取後統一合併成單一 PDF"),
    PAGINATED_COMIC("逐頁翻頁漫畫（自動跟隨下一頁）", "輸入第 1 頁網址，自動跟隨「下一頁 / Next」連結逐版收集（最多 120 頁）")
}

data class CollectedPageImage(
    val imageUrl: String,
    val refererUrl: String
)

object PdfAlbumEngine {

    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 15; SM-F9660) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private fun isNoiseIconUrl(url: String): Boolean {
        val u = url.lowercase()
        return "favicon" in u || "avatar" in u || "emoji" in u || "icon" in u || "logo" in u ||
                u.endsWith(".svg") || u.endsWith(".gif") || "data:image" in u || "pixel" in u || "1x1" in u
    }

    private fun extractPageImages(docUrl: String, html: String): List<CollectedPageImage> {
        val doc = Jsoup.parse(html, docUrl)
        val ordered = linkedMapOf<String, CollectedPageImage>()

        fun addCandidate(rawImg: String) {
            val clean = rawImg.trim()
            if (clean.startsWith("http") && !isNoiseIconUrl(clean)) {
                ordered.putIfAbsent(clean, CollectedPageImage(imageUrl = clean, refererUrl = docUrl))
            }
        }

        doc.select("meta[property=og:image], meta[name=twitter:image]").forEach { meta ->
            val u = meta.absUrl("content").ifBlank { meta.attr("content") }
            addCandidate(u)
        }

        doc.select("img").forEach { img ->
            val parentHref = img.parent()?.absUrl("href").orEmpty()
            val bestSrcset = img.attr("srcset")
                .split(",")
                .mapNotNull { entry ->
                    val first = entry.trim().split(Regex("""\s+""")).firstOrNull().orEmpty()
                    if (first.startsWith("http")) first else null
                }
                .lastOrNull()

            val candidates = listOf(
                parentHref.takeIf { it.substringBefore("?").lowercase().matches(Regex(""".*\.(jpg|jpeg|png|webp)$""")) },
                img.absUrl("data-original"),
                img.absUrl("data-full-url"),
                img.absUrl("data-lazy-src"),
                img.absUrl("data-src"),
                bestSrcset,
                img.absUrl("src")
            ).filterNotNull().filter { it.startsWith("http") }

            val picked = candidates.firstOrNull { !isNoiseIconUrl(it) } ?: return@forEach
            val w = img.attr("width").toIntOrNull() ?: 999
            val h = img.attr("height").toIntOrNull() ?: 999
            if (w >= 90 && h >= 90) {
                addCandidate(picked)
            }
        }
        return ordered.values.toList()
    }

    private fun findNextPageUrl(currentUrl: String, html: String): String? {
        val doc = Jsoup.parse(html, currentUrl)
        val nextKeywords = listOf("下一頁", "下一章", "下一页", "next page", "next chapter", "next")

        doc.select("a[rel~=next]").first()?.absUrl("href")?.takeIf { it.startsWith("http") && it != currentUrl }?.let {
            return it
        }

        doc.select("a[href]").forEach { a ->
            val href = a.absUrl("href")
            if (href.isBlank() || !href.startsWith("http") || href == currentUrl || href.endsWith("#")) return@forEach
            val labelText = (a.text() + " " + a.attr("aria-label") + " " + a.attr("title") + " " + a.className()).lowercase()
            if (nextKeywords.any { kw -> kw in labelText }) {
                return href
            }
        }
        return null
    }

    private fun fetchHtml(url: String, cookieHeader: String?, referer: String? = null): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 12000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", MOBILE_UA)
            setRequestProperty("Referer", referer ?: url)
            setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
            setRequestProperty("Accept-Language", "zh-HK,zh-TW;q=0.9,ja;q=0.8,en-US;q=0.7,en;q=0.6")
            if (!cookieHeader.isNullOrBlank()) {
                setRequestProperty("Cookie", cookieHeader)
            }
        }
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    private fun buildOrigin(url: String): String? {
        return runCatching {
            val uri = Uri.parse(url)
            val scheme = uri.scheme
            val host = uri.host
            if (!scheme.isNullOrBlank() && !host.isNullOrBlank()) "$scheme://$host" else null
        }.getOrNull()
    }

    /**
     * 帶來源網頁 Referer 與防盜鏈標頭下載單張圖片；若來源 Referer 遭拒，自動退回圖片網域 Origin 或無 Referer 重試一次
     */
    private fun downloadImageWithAntiHotlink(
        imageUrl: String,
        pageRefererUrl: String,
        cookieHeader: String?,
        outFile: File
    ): Boolean {
        val refererCandidates = listOfNotNull(
            pageRefererUrl.takeIf { it.startsWith("http") },
            buildOrigin(pageRefererUrl),
            buildOrigin(imageUrl),
            null
        ).distinct()

        for (refUrl in refererCandidates) {
            val ok = runCatching {
                val conn = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 12000
                    readTimeout = 18000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", MOBILE_UA)
                    setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8")
                    setRequestProperty("Accept-Language", "zh-HK,zh-TW;q=0.9,ja;q=0.8,en-US;q=0.7,en;q=0.6")
                    if (!refUrl.isNullOrBlank()) {
                        setRequestProperty("Referer", refUrl)
                        buildOrigin(refUrl)?.let { setRequestProperty("Origin", it) }
                    }
                    if (!cookieHeader.isNullOrBlank()) {
                        setRequestProperty("Cookie", cookieHeader)
                    }
                }
                if (conn.responseCode !in 200..299) {
                    conn.disconnect()
                    return@runCatching false
                }
                conn.inputStream.use { input ->
                    outFile.outputStream().use { output -> input.copyTo(output) }
                }
                conn.disconnect()
                outFile.exists() && outFile.length() > 256
            }.getOrDefault(false)

            if (ok) return true
            if (outFile.exists()) outFile.delete()
        }
        return false
    }

    /**
     * 支援單條或多條連結（例如第一冊、第二冊、第三冊連結一次貼入）統一收集圖片與來源網頁 Referer，
     * 並將所有批次合併進同一份 PDF，唔會拆成多本獨立 PDF。
     */
    suspend fun collectImageItemsFromText(
        context: Context,
        rawText: String,
        mode: ComicScanMode,
        maxImagesLimit: Int = 600,
        maxPagesLimit: Int = 120,
        onStatus: (String) -> Unit
    ): Result<List<CollectedPageImage>> = withContext(Dispatchers.IO) {
        try {
            val startUrls = DownloadEngine.extractUrls(rawText)
            if (startUrls.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("請輸入以 http:// 或 https:// 開頭的有效網址"))
            }

            val cookieHeader = HistoryRepository.getCookieHeaderString(context)
            val allItems = linkedMapOf<String, CollectedPageImage>()

            startUrls.forEachIndexed { urlIdx, rawCleanUrl ->
                if (allItems.size >= maxImagesLimit) return@forEachIndexed
                val resolvedUrl = DownloadEngine.resolveShareShortUrl(context, rawCleanUrl)
                val cleanUrl = DownloadEngine.cleanTrackingParams(resolvedUrl)

                if (mode == ComicScanMode.ALBUM_OR_SCROLL) {
                    onStatus("正在掃描第 ${urlIdx + 1}/${startUrls.size} 組連結...")
                    val html = fetchHtml(cleanUrl, cookieHeader, referer = cleanUrl)
                    extractPageImages(cleanUrl, html).forEach { item ->
                        if (allItems.size < maxImagesLimit) {
                            allItems.putIfAbsent(item.imageUrl, item)
                        }
                    }
                } else {
                    var currentUrl: String? = cleanUrl
                    var prevReferer: String = cleanUrl
                    val visitedPages = mutableSetOf<String>()
                    var pageCount = 0

                    while (currentUrl != null && pageCount < maxPagesLimit && allItems.size < maxImagesLimit) {
                        if (currentUrl in visitedPages) break
                        visitedPages.add(currentUrl)
                        pageCount++
                        onStatus("連結 ${urlIdx + 1}/${startUrls.size}・第 $pageCount 頁（已累計 ${allItems.size} 張）...")

                        val html = fetchHtml(currentUrl, cookieHeader, referer = prevReferer)
                        extractPageImages(currentUrl, html).forEach { item ->
                            if (allItems.size < maxImagesLimit) {
                                allItems.putIfAbsent(item.imageUrl, item)
                            }
                        }
                        prevReferer = currentUrl
                        currentUrl = findNextPageUrl(currentUrl, html)
                    }
                }
            }

            if (allItems.isEmpty()) {
                val isDmm = startUrls.any { "dmm.com" in it.lowercase() || "dmm.co.jp" in it.lowercase() }
                val hint = if (isDmm) {
                    "偵測到 DMM 網址：DMM 網頁／已購作品頁面若使用加密串流閱讀器（DRM）或需要登入 Session，一般靜態爬蟲無法直接抓出受保護的閱讀器畫格；若為一般公開圖集可先於「設定」匯入 cookies.txt 再試。"
                } else {
                    "未能在此網址找到可下載的圖片，請確認網頁為公開、非純動態加密且非防盜鏈。"
                }
                Result.failure(IllegalStateException(hint))
            } else {
                Result.success(allItems.values.toList())
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * 保留相容性介面：僅回傳圖片網址清單
     */
    suspend fun collectImageUrlsFromText(
        context: Context,
        rawText: String,
        mode: ComicScanMode,
        maxImagesLimit: Int = 600,
        maxPagesLimit: Int = 120,
        onStatus: (String) -> Unit
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        collectImageItemsFromText(context, rawText, mode, maxImagesLimit, maxPagesLimit, onStatus)
            .map { list -> list.map { it.imageUrl } }
    }

    /**
     * 分批下載圖片（使用來源網頁 Referer 與防盜鏈備援）-> 依序寫入同一份 PDF 檔 -> 自動刪除所有暫存圖片
     */
    suspend fun buildMergedPdfFromItemsAndCleanupTempImages(
        context: Context,
        imageItems: List<CollectedPageImage>,
        customPdfName: String,
        onProgress: (Float, String) -> Unit
    ): Result<DownloadRecord> = withContext(Dispatchers.IO) {
        val tempDir = File(context.cacheDir, "pdf_temp_${System.currentTimeMillis()}").apply { mkdirs() }
        val downloadedTempFiles = mutableListOf<File>()
        val cookieHeader = HistoryRepository.getCookieHeaderString(context)

        try {
            val folderName = HistoryRepository.getCustomFolderName(context)
            val pdfOutDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "$folderName/PDF"
            ).apply { if (!exists()) mkdirs() }

            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val cleanBaseName = customPdfName.trim()
                .replace(Regex("""[\/:*?"<>|]"""), "_")
                .ifBlank { "MediaVault_單一合集_$stamp" }
            val finalPdfFile = File(pdfOutDir, "${cleanBaseName}.pdf")

            val pdfDocument = PdfDocument()
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            var pageNumber = 0

            val batchSize = 25
            val totalBatches = ((imageItems.size + batchSize - 1) / batchSize).coerceAtLeast(1)

            imageItems.forEachIndexed { index, item ->
                val batchNo = (index / batchSize) + 1
                val pct = (index + 1).toFloat() / imageItems.size.coerceAtLeast(1)
                onProgress(pct * 0.7f, "第 $batchNo/$totalBatches 批下載中（${index + 1}/${imageItems.size} 張）...")

                val tempImg = File(tempDir, "img_${String.format(Locale.US, "%04d", index + 1)}.bin")
                val ok = downloadImageWithAntiHotlink(
                    imageUrl = item.imageUrl,
                    pageRefererUrl = item.refererUrl,
                    cookieHeader = cookieHeader,
                    outFile = tempImg
                )
                if (ok) {
                    downloadedTempFiles.add(tempImg)
                }
            }

            if (downloadedTempFiles.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("圖片未能成功下載（可能受防盜鏈或需登入限制），無法產生 PDF。"))
            }

            downloadedTempFiles.forEachIndexed { idx, imgFile ->
                val pct = 0.7f + ((idx + 1).toFloat() / downloadedTempFiles.size.coerceAtLeast(1)) * 0.3f
                onProgress(pct, "正在合成同一份 PDF 第 ${idx + 1}/${downloadedTempFiles.size} 頁...")

                val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(imgFile.absolutePath, boundsOpts)
                val rawW = boundsOpts.outWidth.coerceAtLeast(1)
                val rawH = boundsOpts.outHeight.coerceAtLeast(1)

                var sample = 1
                while (rawW / sample > 1800 || rawH / sample > 1800) {
                    sample *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                val bmp: Bitmap? = BitmapFactory.decodeFile(imgFile.absolutePath, decodeOpts)

                if (bmp != null) {
                    pageNumber++
                    val pageInfo = PdfDocument.PageInfo.Builder(bmp.width, bmp.height, pageNumber).create()
                    val page = pdfDocument.startPage(pageInfo)
                    page.canvas.drawBitmap(bmp, null, Rect(0, 0, bmp.width, bmp.height), paint)
                    pdfDocument.finishPage(page)
                    bmp.recycle()
                }
            }

            if (pageNumber == 0) {
                pdfDocument.close()
                return@withContext Result.failure(IllegalStateException("圖片無法解碼為有效頁面。"))
            }

            FileOutputStream(finalPdfFile).use { fos ->
                pdfDocument.writeTo(fos)
            }
            pdfDocument.close()

            tempDir.deleteRecursively()

            MediaScannerConnection.scanFile(context, arrayOf(finalPdfFile.absolutePath), arrayOf("application/pdf"), null)

            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
            val sizeMb = finalPdfFile.length() / (1024.0 * 1024.0)
            val sizeText = String.format(Locale.getDefault(), "%.2f MB (共 $pageNumber 頁)", sizeMb)

            val firstSource = imageItems.first().refererUrl.ifBlank { imageItems.first().imageUrl }
            HistoryRepository.recordUrlAsDownloaded(context, firstSource, "PDF合集", finalPdfFile.name, timestamp)

            Result.success(
                DownloadRecord(
                    id = "${System.currentTimeMillis()}_${finalPdfFile.name}",
                    platform = "PDF合集",
                    fileName = finalPdfFile.name,
                    filePath = finalPdfFile.absolutePath,
                    sourceUrl = firstSource,
                    normalizedUrl = HistoryRepository.normalizeUrl(firstSource),
                    quality = "單一 PDF 文件",
                    timestamp = timestamp,
                    fileSizeText = sizeText,
                    isSuccess = true
                )
            )
        } catch (e: Exception) {
            tempDir.deleteRecursively()
            Result.failure(e)
        }
    }

    /**
     * 保留相容性介面：僅傳入圖片網址清單時亦可使用防盜鏈下載器
     */
    suspend fun buildSingleMergedPdfAndCleanupTempImages(
        context: Context,
        imageUrls: List<String>,
        customPdfName: String,
        onProgress: (Float, String) -> Unit
    ): Result<DownloadRecord> = withContext(Dispatchers.IO) {
        val items = imageUrls.map { CollectedPageImage(imageUrl = it, refererUrl = it) }
        buildMergedPdfFromItemsAndCleanupTempImages(context, items, customPdfName, onProgress)
    }
}
