package com.npl.mediavault

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Size
import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.ui.viewinterop.AndroidView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.npl.mediavault.ui.theme.AppThemeMode
import com.npl.mediavault.ui.theme.MediaVaultTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    private var sharedTextState = mutableStateOf("")

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            val isExpandedScreen = windowSizeClass.widthSizeClass != WindowWidthSizeClass.Compact
            var themeMode by remember { mutableStateOf(AppThemeMode.SYSTEM) }

            MediaVaultTheme(themeMode = themeMode) {
                MediaVaultScreen(
                    isExpandedScreen = isExpandedScreen,
                    themeMode = themeMode,
                    onThemeChange = { themeMode = it },
                    incomingSharedText = sharedTextState.value,
                    onConsumeSharedText = { sharedTextState.value = "" }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let {
                sharedTextState.value = it
            }
        }
    }
}

private fun resolveMimeType(file: File): String {
    return when (file.extension.lowercase()) {
        "pdf" -> "application/pdf"
        "mp3", "m4a", "aac", "wav", "ogg" -> "audio/*"
        "jpg", "jpeg", "png", "webp", "gif" -> "image/*"
        else -> "video/*"
    }
}

private fun openOrShareMediaFile(context: Context, filePath: String, asShare: Boolean) {
    val file = File(filePath)
    if (!file.exists()) {
        Toast.makeText(context, "找不到此檔案（可能已搬移至其他資料夾）", Toast.LENGTH_SHORT).show()
        return
    }
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val mime = resolveMimeType(file)
        if (asShare) {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(shareIntent, "分享檔案"))
        } else {
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(viewIntent, "開啟檔案"))
        }
    }.onFailure {
        Toast.makeText(context, "無法開啟檔案：${it.message}", Toast.LENGTH_SHORT).show()
    }
}

@Composable
fun MediaThumbnailBox(filePath: String, platform: String) {
    var bitmap by remember(filePath) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(filePath) {
        bitmap = withContext(Dispatchers.IO) {
            val file = File(filePath)
            if (!file.exists()) return@withContext null
            runCatching {
                when (file.extension.lowercase()) {
                    "jpg", "jpeg", "png", "webp" -> BitmapFactory.decodeFile(file.absolutePath)
                    "mp4", "mkv", "mov", "webm" -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            ThumbnailUtils.createVideoThumbnail(file, Size(160, 160), null)
                        } else {
                            @Suppress("DEPRECATION")
                            ThumbnailUtils.createVideoThumbnail(file.absolutePath, MediaStore.Images.Thumbnails.MINI_KIND)
                        }
                    }
                    else -> null
                }
            }.getOrNull()
        }
    }

    Box(
        modifier = Modifier
            .size(54.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = when {
                    filePath.endsWith(".pdf", true) -> Icons.Default.PictureAsPdf
                    filePath.endsWith(".mp3", true) -> Icons.Default.Audiotrack
                    else -> Icons.Default.Movie
                },
                contentDescription = platform,
                tint = if (filePath.endsWith(".pdf", true)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AlbumImagePickerDialog(
    candidates: List<ScannedImageCandidate>,
    onDismiss: () -> Unit,
    onConfirmDownload: (List<ScannedImageCandidate>) -> Unit
) {
    val context = LocalContext.current
    var largeOnly by remember { mutableStateOf(false) }
    val displayList = remember(candidates, largeOnly) {
        if (!largeOnly) candidates
        else candidates.filterNot {
            val u = it.imageUrl.lowercase()
            "thumb" in u || "small" in u || "mini" in u || "_s." in u || "_t." in u
        }
    }

    var selectedIds by remember(displayList) {
        val unDownloaded = displayList.filterNot { it.alreadyDownloaded }.map { it.id }.toSet()
        mutableStateOf(if (unDownloaded.isNotEmpty()) unDownloaded else displayList.map { it.id }.toSet())
    }
    var previewUrl by remember { mutableStateOf<String?>(null) }

    previewUrl?.let { fullUrl ->
        var fullBitmap by remember(fullUrl) { mutableStateOf<Bitmap?>(null) }
        LaunchedEffect(fullUrl) {
            fullBitmap = DownloadEngine.loadFullResolutionImage(fullUrl, HistoryRepository.getCookieHeaderString(context))
        }
        Dialog(
            onDismissRequest = { previewUrl = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(0.95f).fillMaxHeight(0.8f),
                shape = RoundedCornerShape(18.dp),
                color = Color(0xFF090D16)
            ) {
                Box(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                    if (fullBitmap != null) {
                        Image(
                            bitmap = fullBitmap!!.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center), color = Color.White)
                    }
                    IconButton(
                        onClick = { previewUrl = null },
                        modifier = Modifier.align(Alignment.TopEnd)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "關閉預覽", tint = Color.White)
                    }
                }
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.88f),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "相簿縮圖勾選 (${displayList.size} 張)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "點選勾選；長按縮圖可放大看原圖",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "關閉")
                    }
                }

                Spacer(Modifier.height(6.dp))

                // 過濾細縮圖開關
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("過濾細縮圖／小圖標", style = MaterialTheme.typography.bodySmall)
                    Switch(checked = largeOnly, onCheckedChange = { largeOnly = it })
                }

                Spacer(Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = { selectedIds = displayList.map { it.id }.toSet() },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.SelectAll, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("全部選擇 (${displayList.size})", style = MaterialTheme.typography.labelMedium)
                    }

                    OutlinedButton(
                        onClick = { selectedIds = emptySet() },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("全部取消", style = MaterialTheme.typography.labelMedium)
                    }

                    Spacer(Modifier.weight(1f))
                    Text(
                        "已選 ${selectedIds.size} 張",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(Modifier.height(10.dp))

                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 104.dp),
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(displayList, key = { it.id }) { item ->
                        val isChecked = item.id in selectedIds
                        var thumbBitmap by remember(item.imageUrl) { mutableStateOf<Bitmap?>(null) }

                        LaunchedEffect(item.imageUrl) {
                            thumbBitmap = DownloadEngine.loadRemoteThumbnail(item.imageUrl, HistoryRepository.getCookieHeaderString(context))
                        }

                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(
                                width = if (isChecked) 2.5.dp else 1.dp,
                                color = if (isChecked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier
                                .aspectRatio(1f)
                                .combinedClickable(
                                    onClick = {
                                        selectedIds = if (isChecked) selectedIds - item.id else selectedIds + item.id
                                    },
                                    onLongClick = {
                                        previewUrl = item.imageUrl
                                    }
                                )
                        ) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                if (thumbBitmap != null) {
                                    Image(
                                        bitmap = thumbBitmap!!.asImageBitmap(),
                                        contentDescription = item.title,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(MaterialTheme.colorScheme.surfaceVariant),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                    }
                                }

                                if (item.alreadyDownloaded) {
                                    Surface(
                                        color = Color(0xCC1E293B),
                                        shape = RoundedCornerShape(bottomEnd = 8.dp),
                                        modifier = Modifier.align(Alignment.TopStart)
                                    ) {
                                        Text(
                                            "已載過",
                                            color = Color.White,
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                        )
                                    }
                                }

                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { checked ->
                                        selectedIds = if (checked) selectedIds + item.id else selectedIds - item.id
                                    },
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(2.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("取消")
                    }
                    Button(
                        onClick = {
                            val chosen = displayList.filter { it.id in selectedIds }
                            onConfirmDownload(chosen)
                        },
                        enabled = selectedIds.isNotEmpty(),
                        modifier = Modifier.weight(1.6f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("下載已勾選圖片 (${selectedIds.size} 張)")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfAlbumConverterPane(
    onPdfCreated: (DownloadRecord) -> Unit,
    onStatusUpdate: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var comicInput by remember { mutableStateOf("") }
    var pdfTitle by remember { mutableStateOf("") }
    var scanMode by remember { mutableStateOf(ComicScanMode.ALBUM_OR_SCROLL) }
    var maxImagesLimit by remember { mutableStateOf(600) }
    var isProcessing by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var stepMessage by remember { mutableStateOf("貼入單條或多條連結（如多冊／多段），分批抓取後統一合成單一 PDF 並自動刪圖") }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.PictureAsPdf, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(8.dp))
                Text("相簿／漫畫統一合成單一 PDF", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            }

            Text(
                "支援相簿、上下直落長卷、逐頁翻頁漫畫，或一次貼入多條分卷／分冊連結統一合成同一份 PDF（不拆成多冊），完成後自動刪除暫存圖片。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ComicScanMode.entries.forEach { m ->
                    FilterChip(
                        selected = scanMode == m,
                        onClick = { scanMode = m },
                        label = { Text(m.title, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            OutlinedTextField(
                value = comicInput,
                onValueChange = { comicInput = it },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                label = { Text("貼上相簿、漫畫第1頁或 DMM 網頁網址（可貼多條）") },
                placeholder = { Text("https://...") },
                minLines = 2,
                maxLines = 4
            )

            OutlinedTextField(
                value = pdfTitle,
                onValueChange = { pdfTitle = it },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                label = { Text("單一 PDF 檔名（選填，預設自動以日期命名）") },
                placeholder = { Text("例如：完整漫畫合集") },
                singleLine = true
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("圖片上限：", style = MaterialTheme.typography.labelMedium)
                listOf(100, 300, 600).forEach { cap ->
                    FilterChip(
                        selected = maxImagesLimit == cap,
                        onClick = { maxImagesLimit = cap },
                        label = { Text("最多 $cap 張", style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                        if (clip.isNotBlank()) {
                            comicInput = clip
                            stepMessage = "已貼上網址，按「產生單一 PDF」開始處理"
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("貼上", maxLines = 1)
                }

                OutlinedButton(
                    onClick = {
                        comicInput = ""
                        pdfTitle = ""
                        progress = 0f
                        stepMessage = "已清除"
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(0.9f)
                ) {
                    Text("清除", maxLines = 1)
                }

                Button(
                    onClick = {
                        if (comicInput.isBlank()) {
                            Toast.makeText(context, "請先貼上相簿或漫畫網址", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        isProcessing = true
                        progress = 0f
                        scope.launch {
                            val scanRes = PdfAlbumEngine.collectImageItemsFromText(
                                context = context,
                                rawText = comicInput,
                                mode = scanMode,
                                maxImagesLimit = maxImagesLimit
                            ) { status ->
                                stepMessage = status
                            }

                            scanRes.onSuccess { imgItems ->
                                stepMessage = "共收集 ${imgItems.size} 張圖片，帶來源 Referer 分批下載並合併成同一份 PDF..."
                                val pdfRes = PdfAlbumEngine.buildMergedPdfFromItemsAndCleanupTempImages(
                                    context = context,
                                    imageItems = imgItems,
                                    customPdfName = pdfTitle
                                ) { pct, pMsg ->
                                    progress = pct
                                    stepMessage = pMsg
                                }
                                isProcessing = false
                                pdfRes.onSuccess { record ->
                                    onPdfCreated(record)
                                    val doneText = "✅ 已合併為單一 PDF 並自動刪除暫存圖：${record.fileName} (${record.fileSizeText})"
                                    stepMessage = doneText
                                    onStatusUpdate(doneText)
                                }.onFailure { err ->
                                    stepMessage = "❌ 合成失敗：${err.message}"
                                    onStatusUpdate(stepMessage)
                                }
                            }.onFailure { err ->
                                isProcessing = false
                                stepMessage = "❌ 掃描失敗：${err.message}"
                                onStatusUpdate(stepMessage)
                            }
                        }
                    },
                    enabled = !isProcessing,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1.45f)
                ) {
                    Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (isProcessing) "處理中" else "產生單一 PDF", maxLines = 1)
                }
            }

            if (isProcessing) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
            Text(stepMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}


@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SocialWebViewLoginDialog(
    platform: HistoryRepository.SocialLoginPlatform,
    onDismiss: () -> Unit,
    onLoginSaved: () -> Unit
) {
    val context = LocalContext.current
    var currentPageUrl by remember { mutableStateOf(platform.loginUrl) }
    var isLoading by remember { mutableStateOf(true) }
    var loadErrorText by remember { mutableStateOf<String?>(null) }
    var useDesktopUA by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val mobileUA =
        "Mozilla/5.0 (Linux; Android 15; SM-F9660) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    val desktopUA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.97f)
                .fillMaxHeight(0.92f)
                .imePadding(),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // 頂部標題與操作列
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "${platform.displayName} 帳號登入",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            currentPageUrl,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Button(
                            onClick = {
                                val cm = CookieManager.getInstance()
                                cm.flush()
                                val cookieMap = mutableMapOf<String, String>()
                                val targets = (platform.domains + listOf(currentPageUrl)).distinct()
                                targets.forEach { d ->
                                    val queryUrl = if (d.startsWith("http")) d else "https://${d.removePrefix(".")}"
                                    val cStr = cm.getCookie(queryUrl).orEmpty()
                                    if (cStr.isNotBlank()) {
                                        val hostKey = if (d.startsWith("http")) {
                                            android.net.Uri.parse(d).host ?: platform.domains.first()
                                        } else d
                                        cookieMap[hostKey] = cStr
                                    }
                                }
                                if (cookieMap.isNotEmpty()) {
                                    HistoryRepository.savePlatformWebViewCookies(context, platform, cookieMap)
                                    Toast.makeText(context, "✅ 已儲存 ${platform.displayName} 本機登入狀態", Toast.LENGTH_SHORT).show()
                                    onLoginSaved()
                                } else {
                                    Toast.makeText(context, "未偵測到 Cookie，請先輸入帳號密碼完成登入", Toast.LENGTH_SHORT).show()
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text("完成並儲存", style = MaterialTheme.typography.labelMedium)
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "關閉")
                        }
                    }
                }

                // 輔助工具列：重新載入、切換桌面版/手機版（若手機版白屏或阻擋可一鍵切桌面版登入）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            loadErrorText = null
                            isLoading = true
                            webViewRef?.reload()
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("重新載入", style = MaterialTheme.typography.labelSmall)
                    }

                    FilterChip(
                        selected = useDesktopUA,
                        onClick = {
                            useDesktopUA = !useDesktopUA
                            loadErrorText = null
                            isLoading = true
                            webViewRef?.apply {
                                settings.userAgentString = if (useDesktopUA) desktopUA else mobileUA
                                loadUrl(platform.loginUrl)
                            }
                        },
                        label = {
                            Text(
                                if (useDesktopUA) "目前：電腦版網頁" else "若白屏點此切電腦版",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    )
                }

                if (isLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                loadErrorText?.let { err ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            "載入提示：$err（可嘗試點上方「切電腦版」或「重新載入」）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }

                // 使用明確填充容器承載 WebView，確保 Android 14/15 Compose Dialog 內高度不為 0 且可彈出鍵盤輸入
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(Color.White)
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                layoutParams = android.view.ViewGroup.LayoutParams(
                                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                    android.view.ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                isFocusable = true
                                isFocusableInTouchMode = true
                                setBackgroundColor(android.graphics.Color.WHITE)

                                val cm = CookieManager.getInstance()
                                cm.setAcceptCookie(true)
                                cm.setAcceptThirdPartyCookies(this, true)

                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.databaseEnabled = true
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true
                                settings.setSupportZoom(true)
                                settings.builtInZoomControls = true
                                settings.displayZoomControls = false
                                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                settings.userAgentString = mobileUA

                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean {
                                        val next = request?.url?.toString().orEmpty()
                                        if (next.startsWith("http://") || next.startsWith("https://")) {
                                            currentPageUrl = next
                                            return false
                                        }
                                        // 攔截 fb:// 或 intent:// 外部喚起，強制留喺 WebView 內完成網頁登入
                                        return true
                                    }

                                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                        super.onPageStarted(view, url, favicon)
                                        isLoading = true
                                        loadErrorText = null
                                        if (!url.isNullOrBlank()) currentPageUrl = url
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        super.onPageFinished(view, url)
                                        isLoading = false
                                        if (!url.isNullOrBlank()) currentPageUrl = url
                                        CookieManager.getInstance().flush()
                                    }

                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        error: android.webkit.WebResourceError?
                                    ) {
                                        super.onReceivedError(view, request, error)
                                        if (request?.isForMainFrame == true) {
                                            isLoading = false
                                            loadErrorText = error?.description?.toString() ?: "網頁載入失敗"
                                        }
                                    }
                                }
                                webChromeClient = WebChromeClient()
                                webViewRef = this
                                loadUrl(platform.loginUrl)
                            }
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MediaVaultScreen(
    isExpandedScreen: Boolean,
    themeMode: AppThemeMode,
    onThemeChange: (AppThemeMode) -> Unit,
    incomingSharedText: String,
    onConsumeSharedText: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    var activeTabIndex by remember { mutableIntStateOf(0) }

    var urlInput by remember { mutableStateOf("") }
    var selectedQuality by remember { mutableStateOf(QualityOption.MAX) }
    var includeMultiMedia by remember { mutableStateOf(true) }
    var autoDetectClipboard by remember { mutableStateOf(HistoryRepository.isAutoDetectClipboard(context)) }
    var backgroundServiceMode by remember { mutableStateOf(false) }
    var wifiOnly by remember { mutableStateOf(HistoryRepository.isWifiOnly(context)) }
    var downloadSubtitles by remember { mutableStateOf(HistoryRepository.isDownloadSubtitles(context)) }
    var customFolderName by remember { mutableStateOf(HistoryRepository.getCustomFolderName(context)) }
    var hasCookies by remember { mutableStateOf(HistoryRepository.hasManualCookies(context)) }
    var clearUrlOnSuccess by remember { mutableStateOf(HistoryRepository.isClearUrlOnSuccess(context)) }
    var activeLoginPlatform by remember { mutableStateOf<HistoryRepository.SocialLoginPlatform?>(null) }
    var loginRefreshTick by remember { mutableIntStateOf(0) }
    var errorDetailDialogText by remember { mutableStateOf<String?>(null) }

    var isDownloading by remember { mutableStateOf(false) }
    var isScanningImages by remember { mutableStateOf(false) }
    var progressValue by remember { mutableFloatStateOf(0f) }
    var statusMessage by remember { mutableStateOf("v1.7.4：PDF 來源網頁 Referer 防盜鏈下載・WebView JS 抓輪播・單一 PDF 合併") }
    var historyList by remember { mutableStateOf(HistoryRepository.loadHistory(context)) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedPlatformFilter by remember { mutableStateOf("全部") }

    var queueTasks by remember { mutableStateOf<List<QueueTaskItem>>(emptyList()) }
    var scannedImageList by remember { mutableStateOf<List<ScannedImageCandidate>?>(null) }

    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }

    var duplicateDialogInfo by remember { mutableStateOf<DuplicateCheckResult?>(null) }
    var showSettingsDialog by remember { mutableStateOf(false) }

    fun triggerVideoOrPostDownload(rawText: String, bypassDuplicateCheck: Boolean = false) {
        val urls = DownloadEngine.extractUrls(rawText)
        if (urls.isEmpty()) {
            Toast.makeText(context, "找不到有效網址，請先貼上連結", Toast.LENGTH_SHORT).show()
            return
        }

        if (!bypassDuplicateCheck) {
            val check = DownloadEngine.checkDuplicates(context, rawText)
            if (check.duplicateItems.isNotEmpty()) {
                duplicateDialogInfo = check
                return
            }
        }

        if (backgroundServiceMode) {
            DownloadForegroundService.startDownloadUrls(context, urls, selectedQuality, includeMultiMedia)
            statusMessage = "🚀 已啟動背景通知列下載服務（共 ${urls.size} 條連結）"
            Toast.makeText(context, "背景下載已啟動，可於通知列查看進度", Toast.LENGTH_SHORT).show()
        } else {
            isDownloading = true
            progressValue = 0f
            scope.launch {
                val res = DownloadEngine.downloadUrls(
                    context = context,
                    urls = urls,
                    quality = selectedQuality,
                    includeThreadReplies = includeMultiMedia,
                    onQueueUpdate = { queueTasks = it },
                    onProgress = { pct, msg ->
                        progressValue = (pct / 100f).coerceIn(0f, 1f)
                        statusMessage = msg
                    }
                )
                isDownloading = false
                res.onSuccess { newRecords ->
                    val updated = (newRecords + historyList).distinctBy { it.id }
                    historyList = updated
                    HistoryRepository.saveHistory(context, updated)
                    val okCount = newRecords.count { it.isSuccess }
                    if (okCount > 0 && okCount == newRecords.size && clearUrlOnSuccess) {
                        urlInput = ""
                    }
                    statusMessage = "✅ 完成！成功儲存 $okCount 個項目（Downloads/$customFolderName）"
                }.onFailure { err ->
                    statusMessage = "❌ 下載中止：${err.message}"
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner, autoDetectClipboard) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                historyList = HistoryRepository.loadHistory(context)
                if (autoDetectClipboard && urlInput.isBlank() && activeTabIndex == 0) {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clipText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                    if (clipText.isNotBlank() && DownloadEngine.isSupportedMediaUrl(clipText)) {
                        urlInput = clipText
                        val dupCount = DownloadEngine.checkDuplicates(context, clipText).duplicateItems.size
                        statusMessage = if (dupCount > 0) {
                            "⚠️ 已偵測剪貼簿連結，其中 $dupCount 條你曾經下載過！"
                        } else {
                            "已自動偵測剪貼簿連結，可直接下載或掃描相簿圖片"
                        }
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(incomingSharedText) {
        if (incomingSharedText.isNotBlank()) {
            urlInput = incomingSharedText
            onConsumeSharedText()
            statusMessage = "已從系統分享自動填入連結"
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        uri?.let {
            context.contentResolver.openOutputStream(it)?.use { out ->
                out.write(HistoryRepository.exportFullBackupJson(context, historyList).toByteArray())
            }
            Toast.makeText(context, "已匯出歷史紀錄與去重記憶庫備份", Toast.LENGTH_SHORT).show()
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            try {
                val json = context.contentResolver.openInputStream(it)?.bufferedReader()?.readText() ?: return@let
                val imported = HistoryRepository.importFullBackupJson(context, json)
                val merged = (imported + historyList).distinctBy { rec -> rec.id }
                historyList = merged
                HistoryRepository.saveHistory(context, merged)
                Toast.makeText(context, "已匯入 ${imported.size} 筆紀錄與記憶庫", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                Toast.makeText(context, "匯入失敗：請選擇有效的備份檔", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val cookiesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            runCatching {
                val txt = context.contentResolver.openInputStream(it)?.bufferedReader()?.readText().orEmpty()
                if (txt.isNotBlank()) {
                    HistoryRepository.saveCookiesContent(context, txt)
                    hasCookies = true
                    Toast.makeText(context, "已載入登入 Cookies", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    scannedImageList?.let { candidates ->
        AlbumImagePickerDialog(
            candidates = candidates,
            onDismiss = { scannedImageList = null },
            onConfirmDownload = { chosenImages ->
                scannedImageList = null
                isDownloading = true
                progressValue = 0f
                scope.launch {
                    val res = DownloadEngine.downloadSelectedImages(
                        context = context,
                        selectedItems = chosenImages
                    ) { pct, msg ->
                        progressValue = pct
                        statusMessage = msg
                    }
                    isDownloading = false
                    res.onSuccess { newRecords ->
                        val updated = (newRecords + historyList).distinctBy { it.id }
                        historyList = updated
                        HistoryRepository.saveHistory(context, updated)
                        val okCount = newRecords.count { it.isSuccess }
                        statusMessage = "✅ 相簿圖片下載完成！成功儲存 $okCount 張圖片"
                    }.onFailure { err ->
                        statusMessage = "❌ 圖片下載失敗：${err.message}"
                    }
                }
            }
        )
    }

    duplicateDialogInfo?.let { dupInfo ->
        val firstDup = dupInfo.duplicateItems.first()
        AlertDialog(
            onDismissRequest = { duplicateDialogInfo = null },
            icon = { Icon(Icons.Default.History, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text("喂，你之前下載過呢條 Link 喇！") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "系統永久記憶庫偵測到以下連結曾經下載過（即使你已經將檔案搬去其他資料夾亦已記錄）：",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    dupInfo.duplicateItems.take(3).forEach { (_, oldName, oldTime) ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Text("原檔名：$oldName", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("下載時間：$oldTime", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    if (dupInfo.newUrls.isNotEmpty()) {
                        Text("另外還有 ${dupInfo.newUrls.size} 條未下載過的新連結。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            },
            confirmButton = {
                if (dupInfo.newUrls.isNotEmpty()) {
                    Button(onClick = {
                        val toRun = dupInfo.newUrls
                        duplicateDialogInfo = null
                        triggerVideoOrPostDownload(toRun.joinToString("\n"), bypassDuplicateCheck = true)
                    }) {
                        Text("只下載新連結 (${dupInfo.newUrls.size})")
                    }
                } else {
                    Button(onClick = {
                        duplicateDialogInfo = null
                        statusMessage = "已取消重複下載（原下載時間：${firstDup.third}）"
                    }) {
                        Text("唔下載喇 (關閉)")
                    }
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (dupInfo.newUrls.isNotEmpty()) {
                        TextButton(onClick = {
                            duplicateDialogInfo = null
                            statusMessage = "已取消下載"
                        }) {
                            Text("全部取消")
                        }
                    }
                    TextButton(onClick = {
                        val allUrls = (dupInfo.newUrls + dupInfo.duplicateItems.map { it.first })
                        duplicateDialogInfo = null
                        triggerVideoOrPostDownload(allUrls.joinToString("\n"), bypassDuplicateCheck = true)
                    }) {
                        Text("仍然強制再下載")
                    }
                }
            }
        )
    }

    activeLoginPlatform?.let { targetPlatform ->
        SocialWebViewLoginDialog(
            platform = targetPlatform,
            onDismiss = { activeLoginPlatform = null },
            onLoginSaved = {
                loginRefreshTick++
                activeLoginPlatform = null
            }
        )
    }

    errorDetailDialogText?.let { errLog ->
        AlertDialog(
            onDismissRequest = { errorDetailDialogText = null },
            title = { Text("下載引擎錯誤詳情") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        errLog.ifBlank { "暫無錯誤紀錄；若私人貼文下載失敗，請先於設定登入對應社交平台帳號。" },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("error_log", errLog))
                    Toast.makeText(context, "已複製錯誤詳情", Toast.LENGTH_SHORT).show()
                }) {
                    Text("複製日誌")
                }
            },
            dismissButton = {
                TextButton(onClick = { errorDetailDialogText = null }) {
                    Text("關閉")
                }
            }
        )
    }

    if (showSettingsDialog) {
        var folderInput by remember { mutableStateOf(customFolderName) }
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text("進階設定與空間管理") },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = folderInput,
                        onValueChange = { folderInput = it },
                        label = { Text("Downloads 下的儲存資料夾名稱") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("僅在 Wi-Fi 下執行下載", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text("避免批量影片耗盡流動數據", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = wifiOnly,
                            onCheckedChange = {
                                wifiOnly = it
                                HistoryRepository.setWifiOnly(context, it)
                            }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("自動抓取雙語 SRT 字幕", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text("下載 YouTube / B站影片時一併保存字幕", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = downloadSubtitles,
                            onCheckedChange = {
                                downloadSubtitles = it
                                HistoryRepository.setDownloadSubtitles(context, it)
                            }
                        )
                    }

                    FilledTonalButton(
                        onClick = {
                            val removedCount = HistoryRepository.cleanupOlderThan30Days(context)
                            Toast.makeText(context, "已清理 $removedCount 個超過 30 天的舊檔（防重複記憶仍完整保留）", Toast.LENGTH_LONG).show()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("清理超過 30 天本機舊檔")
                    }

                    HorizontalDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("下載成功後清空網址", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text("完整下載成功才清空；失敗時保留連結方便重試", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = clearUrlOnSuccess,
                            onCheckedChange = {
                                clearUrlOnSuccess = it
                                HistoryRepository.setClearUrlOnSuccess(context, it)
                            }
                        )
                    }

                    HorizontalDivider()

                    Text("內置社交平台帳號登入（免匯出 Cookies）", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(
                        "登入狀態僅存於本機，自動套用至私人貼文影片、縮圖勾選與單一 PDF 轉換。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    key(loginRefreshTick) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            HistoryRepository.SocialLoginPlatform.entries.forEach { sp ->
                                val loggedIn = HistoryRepository.hasPlatformLogin(context, sp)
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            "${sp.displayName}：${if (loggedIn) "✅ 已有本機登入狀態" else "未登入（僅限公開內容）"}",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            FilledTonalButton(
                                                onClick = { activeLoginPlatform = sp },
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("${sp.displayName} 登入管理", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            if (loggedIn) {
                                                OutlinedButton(
                                                    onClick = {
                                                        val cm = CookieManager.getInstance()
                                                        sp.domains.forEach { dom ->
                                                            val u = "https://${dom.removePrefix(".")}"
                                                            val existing = cm.getCookie(u).orEmpty()
                                                            existing.split(";").forEach { kv ->
                                                                val k = kv.substringBefore("=").trim()
                                                                if (k.isNotEmpty()) {
                                                                    cm.setCookie(u, "$k=; Max-Age=0")
                                                                }
                                                            }
                                                        }
                                                        cm.flush()
                                                        HistoryRepository.clearPlatformLogin(context, sp)
                                                        loginRefreshTick++
                                                        Toast.makeText(context, "已清除 ${sp.displayName} 登入狀態", Toast.LENGTH_SHORT).show()
                                                    }
                                                ) {
                                                    Text("清除")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider()

                    OutlinedButton(
                        onClick = { errorDetailDialogText = HistoryRepository.getLastErrorLog(context) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("查看最近一次錯誤詳情")
                    }

                    Text("進階：手動匯入 Cookies.txt（如 DMM 等其他網站）", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { cookiesLauncher.launch(arrayOf("text/plain", "*/*")) }) {
                            Text(if (hasCookies) "更換 Cookies.txt" else "匯入 Cookies.txt")
                        }
                        if (hasCookies) {
                            OutlinedButton(onClick = {
                                HistoryRepository.clearCookies(context)
                                hasCookies = false
                            }) {
                                Text("清除")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    HistoryRepository.setCustomFolderName(context, folderInput)
                    customFolderName = HistoryRepository.getCustomFolderName(context)
                    showSettingsDialog = false
                }) {
                    Text("儲存設定")
                }
            }
        )
    }

    val filteredHistory = remember(historyList, searchQuery, selectedPlatformFilter) {
        historyList.filter { item ->
            val matchPlatform = when (selectedPlatformFilter) {
                "全部" -> true
                "失敗項目" -> !item.isSuccess
                else -> item.platform.equals(selectedPlatformFilter, ignoreCase = true)
            }
            val matchQuery = searchQuery.isBlank() ||
                    item.fileName.contains(searchQuery, ignoreCase = true) ||
                    item.platform.contains(searchQuery, ignoreCase = true) ||
                    item.sourceUrl.contains(searchQuery, ignoreCase = true)
            matchPlatform && matchQuery
        }
    }

    val historyHeaderContent: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("下載紀錄 (${historyList.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (selectionMode) {
                        TextButton(onClick = {
                            val remaining = historyList.filterNot { it.id in selectedIds }
                            historyList = remaining
                            HistoryRepository.saveHistory(context, remaining)
                            selectedIds = emptySet()
                            selectionMode = false
                            Toast.makeText(context, "已刪除選取紀錄（永久防重複記憶仍保留）", Toast.LENGTH_SHORT).show()
                        }) {
                            Text("刪除 (${selectedIds.size})", color = MaterialTheme.colorScheme.error)
                        }
                        TextButton(onClick = {
                            selectionMode = false
                            selectedIds = emptySet()
                        }) {
                            Text("取消")
                        }
                    } else {
                        IconButton(onClick = { selectionMode = true }) {
                            Icon(Icons.Default.Checklist, contentDescription = "多選刪除")
                        }
                        TextButton(onClick = { exportLauncher.launch("MediaVault_v1.6.0_Backup.json") }) {
                            Text("匯出")
                        }
                        TextButton(onClick = { importLauncher.launch(arrayOf("application/json")) }) {
                            Text("匯入")
                        }
                    }
                }
            }

            val filterTabs = listOf("全部", "失敗項目", "PDF合集", "Threads", "TikTok", "MixChannel", "Instagram", "Facebook", "YouTube", "DMM", "WebAlbum", "X (Twitter)", "小紅書", "Bilibili")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                filterTabs.forEach { tab ->
                    FilterChip(
                        selected = selectedPlatformFilter == tab,
                        onClick = { selectedPlatformFilter = tab },
                        label = { Text(tab, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                singleLine = true,
                placeholder = { Text("搜尋檔名、PDF、平台或連結...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) }
            )
        }
    }

    val historyItemContent: @Composable (DownloadRecord) -> Unit = { item ->
        val isChecked = item.id in selectedIds
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 1.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clickable {
                    if (selectionMode) {
                        selectedIds = if (isChecked) selectedIds - item.id else selectedIds + item.id
                    }
                }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (selectionMode) {
                    Checkbox(
                        checked = isChecked,
                        onCheckedChange = { checked ->
                            selectedIds = if (checked) selectedIds + item.id else selectedIds - item.id
                        }
                    )
                } else {
                    MediaThumbnailBox(filePath = item.filePath, platform = item.platform)
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "[${item.platform}] · ${item.quality}${if (item.fileSizeText.isNotBlank()) " · ${item.fileSizeText}" else ""}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (item.isSuccess) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        item.fileName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        if (item.isSuccess) item.timestamp else item.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // 一鍵複製原連結
                if (item.sourceUrl.isNotBlank()) {
                    IconButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("url", item.sourceUrl))
                        Toast.makeText(context, "已複製原連結", Toast.LENGTH_SHORT).show()
                    }) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "複製連結", modifier = Modifier.size(19.dp))
                    }
                }

                if (!item.isSuccess) {
                    IconButton(onClick = {
                        triggerVideoOrPostDownload(item.sourceUrl, bypassDuplicateCheck = true)
                    }) {
                        Icon(Icons.Default.Refresh, contentDescription = "重試下載", tint = MaterialTheme.colorScheme.error)
                    }
                } else {
                    IconButton(onClick = { openOrShareMediaFile(context, item.filePath, asShare = true) }) {
                        Icon(Icons.Default.Share, contentDescription = "分享檔案")
                    }

                    IconButton(onClick = { openOrShareMediaFile(context, item.filePath, asShare = false) }) {
                        Icon(
                            imageVector = if (item.filePath.endsWith(".pdf", true)) Icons.Default.PictureAsPdf else Icons.Default.PlayCircleOutline,
                            contentDescription = "開啟檔案",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }

    val controlSectionContent: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            PrimaryTabRow(
                selectedTabIndex = activeTabIndex,
                containerColor = MaterialTheme.colorScheme.surface
            ) {
                Tab(
                    selected = activeTabIndex == 0,
                    onClick = { activeTabIndex = 0 },
                    text = { Text("影音／批量下載", maxLines = 1) },
                    icon = { Icon(Icons.Default.VideoLibrary, contentDescription = null) }
                )
                Tab(
                    selected = activeTabIndex == 1,
                    onClick = { activeTabIndex = 1 },
                    text = { Text("相簿／漫畫轉 PDF", maxLines = 1) },
                    icon = { Icon(Icons.Default.PictureAsPdf, contentDescription = null) }
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf("Threads", "TikTok", "MixChannel", "IG Reels", "YT Shorts", "DMM", "縮圖勾選", "單一PDF合集").forEach { cap ->
                    SuggestionChip(
                        onClick = { if (cap == "單一PDF合集") activeTabIndex = 1 },
                        label = { Text(cap, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }

            if (activeTabIndex == 1) {
                PdfAlbumConverterPane(
                    onPdfCreated = { pdfRecord ->
                        val updated = listOf(pdfRecord) + historyList
                        historyList = updated
                        HistoryRepository.saveHistory(context, updated)
                    },
                    onStatusUpdate = { statusMessage = it }
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                value = urlInput,
                                onValueChange = { urlInput = it },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                label = { Text("貼上網址或含多條影片的對話內容") },
                                placeholder = { Text("支援 Threads 多影片串文、TikTok、MixChannel、IG、FB、YT、DMM...") },
                                minLines = 3,
                                maxLines = 5
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        val clipText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                                        if (clipText.isNotBlank()) {
                                            urlInput = clipText
                                            val check = DownloadEngine.checkDuplicates(context, clipText)
                                            statusMessage = if (check.duplicateItems.isNotEmpty()) {
                                                "⚠️ 注意：偵測到 ${check.duplicateItems.size} 條網址曾經下載過！"
                                            } else {
                                                "已貼上內容（偵測到 ${check.newUrls.size} 組新網址）"
                                            }
                                        } else {
                                            Toast.makeText(context, "剪貼簿目前沒有文字", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("貼上", maxLines = 1)
                                }

                                OutlinedButton(
                                    onClick = {
                                        urlInput = ""
                                        progressValue = 0f
                                        queueTasks = emptyList()
                                        statusMessage = "已清除輸入內容"
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(0.9f)
                                ) {
                                    Icon(Icons.Default.Clear, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("清除", maxLines = 1)
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { triggerVideoOrPostDownload(urlInput, bypassDuplicateCheck = false) },
                                    enabled = !isDownloading && !isScanningImages,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(1.1f)
                                ) {
                                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (isDownloading) "下載中..." else "立即下載", maxLines = 1)
                                }

                                FilledTonalButton(
                                    onClick = {
                                        if (urlInput.isBlank()) {
                                            Toast.makeText(context, "請先貼上相簿或網頁網址", Toast.LENGTH_SHORT).show()
                                            return@FilledTonalButton
                                        }
                                        isScanningImages = true
                                        statusMessage = "🔍 正在掃描網頁圖片縮圖..."
                                        scope.launch {
                                            val scanRes = DownloadEngine.scanImagesFromWebPage(context, urlInput) { msg -> statusMessage = msg }
                                            isScanningImages = false
                                            scanRes.onSuccess { list ->
                                                scannedImageList = list
                                                statusMessage = "✅ 掃描到 ${list.size} 張圖片，可全選或逐格勾選"
                                            }.onFailure { err ->
                                                statusMessage = "⚠️ ${err.message}"
                                            }
                                        }
                                    },
                                    enabled = !isDownloading && !isScanningImages,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(1.1f)
                                ) {
                                    Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (isScanningImages) "掃描中..." else "縮圖勾選", maxLines = 1)
                                }
                            }
                        }
                    }

                    if (queueTasks.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            tonalElevation = 1.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("任務佇列 (${queueTasks.size} 項)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                queueTasks.forEachIndexed { i, task ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            "${i + 1}. [${task.platform}] ${task.url}",
                                            modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            task.status.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = when (task.status) {
                                                QueueItemStatus.DONE -> Color(0xFF16A34A)
                                                QueueItemStatus.FAILED -> MaterialTheme.colorScheme.error
                                                else -> MaterialTheme.colorScheme.primary
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("解像度（預設最高畫質）", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                QualityOption.entries.forEach { option ->
                                    FilterChip(
                                        selected = selectedQuality == option,
                                        onClick = { selectedQuality = option },
                                        shape = RoundedCornerShape(10.dp),
                                        label = { Text(option.label) }
                                    )
                                }
                            }

                            HorizontalDivider()

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("一併下載對話／串文內全部影片", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                    Text("貼文內含多條影片（如 5 條片）一次抓齊", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(checked = includeMultiMedia, onCheckedChange = { includeMultiMedia = it })
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("返回 App 自動偵測剪貼簿連結", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                    Text("自動帶入連結並檢查是否已下載過", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(
                                    checked = autoDetectClipboard,
                                    onCheckedChange = {
                                        autoDetectClipboard = it
                                        HistoryRepository.setAutoDetectClipboard(context, it)
                                    }
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("使用背景通知列服務下載", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                    Text("適合超長影片背景續傳", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(checked = backgroundServiceMode, onCheckedChange = { backgroundServiceMode = it })
                            }
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isDownloading || isScanningImages) {
                        LinearProgressIndicator(progress = { progressValue }, modifier = Modifier.fillMaxWidth())
                    }
                    Text(statusMessage, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.DownloadForOffline, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        }
                        Spacer(Modifier.width(8.dp))
                        Text("MediaVault 下載王", fontWeight = FontWeight.Bold, maxLines = 1)
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = "v1.7.4",
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { showSettingsDialog = true }) {
                        Icon(Icons.Default.Settings, contentDescription = "進階設定")
                    }
                    IconButton(onClick = {
                        Toast.makeText(context, "正在檢查並更新解析引擎...", Toast.LENGTH_SHORT).show()
                        scope.launch {
                            statusMessage = "正在更新最新解析引擎..."
                            val resMsg = DownloadEngine.updateEngine(context)
                            statusMessage = resMsg
                            Toast.makeText(context, resMsg, Toast.LENGTH_SHORT).show()
                        }
                    }) {
                        Icon(Icons.Default.SystemUpdateAlt, contentDescription = "更新解析引擎")
                    }
                    IconButton(onClick = {
                        val next = when (themeMode) {
                            AppThemeMode.SYSTEM -> AppThemeMode.DARK
                            AppThemeMode.DARK -> AppThemeMode.LIGHT
                            AppThemeMode.LIGHT -> AppThemeMode.SYSTEM
                        }
                        onThemeChange(next)
                    }) {
                        Icon(Icons.Default.Brightness6, contentDescription = "切換主題")
                    }
                }
            )
        }
    ) { innerPadding ->
        if (isExpandedScreen) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                LazyColumn(
                    modifier = Modifier
                        .weight(1.05f)
                        .fillMaxHeight()
                ) {
                    item { controlSectionContent() }
                }
                VerticalDivider()
                LazyColumn(
                    modifier = Modifier
                        .weight(0.95f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    item { historyHeaderContent() }
                    items(filteredHistory, key = { it.id }) { item ->
                        historyItemContent(item)
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                item { controlSectionContent() }
                item { historyHeaderContent() }
                items(filteredHistory, key = { it.id }) { item ->
                    historyItemContent(item)
                }
            }
        }
    }
}
