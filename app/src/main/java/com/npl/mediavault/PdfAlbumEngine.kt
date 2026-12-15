package com.npl.mediavault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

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
                u.endsWith(".svg") || u.endsWith(".gif") || "pixel" in u || "1x1" in u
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
     * 當普通 HTTP 下載圖片失敗時，改用內置 WebView 載入來源網頁，
     * 透過 JS 將已渲染在頁面上的高畫質圖片轉為 Canvas Base64 / data:image 直接截取並寫入暫存檔！
     */
    suspend fun captureImagesViaWebViewCanvas(
        context: Context,
        sourcePageUrls: List<String>,
        tempDir: File,
        maxImagesLimit: Int = 600,
        onStatus: (String) -> Unit
    ): List<File> = suspendCancellableCoroutine { cont ->
        val mainHandler = Handler(Looper.getMainLooper())
        mainHandler.post {
            val capturedFiles = mutableListOf<File>()
            val uniquePages = sourcePageUrls.map { it.trim() }.filter { it.startsWith("http") }.distinct()
            if (uniquePages.isEmpty()) {
                if (cont.isActive) cont.resume(emptyList())
                return@post
            }

            var finished = false
            var webView: WebView? = null
            var pageIndex = 0
            var fileCounter = 0

            fun finishNow() {
                if (finished) return
                finished = true
                runCatching {
                    webView?.stopLoading()
                    webView?.destroy()
                }
                if (cont.isActive) cont.resume(capturedFiles.toList())
            }

            val hardTimeout = Runnable { finishNow() }
            mainHandler.postDelayed(hardTimeout, 45000L)

            cont.invokeOnCancellation {
                mainHandler.removeCallbacks(hardTimeout)
                mainHandler.post {
                    runCatching {
                        webView?.stopLoading()
                        webView?.destroy()
                    }
                }
            }

            val captureJs = """
                (function() {
                    var results = [];
                    var imgs = Array.from(document.querySelectorAll('img'));
                    for (var i = 0; i < imgs.length; i++) {
                        if (results.length >= 80) break;
                        var img = imgs[i];
                        var w = img.naturalWidth || img.width || 0;
                        var h = img.naturalHeight || img.height || 0;
                        if (w < 140 || h < 140) continue;
                        try {
                            var canvas = document.createElement('canvas');
                            canvas.width = w;
                            canvas.height = h;
                            var ctx = canvas.getContext('2d');
                            ctx.drawImage(img, 0, 0, w, h);
                            var dataUrl = canvas.toDataURL('image/jpeg', 0.90);
                            if (dataUrl && dataUrl.startsWith('data:image/jpeg;base64,')) {
                                results.push(dataUrl.substring('data:image/jpeg;base64,'.length));
                            }
                        } catch (e) {
                            // 跨域 taint 則略過此張，交由其他圖片或下一頁處理
                        }
                    }
                    return JSON.stringify(results);
                })();
            """.trimIndent()

            fun loadNextPage() {
                if (finished || pageIndex >= uniquePages.size || capturedFiles.size >= maxImagesLimit) {
                    mainHandler.removeCallbacks(hardTimeout)
                    finishNow()
                    return
                }
                val targetUrl = uniquePages[pageIndex]
                onStatus("🌐 HTTP 受阻，改用內置 WebView 截取第 ${pageIndex + 1}/${uniquePages.size} 頁圖片...")

                var pageCaptured = false
                val pageTimer = Runnable {
                    if (!pageCaptured && !finished) {
                        pageCaptured = true
                        pageIndex++
                        loadNextPage()
                    }
                }

                webView?.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (pageCaptured || finished) return
                        mainHandler.postDelayed({
                            if (pageCaptured || finished) return@postDelayed
                            view?.evaluateJavascript(captureJs) { raw ->
                                if (pageCaptured || finished) return@evaluateJavascript
                                pageCaptured = true
                                mainHandler.removeCallbacks(pageTimer)

                                runCatching {
                                    val unescaped = if (raw != null && raw.startsWith(""") && raw.endsWith(""")) {
                                        JSONTokener(raw).nextValue().toString()
                                    } else {
                                        raw.orEmpty()
                                    }
                                    if (unescaped.startsWith("[")) {
                                        val arr = JSONArray(unescaped)
                                        for (k in 0 until arr.length()) {
                                            if (capturedFiles.size >= maxImagesLimit) break
                                            val b64 = arr.optString(k, "")
                                            if (b64.length > 512) {
                                                val bytes = Base64.decode(b64, Base64.DEFAULT)
                                                if (bytes.size > 512) {
                                                    fileCounter++
                                                    val outF = File(
                                                        tempDir,
                                                        "wv_${String.format(Locale.US, "%04d", fileCounter)}.jpg"
                                                    )
                                                    outF.writeBytes(bytes)
                                                    capturedFiles.add(outF)
                                                }
                                            }
                                        }
                                    }
                                }
                                onStatus("📸 已透過 WebView 截取 ${capturedFiles.size} 張圖片...")
                                pageIndex++
                                loadNextPage()
                            }
                        }, 1800L)
                    }
                }

                mainHandler.postDelayed(pageTimer, 14000L)
                webView?.loadUrl(targetUrl)
            }

            runCatching {
                webView = WebView(context.applicationContext).apply {
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(this, true)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.loadsImagesAutomatically = true
                    settings.blockNetworkImage = false
                    settings.userAgentString = MOBILE_UA
                    webChromeClient = WebChromeClient()
                }
                loadNextPage()
            }.onFailure {
                mainHandler.removeCallbacks(hardTimeout)
                finishNow()
            }
        }
    }

    /**
     * 支援單條或多條連結（例如第一冊、第二冊、第三冊連結一次貼入）統一收集圖片與來源網頁 Referer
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

            // 若靜態 HTML 掃描完全沒抓到任何圖片，仍可讓後續流程走 WebView 載入頁面截取
            if (allItems.isEmpty()) {
                val fallbackPages = startUrls.map { u ->
                    val res = DownloadEngine.cleanTrackingParams(DownloadEngine.resolveShareShortUrl(context, u))
                    CollectedPageImage(imageUrl = res, refererUrl = res)
                }
                Result.success(fallbackPages)
            } else {
                Result.success(allItems.values.toList())
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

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
     * 1. 先以普通 HTTP（帶來源網頁 Referer 與防盜鏈備援）分批下載圖片
     * 2. 若普通 HTTP 完全下載不到圖片，自動改用內置 WebView 載入來源網頁並直接截取圖片
     * 3. 統一寫入單一 PDF 檔並自動刪除暫存圖片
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

            val batchSize = 25
            val totalBatches = ((imageItems.size + batchSize - 1) / batchSize).coerceAtLeast(1)

            imageItems.forEachIndexed { index, item ->
                val batchNo = (index / batchSize) + 1
                val pct = (index + 1).toFloat() / imageItems.size.coerceAtLeast(1)
                onProgress(pct * 0.65f, "第 $batchNo/$totalBatches 批 HTTP 下載中（${index + 1}/${imageItems.size} 張）...")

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

            // 當普通 HTTP 下載失敗（0 張成功），自動改用內置 WebView 載入來源網頁並直接截取圖片
            if (downloadedTempFiles.isEmpty()) {
                val pagesToCapture = imageItems
                    .flatMap { listOf(it.refererUrl, it.imageUrl) }
                    .filter { it.startsWith("http") }
                    .distinct()

                val webViewCaptures = captureImagesViaWebViewCanvas(
                    context = context,
                    sourcePageUrls = pagesToCapture,
                    tempDir = tempDir,
                    maxImagesLimit = 600
                ) { wvMsg ->
                    onProgress(0.68f, wvMsg)
                }
                downloadedTempFiles.addAll(webViewCaptures)
            }

            if (downloadedTempFiles.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("普通 HTTP 與內置 WebView 皆未能截取到有效圖片（可能受加密串流、驗證或登入限制），無法產生 PDF。")
                )
            }

            val pdfDocument = PdfDocument()
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            var pageNumber = 0

            downloadedTempFiles.forEachIndexed { idx, imgFile ->
                val pct = 0.72f + ((idx + 1).toFloat() / downloadedTempFiles.size.coerceAtLeast(1)) * 0.28f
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
