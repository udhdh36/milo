package com.nexusai.app.core

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.ColorDrawable
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.TextUtils
import android.util.LruCache
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.AttachmentUploadStatus
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.runtime.MiloRemoteClient
import com.nexusai.app.state.AppStore
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Thumbnail decoding cache, local media persistence, remote daemon fetch/cache,
 * built-in file preview, and 120Hz full-screen pinch-to-zoom / aspect-preserving video viewer.
 */
object AttachmentMediaPreview {

    private const val MAX_COPY_BYTES = 512L * 1024L * 1024L
    private val TEXT_PREVIEW_EXTS = setOf(
        "txt", "md", "markdown", "json", "yaml", "yml", "xml", "csv", "tsv", "log",
        "kt", "kts", "java", "swift", "go", "py", "js", "ts", "tsx", "jsx", "rs",
        "c", "cc", "cpp", "h", "hpp", "sh", "zsh", "bash", "sql", "html", "css", "toml", "ini", "env",
    )
    private val VIDEO_EXTS = setOf("mp4", "mov", "m4v", "webm", "mkv", "avi", "3gp", "mpeg", "mpg")
    private val IMAGE_EXTS = setOf("png", "jpg", "jpeg", "gif", "webp", "heic", "heif", "bmp", "tiff", "tif")

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val decodeExecutor = Executors.newFixedThreadPool(3)
    private val downloadLocks = ConcurrentHashMap<String, Any>()
    private val durationCache = ConcurrentHashMap<String, String>()

    private val maxCacheBytes = 24 * 1024 * 1024
    private val bitmapCache by lazy {
        object : LruCache<String, Bitmap>(maxCacheBytes) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
        }
    }

    fun isVisualMedia(att: ComposerAttachment): Boolean {
        val hasLocation = !att.uriString.isNullOrBlank() || !att.remotePath.isNullOrBlank()
        if (!hasLocation) return false
        if (att.kind == AttachmentKind.IMAGE || att.kind == AttachmentKind.CAMERA_PHOTO || att.kind == AttachmentKind.VIDEO) {
            return true
        }
        val ext = att.inferredExtension().lowercase(Locale.US)
        return ext in IMAGE_EXTS || ext in VIDEO_EXTS
    }

    fun isVideoAttachment(att: ComposerAttachment): Boolean {
        if (att.kind == AttachmentKind.VIDEO) return true
        if (att.mimeType?.lowercase(Locale.US)?.startsWith("video/") == true) return true
        return att.inferredExtension().lowercase(Locale.US) in VIDEO_EXTS
    }

    private fun directorySizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.listFiles()?.forEach { child ->
            total += if (child.isDirectory) directorySizeBytes(child) else child.length()
        }
        return total
    }

    private fun deleteDirectoryContents(dir: File) {
        if (!dir.exists()) return
        dir.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                deleteDirectoryContents(child)
            }
            runCatching { child.delete() }
        }
    }

    fun computeCachedMediaBytes(context: Context?): Long {
        if (context == null) return 0L
        return try {
            val pickedDir = File(context.cacheDir, "picked_media")
            val remoteDir = File(context.filesDir, "remote_attachments")
            directorySizeBytes(pickedDir) + directorySizeBytes(remoteDir)
        } catch (_: Throwable) {
            0L
        }
    }

    fun clearDiskAndMemoryCache(context: Context?) {
        try {
            bitmapCache.evictAll()
            durationCache.clear()
        } catch (_: Throwable) {
        }
        if (context == null) return
        try {
            deleteDirectoryContents(File(context.cacheDir, "picked_media"))
            deleteDirectoryContents(File(context.filesDir, "remote_attachments"))
        } catch (_: Throwable) {
        }
    }

    private fun allowedMediaRoots(context: Context): List<File> = listOf(
        File(context.filesDir, "attachments"),
        File(context.filesDir, "remote_attachments"),
        File(context.cacheDir, "picked_media"),
    )

    fun isAllowedShareableFile(context: Context, file: File): Boolean {
        return runCatching {
            val canon = file.canonicalPath
            allowedMediaRoots(context).any { root ->
                val rootCanon = root.canonicalPath
                canon.startsWith(rootCanon + File.separator)
            }
        }.getOrDefault(false)
    }

    private fun currentServerCacheBucket(): String {
        val raw = MiloRemoteClient.currentServerId?.trim().orEmpty()
        if (raw.isEmpty()) return "default"
        val safe = raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(48)
        return safe.ifEmpty { "default" }
    }

    private fun extractCandidateFileName(rawPathOrUri: String?, fallbackName: String): String {
        val clean = rawPathOrUri?.substringBefore('?')?.trim().orEmpty()
        val lastSeg = clean.substringAfterLast('/').trim()
        if (lastSeg.isNotEmpty() && lastSeg != "." && lastSeg != ".." && !lastSeg.startsWith(".part_")) {
            return lastSeg
        }
        return fallbackName.trim().ifEmpty { "attachment" }.replace('/', '_')
    }

    fun resolveLocalFile(context: Context, att: ComposerAttachment): File? {
        for (cand in listOf(att.uriString, att.remotePath)) {
            val raw = cand?.trim().orEmpty()
            if (raw.isEmpty() || raw.startsWith("/v1/attachments/") || raw.startsWith("http://") || raw.startsWith("https://")) continue
            val u = runCatching { Uri.parse(raw) }.getOrNull()
            val candidateFile = when {
                u?.scheme == "file" && !u.path.isNullOrBlank() -> File(u.path!!)
                raw.startsWith("/") -> File(raw)
                else -> null
            }
            if (candidateFile != null &&
                isAllowedShareableFile(context, candidateFile) &&
                candidateFile.exists() &&
                candidateFile.isFile &&
                candidateFile.length() > 0L
            ) {
                return candidateFile
            }
        }
        val remoteRoot = File(context.filesDir, "remote_attachments")
        val serverDir = File(remoteRoot, currentServerCacheBucket())
        val webDir = File(remoteRoot, "web")
        for (cand in listOf(att.remotePath, att.uriString)) {
            val raw = cand?.trim().orEmpty()
            if (raw.isEmpty()) continue
            // External web URLs are cached under remote_attachments/web/web_<hash>.<ext>.
            if ((raw.startsWith("http://") || raw.startsWith("https://")) && !raw.contains("/v1/attachments/")) {
                val ext = raw.substringBefore('?').substringAfterLast('.', "").takeIf { it.length in 1..6 } ?: "bin"
                val webFile = File(webDir, "web_${(raw.hashCode().toLong() and 0xFFFFFFFFL).toString(16)}.$ext")
                if (isAllowedShareableFile(context, webFile) && webFile.exists() && webFile.isFile && webFile.length() > 0L) {
                    return webFile
                }
                continue
            }
            val name = extractCandidateFileName(cand, att.name)
            val scopedRemote = File(serverDir, name)
            if (isAllowedShareableFile(context, scopedRemote) && scopedRemote.exists() && scopedRemote.isFile && scopedRemote.length() > 0L) {
                return scopedRemote
            }
            val remoteFile = File(remoteRoot, name)
            if (isAllowedShareableFile(context, remoteFile) && remoteFile.exists() && remoteFile.isFile && remoteFile.length() > 0L) {
                return remoteFile
            }
            val attachFile = File(File(context.filesDir, "attachments"), name)
            if (isAllowedShareableFile(context, attachFile) && attachFile.exists() && attachFile.isFile && attachFile.length() > 0L) {
                return attachFile
            }
            val pickedFile = File(File(context.cacheDir, "picked_media"), name)
            if (isAllowedShareableFile(context, pickedFile) && pickedFile.exists() && pickedFile.isFile && pickedFile.length() > 0L) {
                return pickedFile
            }
        }
        return null
    }

    fun resolveOrDownloadFileBlocking(
        context: Context,
        att: ComposerAttachment,
        cancelFlag: AtomicBoolean? = null,
        onProgress: ((receivedBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): File? {
        resolveLocalFile(context, att)?.let { existing ->
            onProgress?.invoke(existing.length(), existing.length())
            return existing
        }
        val candidates = listOfNotNull(att.remotePath, att.uriString)
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("content://") }
        val bucket = currentServerCacheBucket()
        for (cand in candidates) {
            if (cancelFlag?.get() == true) return null
            val isExternalHttp = (cand.startsWith("http://") || cand.startsWith("https://")) && !cand.contains("/v1/attachments/")
            val fileName = if (isExternalHttp) {
                val ext = cand.substringBefore('?').substringAfterLast('.', "").takeIf { it.length in 1..6 } ?: "bin"
                "web_${(cand.hashCode().toLong() and 0xFFFFFFFFL).toString(16)}.$ext"
            } else {
                extractCandidateFileName(cand, att.name)
            }
            val subDirName = if (isExternalHttp) "web" else bucket
            val lockObj = downloadLocks.computeIfAbsent("$subDirName/$fileName") { Any() }
            synchronized(lockObj) {
                resolveLocalFile(context, att)?.let { existing ->
                    onProgress?.invoke(existing.length(), existing.length())
                    return existing
                }
                val dir = File(File(context.filesDir, "remote_attachments"), subDirName).apply { mkdirs() }
                val dest = File(dir, fileName)
                if (!isAllowedShareableFile(context, dest)) return null
                if (dest.exists() && dest.length() > 0L) {
                    onProgress?.invoke(dest.length(), dest.length())
                    return dest
                }
                if (MiloRemoteClient.downloadAttachmentToFileBlocking(
                        context = context,
                        downloadPathOrName = cand,
                        destFile = dest,
                        cancelFlag = cancelFlag,
                        onProgress = onProgress,
                    ) && dest.exists() && dest.length() > 0L
                ) {
                    return dest
                }
            }
        }
        return null
    }

    /** Saves a local/downloaded attachment to the user's Gallery (images/videos) or Downloads folder. */
    fun saveAttachmentToDeviceBlocking(context: Context, file: File, att: ComposerAttachment): Pair<Boolean, String> {
        if (!file.exists() || !file.isFile || file.length() <= 0L) {
            return false to "文件不存在，无法保存"
        }
        val safeName = att.name.trim()
            .replace('/', '_')
            .replace('\\', '_')
            .replace("..", "_")
            .ifEmpty { file.name }
        val isVideo = isVideoAttachment(att)
        val isImage = !isVideo && isVisualMedia(att)
        val mime = resolveMimeType(file, att).takeIf { it != "*/*" } ?: when {
            isVideo -> "video/mp4"
            isImage -> "image/jpeg"
            else -> "application/octet-stream"
        }
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val (collection, relPath, destLabel) = when {
                    isImage -> Triple(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        "${Environment.DIRECTORY_PICTURES}/Milo",
                        "已保存到相册 (Pictures/Milo)",
                    )
                    isVideo -> Triple(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        "${Environment.DIRECTORY_MOVIES}/Milo",
                        "已保存到相册 (Movies/Milo)",
                    )
                    else -> Triple(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        "${Environment.DIRECTORY_DOWNLOADS}/Milo",
                        "已保存到下载目录 (Download/Milo)",
                    )
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(collection, values)
                    ?: return@runCatching false to "无法创建系统保存条目"
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        FileInputStream(file).use { inp ->
                            inp.copyTo(out, 64 * 1024)
                            out.flush()
                        }
                    } ?: return@runCatching false to "无法写入目标文件"
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    true to destLabel
                } catch (t: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw t
                }
            } else {
                val baseType = when {
                    isImage -> Environment.DIRECTORY_PICTURES
                    isVideo -> Environment.DIRECTORY_MOVIES
                    else -> Environment.DIRECTORY_DOWNLOADS
                }
                val dir = File(context.getExternalFilesDir(baseType), "Milo").apply { mkdirs() }
                val dest = File(dir, "${System.currentTimeMillis()}_$safeName")
                FileInputStream(file).use { inp ->
                    FileOutputStream(dest).use { out ->
                        inp.copyTo(out, 64 * 1024)
                        out.flush()
                    }
                }
                true to "已保存到 ${dest.name}"
            }
        }.getOrElse { false to "保存失败：${it.message ?: "未知错误"}" }
    }

    private fun resolveMimeType(file: File?, att: ComposerAttachment): String {
        val explicit = att.mimeType?.trim()?.takeIf { it.isNotEmpty() && it != "application/octet-stream" }
        if (explicit != null) return explicit
        val ext = (file?.extension?.takeIf { it.isNotEmpty() } ?: att.inferredExtension()).lowercase(Locale.US)
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        return when {
            ext in VIDEO_EXTS -> "video/*"
            ext in IMAGE_EXTS -> "image/*"
            ext == "pdf" -> "application/pdf"
            ext in TEXT_PREVIEW_EXTS -> "text/plain"
            else -> "*/*"
        }
    }

    fun openAttachmentExternally(context: Context, att: ComposerAttachment): Boolean {
        val local = resolveLocalFile(context, att)
        val raw = att.uriString?.takeIf { it.isNotBlank() }
        if (local == null && raw == null) return false
        return try {
            val contentUri = when {
                local != null && isAllowedShareableFile(context, local) ->
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", local)
                raw != null && raw.startsWith("content://") -> Uri.parse(raw)
                else -> return false
            }
            val mime = resolveMimeType(local, att).takeIf { it != "*/*" }
                ?: context.contentResolver.getType(contentUri)
                ?: "*/*"
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun openOrPreviewAttachment(
        context: Context,
        att: ComposerAttachment,
        siblingVisuals: List<ComposerAttachment> = listOf(att),
    ) {
        if (isVisualMedia(att)) {
            val visuals = siblingVisuals.filter { isVisualMedia(it) }.ifEmpty { listOf(att) }
            val idx = visuals.indexOfFirst { it.id == att.id }.coerceAtLeast(0)
            showFullScreenViewer(context, visuals, idx)
            return
        }
        val activity = context.findActivity()
        val localNow = resolveLocalFile(context, att)
        if (localNow != null) {
            openResolvedFileOrPreview(activity ?: context, localNow, att)
            return
        }
        if (activity != null && !activity.isDestroyed) {
            showFileDownloadDialog(activity, att)
            return
        }
        Toast.makeText(context, "正在准备文件「${att.name}」…", Toast.LENGTH_SHORT).show()
        val appCtx = context.applicationContext
        decodeExecutor.execute {
            val fetched = resolveOrDownloadFileBlocking(appCtx, att)
            mainHandler.post {
                if (fetched != null) {
                    openResolvedFileOrPreview(appCtx, fetched, att)
                } else if (!openAttachmentExternally(appCtx, att)) {
                    Toast.makeText(appCtx, "无法下载或读取文件：${att.name}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun showFileDownloadDialog(activity: Activity, att: ComposerAttachment) {
        val p = AppStore.palette
        val cancelFlag = AtomicBoolean(false)
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            isIndeterminate = true
            progressTintList = ColorStateList.valueOf(p.accent)
            indeterminateTintList = ColorStateList.valueOf(p.accent)
        }
        val statusTv = TextView(activity).apply {
            text = "正在连接宿主机下载…"
            textSize = 13f
            typeface = fontRegular
            setTextColor(p.textSecondary)
        }
        val dialog = ComponentDialog(activity).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(activity.dp(20f), activity.dp(18f), activity.dp(20f), activity.dp(16f))
                background = roundedBg(p.bgElevated, activity.dpF(18f), activity.dp(0.75f).coerceAtLeast(1), p.borderStrong)
                addView(
                    TextView(activity).apply {
                        text = "下载「${att.name}」"
                        textSize = 15.5f
                        typeface = fontSemibold
                        setTextColor(p.textPrimary)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.MIDDLE
                    },
                )
                addView(
                    statusTv,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = activity.dp(8f)
                    },
                )
                addView(
                    progressBar,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(8f)).apply {
                        topMargin = activity.dp(12f)
                    },
                )
                val cancelBtn = TextView(activity).apply {
                    text = "取消下载"
                    textSize = 14f
                    typeface = fontMedium
                    setTextColor(p.textSecondary)
                    gravity = Gravity.CENTER
                    setPadding(activity.dp(16f), activity.dp(10f), activity.dp(16f), activity.dp(10f))
                    background = roundedBg(p.bgSurface, activity.dpF(12f), activity.dp(0.75f).coerceAtLeast(1), p.border)
                    setOnClickListener {
                        cancelFlag.set(true)
                        dismiss()
                    }
                }
                addView(
                    cancelBtn,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = activity.dp(14f)
                    },
                )
            }
            setContentView(card)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window?.setLayout((activity.resources.displayMetrics.widthPixels * 0.86f).roundToInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnCancelListener { cancelFlag.set(true) }
        }
        dialog.show()
        val appCtx = activity.applicationContext
        decodeExecutor.execute {
            val fetched = resolveOrDownloadFileBlocking(
                context = appCtx,
                att = att,
                cancelFlag = cancelFlag,
            ) { received, total ->
                mainHandler.post {
                    if (!dialog.isShowing) return@post
                    if (total > 0L) {
                        progressBar.isIndeterminate = false
                        val pct = ((received * 100L) / total).toInt().coerceIn(0, 100)
                        progressBar.progress = pct
                        statusTv.text = "$pct% · ${ComposerAttachment.formatByteCount(received)} / ${ComposerAttachment.formatByteCount(total)}"
                    } else {
                        statusTv.text = "已下载 ${ComposerAttachment.formatByteCount(received)}"
                    }
                }
            }
            mainHandler.post {
                if (dialog.isShowing) runCatching { dialog.dismiss() }
                if (cancelFlag.get() || activity.isDestroyed) return@post
                if (fetched != null) {
                    openResolvedFileOrPreview(activity, fetched, att)
                } else if (!openAttachmentExternally(activity, att)) {
                    Toast.makeText(activity, "无法下载或读取文件：${att.name}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun openResolvedFileOrPreview(context: Context, file: File, att: ComposerAttachment) {
        val ext = file.extension.lowercase(Locale.US).ifEmpty { att.inferredExtension().lowercase(Locale.US) }
        val isTextLike = ext in TEXT_PREVIEW_EXTS ||
            (att.mimeType?.startsWith("text/") == true) ||
            (att.mimeType?.contains("json") == true) ||
            (att.mimeType?.contains("xml") == true)
        val activity = context.findActivity()
        if (isTextLike && activity != null && !activity.isDestroyed && file.length() <= 512L * 1024L) {
            decodeExecutor.execute {
                val snippet = runCatching {
                    FileInputStream(file).use { inp ->
                        val maxRead = min(file.length(), 256L * 1024L).toInt()
                        val buf = ByteArray(maxRead)
                        var off = 0
                        while (off < maxRead) {
                            val n = inp.read(buf, off, maxRead - off)
                            if (n <= 0) break
                            off += n
                        }
                        String(buf, 0, off, StandardCharsets.UTF_8)
                    }
                }.getOrNull()
                mainHandler.post {
                    if (activity.isDestroyed) return@post
                    if (snippet != null) {
                        showTextFilePreviewDialog(activity, file, att, snippet)
                    } else if (!openAttachmentExternally(activity, att.copy(uriString = Uri.fromFile(file).toString()))) {
                        Toast.makeText(activity, "无法打开文件：${att.name}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            return
        }
        val opened = openAttachmentExternally(context, att.copy(uriString = Uri.fromFile(file).toString()))
        if (!opened) {
            Toast.makeText(context, "未找到可打开 .${ext.ifBlank { "bin" }} 文件的应用", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showTextFilePreviewDialog(
        activity: Activity,
        file: File,
        att: ComposerAttachment,
        content: String,
    ) {
        val p = AppStore.palette
        val dialog = object : ComponentDialog(activity) {
            override fun onCreate(savedInstanceState: Bundle?) {
                requestWindowFeature(Window.FEATURE_NO_TITLE)
                super.onCreate(savedInstanceState)
                val root = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(p.bgSurface)
                }
                val topBar = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(activity.dp(16f), activity.dp(14f), activity.dp(16f), activity.dp(12f))
                }
                val titleCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                titleCol.addView(
                    TextView(activity).apply {
                        text = att.name
                        textSize = 15.5f
                        typeface = fontSemibold
                        setTextColor(p.textPrimary)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.MIDDLE
                    },
                )
                val meta = listOfNotNull(
                    att.inferredExtension(),
                    att.formattedSizeLabel() ?: "${max(1L, file.length() / 1024L)} KB",
                ).joinToString(" · ")
                titleCol.addView(
                    TextView(activity).apply {
                        text = meta
                        textSize = 12f
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                    },
                )
                topBar.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8f) })

                val saveBtn = TextView(activity).apply {
                    text = "保存"
                    textSize = 13f
                    typeface = fontMedium
                    setTextColor(p.accent)
                    setPadding(activity.dp(10f), activity.dp(7f), activity.dp(10f), activity.dp(7f))
                    background = roundedBg(p.bgElevated, activity.dpF(14f), activity.dp(0.75f).coerceAtLeast(1), p.border)
                    setOnClickListener {
                        decodeExecutor.execute {
                            val (_, msg) = saveAttachmentToDeviceBlocking(activity.applicationContext, file, att)
                            mainHandler.post {
                                if (!activity.isDestroyed) Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                topBar.addView(saveBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = activity.dp(6f) })

                val shareFileBtn = TextView(activity).apply {
                    text = "分享"
                    textSize = 13f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                    setPadding(activity.dp(10f), activity.dp(7f), activity.dp(10f), activity.dp(7f))
                    background = roundedBg(p.bgElevated, activity.dpF(14f), activity.dp(0.75f).coerceAtLeast(1), p.border)
                    setOnClickListener {
                        val contentUri = runCatching {
                            FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
                        }.getOrNull()
                        if (contentUri != null) {
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = resolveMimeType(file, att)
                                putExtra(Intent.EXTRA_STREAM, contentUri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            runCatching { activity.startActivity(Intent.createChooser(sendIntent, "分享文件")) }
                                .onFailure { Toast.makeText(activity, "未找到可用的分享应用", Toast.LENGTH_SHORT).show() }
                        }
                    }
                }
                topBar.addView(shareFileBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = activity.dp(6f) })

                val extBtn = TextView(activity).apply {
                    text = "外部打开"
                    textSize = 13f
                    typeface = fontMedium
                    setTextColor(p.accent)
                    setPadding(activity.dp(10f), activity.dp(7f), activity.dp(10f), activity.dp(7f))
                    background = roundedBg(p.bgElevated, activity.dpF(14f), activity.dp(0.75f).coerceAtLeast(1), p.border)
                    setOnClickListener {
                        if (!openAttachmentExternally(activity, att.copy(uriString = Uri.fromFile(file).toString()))) {
                            Toast.makeText(activity, "未找到外部应用", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                topBar.addView(extBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = activity.dp(6f) })

                val closeBtn = TextView(activity).apply {
                    text = "关闭"
                    textSize = 13f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                    setPadding(activity.dp(12f), activity.dp(7f), activity.dp(12f), activity.dp(7f))
                    background = roundedBg(p.bgElevated, activity.dpF(14f), activity.dp(0.75f).coerceAtLeast(1), p.border)
                    setOnClickListener { dismiss() }
                }
                topBar.addView(closeBtn)
                root.addView(topBar)
                root.addView(View(activity).apply { setBackgroundColor(p.border) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(0.75f).coerceAtLeast(1)))

                val scroll = ScrollView(activity).apply {
                    setPadding(activity.dp(16f), activity.dp(14f), activity.dp(16f), activity.dp(20f))
                }
                scroll.addView(
                    TextView(activity).apply {
                        text = content
                        textSize = 13f
                        typeface = android.graphics.Typeface.MONOSPACE
                        setTextColor(p.textPrimary)
                        setTextIsSelectable(true)
                        setLineSpacing(activity.dpF(4f), 1f)
                    },
                )
                root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
                ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
                    val top = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()).top
                    val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                    topBar.setPadding(activity.dp(16f), top + activity.dp(14f), activity.dp(16f), activity.dp(12f))
                    scroll.setPadding(activity.dp(16f), activity.dp(14f), activity.dp(16f), nav + activity.dp(20f))
                    insets
                }
                setContentView(root)
                window?.apply {
                    WindowCompat.setDecorFitsSystemWindows(this, false)
                    setBackgroundDrawable(ColorDrawable(p.bgSurface))
                    setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                }
            }
        }
        dialog.show()
    }

    /** Copies a picked or opened content URI to persistent app storage preserving real extension, MIME type, and byte size. */
    fun copyPickedUriToPersistentStorage(
        context: Context,
        uri: Uri,
        fallbackDisplayName: String,
        fallbackKind: AttachmentKind,
        idPrefix: String,
        index: Int,
    ): ComposerAttachment {
        var displayName = fallbackDisplayName.trim()
        var reportedSize: Long? = null
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (ni >= 0) {
                        val n = c.getString(ni)?.trim().orEmpty()
                        if (n.isNotEmpty()) displayName = n
                    }
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (si >= 0 && !c.isNull(si)) {
                        val sz = c.getLong(si)
                        if (sz > 0L) reportedSize = sz
                    }
                }
            }
        }

        displayName = displayName
            .replace('/', '_')
            .replace('\\', '_')
            .replace("..", "_")
            .filter { it.code >= 32 }
            .trim()
        val nameExt = displayName.substringAfterLast('.', "").trim().lowercase(Locale.US)
            .filter { it in 'a'..'z' || it in '0'..'9' }
            .takeIf { it.isNotEmpty() && displayName.contains('.') && it.length <= 10 }
        val mimeExt = mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }?.lowercase(Locale.US)
        val finalExt = nameExt ?: mimeExt ?: when (fallbackKind) {
            AttachmentKind.VIDEO -> "mp4"
            AttachmentKind.IMAGE, AttachmentKind.CAMERA_PHOTO -> "jpg"
            AttachmentKind.FILE -> "bin"
        }
        if (!displayName.contains('.') && finalExt != "bin") {
            displayName = "${displayName.ifEmpty { idPrefix }}.$finalExt"
        }

        val finalMime = mime ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(finalExt)
        val refinedKind = when {
            fallbackKind == AttachmentKind.CAMERA_PHOTO -> AttachmentKind.CAMERA_PHOTO
            finalMime?.startsWith("video/") == true || finalExt in VIDEO_EXTS -> AttachmentKind.VIDEO
            finalMime?.startsWith("image/") == true || finalExt in IMAGE_EXTS -> AttachmentKind.IMAGE
            else -> fallbackKind
        }

        val id = "${idPrefix}_${System.currentTimeMillis()}_$index"
        return try {
            val dir = File(context.filesDir, "attachments").apply { mkdirs() }
            val dest = File(dir, "${idPrefix}_${System.currentTimeMillis()}_${System.nanoTime() and 0xFFFF}.$finalExt")
            var copied = 0L
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        copied += read
                        if (copied > MAX_COPY_BYTES) break
                        out.write(buf, 0, read)
                    }
                    out.flush()
                }
            }
            if (copied in 1L..MAX_COPY_BYTES && dest.exists() && dest.length() > 0L) {
                ComposerAttachment(
                    id = id,
                    kind = refinedKind,
                    name = displayName.ifEmpty { dest.name },
                    uriString = Uri.fromFile(dest).toString(),
                    mimeType = finalMime,
                    sizeBytes = dest.length(),
                )
            } else {
                dest.delete()
                val oversize = copied > MAX_COPY_BYTES || (reportedSize ?: 0L) > MAX_COPY_BYTES
                ComposerAttachment(
                    id = id,
                    kind = refinedKind,
                    name = displayName,
                    uriString = uri.toString(),
                    mimeType = finalMime,
                    sizeBytes = max(copied, reportedSize ?: 0L).takeIf { it > 0L },
                    uploadStatus = if (oversize) AttachmentUploadStatus.FAILED else AttachmentUploadStatus.IDLE,
                    uploadError = if (oversize) "超过 512 MB 上限" else null,
                )
            }
        } catch (_: Throwable) {
            ComposerAttachment(
                id = id,
                kind = refinedKind,
                name = displayName,
                uriString = uri.toString(),
                mimeType = finalMime,
                sizeBytes = reportedSize,
            )
        }
    }

    fun cachePickedUri(context: Context, uri: Uri, kind: AttachmentKind): String {
        return copyPickedUriToPersistentStorage(
            context = context,
            uri = uri,
            fallbackDisplayName = kind.label,
            fallbackKind = kind,
            idPrefix = kind.name.lowercase(Locale.US),
            index = 0,
        ).uriString ?: uri.toString()
    }

    fun saveCapturedBitmap(context: Context, bitmap: Bitmap): String {
        return try {
            val dir = File(context.filesDir, "attachments").apply { mkdirs() }
            val dest = File(dir, "cam_${System.currentTimeMillis()}_${System.nanoTime() and 0xFFFF}.jpg")
            FileOutputStream(dest).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                out.flush()
            }
            Uri.fromFile(dest).toString()
        } catch (_: Throwable) {
            ""
        }
    }

    fun bindThumbnail(
        imageView: ImageView,
        attachment: ComposerAttachment,
        reqWidthPx: Int,
        reqHeightPx: Int,
        fullResolution: Boolean = false,
        onDurationLoaded: ((String) -> Unit)? = null,
        onResult: ((Boolean) -> Unit)? = null,
    ) {
        val rawUri = attachment.uriString
        val remote = attachment.remotePath
        val sourceKey = remote?.takeIf { it.isNotBlank() } ?: rawUri?.takeIf { it.isNotBlank() }
        if (sourceKey.isNullOrBlank()) {
            imageView.setImageDrawable(null)
            onResult?.invoke(false)
            return
        }
        val bucket = max(reqWidthPx, reqHeightPx).coerceAtLeast(120)
        val cacheKey = "${sourceKey}_${if (fullResolution) "full" else "th"}_$bucket"
        imageView.tag = attachment.id

        bitmapCache.get(cacheKey)?.let { cached ->
            imageView.setImageBitmap(cached)
            durationCache[sourceKey]?.let { dur -> onDurationLoaded?.invoke(dur) }
            onResult?.invoke(true)
            return
        }

        val appCtx = imageView.context.applicationContext
        decodeExecutor.execute {
            val (decoded, durationLabel) = decodeAttachmentBitmapAndDuration(
                context = appCtx,
                att = attachment,
                reqW = reqWidthPx,
                reqH = reqHeightPx,
                preferRemoteThumb = !fullResolution,
            )
            if (decoded != null) {
                bitmapCache.put(cacheKey, decoded)
            }
            if (durationLabel != null) {
                durationCache[sourceKey] = durationLabel
            }
            mainHandler.post {
                if (imageView.tag == attachment.id) {
                    if (durationLabel != null) {
                        onDurationLoaded?.invoke(durationLabel)
                    }
                    if (decoded != null) {
                        imageView.setImageBitmap(decoded)
                        onResult?.invoke(true)
                    } else {
                        onResult?.invoke(false)
                    }
                }
            }
        }
    }

    private fun fetchOrLoadRemoteThumbFile(context: Context, att: ComposerAttachment, maxDim: Int): File? {
        val cand = listOfNotNull(att.remotePath, att.uriString)
            .map { it.trim() }
            .firstOrNull { it.contains("/v1/attachments/") } ?: return null
        val fileName = extractCandidateFileName(cand, att.name)
        val bucket = currentServerCacheBucket()
        val thumbDim = maxDim.coerceIn(128, 768)
        val thumbDir = File(File(File(context.filesDir, "remote_attachments"), bucket), ".thumbs").apply { mkdirs() }
        val thumbFile = File(thumbDir, "${fileName}_${thumbDim}.jpg")
        if (thumbFile.exists() && thumbFile.length() > 0L) return thumbFile
        val lockObj = downloadLocks.computeIfAbsent("th/$bucket/$fileName/$thumbDim") { Any() }
        synchronized(lockObj) {
            if (thumbFile.exists() && thumbFile.length() > 0L) return thumbFile
            if (MiloRemoteClient.fetchAttachmentThumbBlocking(cand, thumbFile, thumbDim) &&
                thumbFile.exists() && thumbFile.length() > 0L
            ) {
                return thumbFile
            }
        }
        return null
    }

    private fun formatDurationMs(ms: Long): String? {
        if (ms <= 0L) return null
        val totalSec = (ms / 1000L).toInt()
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%d:%02d", m, s)
        }
    }

    private fun decodeAttachmentBitmapAndDuration(
        context: Context,
        att: ComposerAttachment,
        reqW: Int,
        reqH: Int,
        preferRemoteThumb: Boolean = true,
    ): Pair<Bitmap?, String?> {
        return try {
            val existingLocal = resolveLocalFile(context, att)
            // Fast path: for remote daemon media not yet cached locally, fetch lightweight server thumbnail
            // so video bubbles and high-res photos render instantly without pulling 50-500 MB payloads first.
            if (existingLocal == null && preferRemoteThumb && att.uriString?.startsWith("content://") != true) {
                val thumbFile = fetchOrLoadRemoteThumbFile(context, att, max(reqW, reqH))
                if (thumbFile != null) {
                    val bmp = BitmapFactory.decodeFile(thumbFile.absolutePath)
                    if (bmp != null) {
                        return downscaleIfNeeded(bmp, reqW.coerceAtMost(2048), reqH.coerceAtMost(2048)) to null
                    }
                }
            }
            val localFile = existingLocal ?: resolveOrDownloadFileBlocking(context, att)
            val uri: Uri? = when {
                localFile != null -> Uri.fromFile(localFile)
                att.uriString?.startsWith("content://") == true -> Uri.parse(att.uriString)
                else -> null
            }
            if (uri == null) return null to null

            if (isVideoAttachment(att)) {
                val retriever = MediaMetadataRetriever()
                try {
                    if (uri.scheme == "file" && uri.path != null) {
                        retriever.setDataSource(uri.path)
                    } else {
                        retriever.setDataSource(context, uri)
                    }
                    val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    val durLabel = formatDurationMs(durMs)
                    val targetUs = if (durMs > 500L) min(500_000L, durMs * 100L) else 0L
                    val frame = retriever.getFrameAtTime(targetUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: retriever.frameAtTime
                    return (frame?.let { downscaleIfNeeded(it, reqW, reqH) }) to durLabel
                } finally {
                    runCatching { retriever.release() }
                }
            }

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            openStream(context, uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null to null

            val sampleSize = calculateInSampleSize(
                boundsOpts.outWidth,
                boundsOpts.outHeight,
                reqW.coerceAtLeast(120),
                reqH.coerceAtLeast(120),
            )
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val rawBitmap = openStream(context, uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return null to null
            val oriented = applyExifOrientationIfFile(uri, rawBitmap)
            downscaleIfNeeded(oriented, reqW.coerceAtMost(4096), reqH.coerceAtMost(4096)) to null
        } catch (_: Throwable) {
            null to null
        }
    }

    private fun openStream(context: Context, uri: Uri): InputStream? {
        return if (uri.scheme == "file" && uri.path != null) {
            FileInputStream(File(uri.path!!))
        } else {
            context.contentResolver.openInputStream(uri)
        }
    }

    internal fun calculateInSampleSize(srcW: Int, srcH: Int, reqW: Int, reqH: Int): Int {
        var inSampleSize = 1
        val safeReqW = reqW.coerceIn(1, 4096)
        val safeReqH = reqH.coerceIn(1, 4096)
        if (srcH > safeReqH || srcW > safeReqW) {
            val halfH = srcH / 2
            val halfW = srcW / 2
            while (halfH / inSampleSize >= safeReqH && halfW / inSampleSize >= safeReqW) {
                inSampleSize *= 2
            }
        }
        // Hard cap single dimension <= 4096px and total decoded pixels <= 16 MP (~64 MB ARGB_8888)
        // so 50MP camera photos or 1080x25000 stitched screenshots never blow Android's 100MB RecordingCanvas limit.
        while ((srcW / inSampleSize) > 4096 ||
            (srcH / inSampleSize) > 4096 ||
            (srcW.toLong() / inSampleSize) * (srcH.toLong() / inSampleSize) > 16_777_216L
        ) {
            inSampleSize *= 2
        }
        return inSampleSize.coerceAtLeast(1)
    }

    private fun downscaleIfNeeded(bmp: Bitmap, reqW: Int, reqH: Int): Bitmap {
        val targetMax = max(reqW, reqH).coerceAtLeast(120)
        val curMax = max(bmp.width, bmp.height)
        if (curMax <= targetMax) return bmp
        val ratio = targetMax.toFloat() / curMax.toFloat()
        val dstW = (bmp.width * ratio).roundToInt().coerceAtLeast(1)
        val dstH = (bmp.height * ratio).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bmp, dstW, dstH, true)
    }

    private fun applyExifOrientationIfFile(uri: Uri, bmp: Bitmap): Bitmap {
        if (uri.scheme != "file" || uri.path == null) return bmp
        return try {
            val exif = ExifInterface(uri.path!!)
            val orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            val deg = when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (deg == 0f) return bmp
            val m = Matrix().apply { postRotate(deg) }
            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        } catch (_: Throwable) {
            bmp
        }
    }

    fun showFullScreenViewer(
        context: Context,
        attachments: List<ComposerAttachment>,
        initialIndex: Int = 0,
    ) {
        val visualItems = attachments.filter { isVisualMedia(it) }
        if (visualItems.isEmpty()) return
        val activity = context.findActivity() ?: return

        var currentIndex = initialIndex.coerceIn(0, visualItems.lastIndex)
        var chromeVisible = true

        val root = FrameLayout(activity).apply {
            setBackgroundColor(0xF50B0C10.toInt())
            alpha = 0f
        }

        val dialog = object : ComponentDialog(activity) {
            override fun onCreate(savedInstanceState: Bundle?) {
                requestWindowFeature(Window.FEATURE_NO_TITLE)
                super.onCreate(savedInstanceState)
                setContentView(root)
                window?.apply {
                    setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                    WindowCompat.setDecorFitsSystemWindows(this, false)
                    clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                    setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                }
            }
        }

        val mediaStage = FrameLayout(activity).apply {
            scaleX = 0.94f
            scaleY = 0.94f
        }
        val zoomImage = ZoomableImageView(activity)
        val videoView = VideoView(activity).apply { visibility = View.GONE }
        val videoPlayBtn = FrameLayout(activity).apply {
            visibility = View.GONE
            background = roundedBg(0x99000000.toInt(), activity.dpF(30f), activity.dp(1f), 0x44FFFFFF)
            addView(
                ImageView(activity).apply {
                    layoutParams = FrameLayout.LayoutParams(activity.dp(24f), activity.dp(24f), Gravity.CENTER).apply {
                        marginStart = activity.dp(2f)
                    }
                    setImageDrawable(AppIconDrawable(AppIcon.PLAY, 0xFFFFFFFF.toInt(), activity.dpF(2f)))
                },
            )
        }
        mediaStage.addView(zoomImage, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        mediaStage.addView(videoView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        mediaStage.addView(videoPlayBtn, FrameLayout.LayoutParams(activity.dp(60f), activity.dp(60f), Gravity.CENTER))
        root.addView(mediaStage, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val topBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(16f), activity.dp(12f), activity.dp(16f), activity.dp(12f))
        }
        val titleView = TextView(activity).apply {
            textSize = 15f
            typeface = fontSemibold
            setTextColor(0xFFF9FAFB.toInt())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        val indexPill = TextView(activity).apply {
            textSize = 12.5f
            typeface = fontMedium
            setTextColor(0xFFE5E7EB.toInt())
            setPadding(activity.dp(10f), activity.dp(4f), activity.dp(10f), activity.dp(4f))
            background = roundedBg(0x33FFFFFF, activity.dpF(12f))
        }
        val closeCircle = FrameLayout(activity).apply {
            background = roundedBg(0x33FFFFFF, activity.dpF(18f))
            addView(
                ImageView(activity).apply {
                    layoutParams = FrameLayout.LayoutParams(activity.dp(17f), activity.dp(17f), Gravity.CENTER)
                    setImageDrawable(AppIconDrawable(AppIcon.CLOSE, 0xFFFFFFFF.toInt(), activity.dpF(2f)))
                },
            )
        }
        topBar.addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(10f) })
        topBar.addView(indexPill, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = activity.dp(10f) })
        topBar.addView(closeCircle, LinearLayout.LayoutParams(activity.dp(36f), activity.dp(36f)))
        root.addView(topBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        val bottomBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(activity.dp(16f), activity.dp(10f), activity.dp(16f), activity.dp(16f))
        }
        fun makeFooterBtn(icon: AppIcon, label: String, onTap: () -> Unit): LinearLayout {
            return LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(activity.dp(16f), activity.dp(9f), activity.dp(16f), activity.dp(9f))
                background = roundedBg(0x2BFFFFFF, activity.dpF(18f), activity.dp(0.5f).coerceAtLeast(1), 0x33FFFFFF)
                addView(
                    ImageView(activity).apply {
                        layoutParams = LinearLayout.LayoutParams(activity.dp(15f), activity.dp(15f)).apply { marginEnd = activity.dp(6f) }
                        setImageDrawable(AppIconDrawable(icon, 0xFFF9FAFB.toInt(), activity.dpF(1.85f)))
                    },
                )
                addView(
                    TextView(activity).apply {
                        text = label
                        textSize = 13.5f
                        typeface = fontMedium
                        setTextColor(0xFFF9FAFB.toInt())
                    },
                )
                setOnClickListener {
                    HapticsEngine.selectionTick(it)
                    onTap()
                }
            }
        }
        val prevBtn = FrameLayout(activity).apply {
            background = roundedBg(0x2BFFFFFF, activity.dpF(18f))
            addView(
                ImageView(activity).apply {
                    layoutParams = FrameLayout.LayoutParams(activity.dp(17f), activity.dp(17f), Gravity.CENTER)
                    setImageDrawable(AppIconDrawable(AppIcon.BACK, 0xFFFFFFFF.toInt(), activity.dpF(2f)))
                },
            )
        }
        val nextBtn = FrameLayout(activity).apply {
            background = roundedBg(0x2BFFFFFF, activity.dpF(18f))
            addView(
                ImageView(activity).apply {
                    layoutParams = FrameLayout.LayoutParams(activity.dp(17f), activity.dp(17f), Gravity.CENTER)
                    setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, 0xFFFFFFFF.toInt(), activity.dpF(2f)))
                },
            )
        }
        fun launchShareWithUri(att: ComposerAttachment, contentUri: Uri?) {
            if (contentUri == null) {
                Toast.makeText(activity, "无法获取媒体文件以供分享", Toast.LENGTH_SHORT).show()
                return
            }
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = if (isVideoAttachment(att)) "video/*" else "image/*"
                putExtra(Intent.EXTRA_TEXT, att.name)
                putExtra(Intent.EXTRA_STREAM, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                activity.startActivity(Intent.createChooser(sendIntent, "分享附件"))
            } catch (_: Throwable) {
                Toast.makeText(activity, "未找到可用的分享应用", Toast.LENGTH_SHORT).show()
            }
        }
        val saveBtn = makeFooterBtn(AppIcon.FOLDER_INPUT, "保存") {
            val att = visualItems[currentIndex]
            val localFile = resolveLocalFile(activity, att)
            val appCtx = activity.applicationContext
            if (localFile != null) {
                decodeExecutor.execute {
                    val (_, msg) = saveAttachmentToDeviceBlocking(appCtx, localFile, att)
                    mainHandler.post {
                        if (!activity.isDestroyed) Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            } else {
                Toast.makeText(activity, "正在下载原文件以保存…", Toast.LENGTH_SHORT).show()
                decodeExecutor.execute {
                    val fetched = resolveOrDownloadFileBlocking(appCtx, att)
                    val msg = if (fetched != null) {
                        saveAttachmentToDeviceBlocking(appCtx, fetched, att).second
                    } else {
                        "下载失败，无法保存到相册"
                    }
                    mainHandler.post {
                        if (!activity.isDestroyed) Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        val shareBtn = makeFooterBtn(AppIcon.SHARE, "分享") {
            val att = visualItems[currentIndex]
            val localFile = resolveLocalFile(activity, att)
            val rawUri = att.uriString?.trim().orEmpty()
            val uri = rawUri.takeIf { it.isNotEmpty() }?.let { Uri.parse(it) }
            when {
                localFile != null -> {
                    val contentUri = runCatching {
                        FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", localFile)
                    }.getOrNull()
                    launchShareWithUri(att, contentUri)
                }
                uri != null && uri.scheme == "content" -> {
                    launchShareWithUri(att, uri)
                }
                else -> {
                    Toast.makeText(activity, "正在下载附件以便分享…", Toast.LENGTH_SHORT).show()
                    val appCtx = activity.applicationContext
                    decodeExecutor.execute {
                        val fetched = resolveOrDownloadFileBlocking(appCtx, att)
                        val fetchedUri = fetched?.let {
                            runCatching {
                                FileProvider.getUriForFile(appCtx, "${appCtx.packageName}.fileprovider", it)
                            }.getOrNull()
                        }
                        mainHandler.post {
                            if (activity.isDestroyed) return@post
                            launchShareWithUri(att, fetchedUri)
                        }
                    }
                }
            }
        }
        val closeFooterBtn = makeFooterBtn(AppIcon.CLOSE, "关闭") { dialog.dismiss() }
        bottomBar.addView(prevBtn, LinearLayout.LayoutParams(activity.dp(36f), activity.dp(36f)).apply { marginEnd = activity.dp(8f) })
        bottomBar.addView(saveBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = activity.dp(8f) })
        bottomBar.addView(shareBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = activity.dp(8f) })
        bottomBar.addView(closeFooterBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        bottomBar.addView(nextBtn, LinearLayout.LayoutParams(activity.dp(36f), activity.dp(36f)).apply { marginStart = activity.dp(8f) })
        root.addView(bottomBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        fun toggleChrome() {
            chromeVisible = !chromeVisible
            val targetAlpha = if (chromeVisible) 1f else 0f
            topBar.animate().alpha(targetAlpha).setDuration(150L).start()
            bottomBar.animate().alpha(targetAlpha).setDuration(150L).start()
        }

        val statusBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(activity.dp(18f), activity.dp(12f), activity.dp(18f), activity.dp(12f))
            background = roundedBg(0xCC111318.toInt(), activity.dpF(16f), activity.dp(0.75f).coerceAtLeast(1), 0x33FFFFFF)
            visibility = View.GONE
        }
        val statusLabel = TextView(activity).apply {
            text = "正在加载媒体…"
            textSize = 13.5f
            typeface = fontMedium
            setTextColor(0xFFE5E7EB.toInt())
        }
        val statusProgress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            isIndeterminate = true
            progressTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
            indeterminateTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
        }
        val statusActionBtn = TextView(activity).apply {
            text = "重试"
            textSize = 13f
            typeface = fontMedium
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(activity.dp(14f), activity.dp(6f), activity.dp(14f), activity.dp(6f))
            background = roundedBg(0x33FFFFFF, activity.dpF(12f))
            visibility = View.GONE
        }
        statusBox.addView(statusLabel)
        statusBox.addView(
            statusProgress,
            LinearLayout.LayoutParams(activity.dp(190f), activity.dp(6f)).apply { topMargin = activity.dp(8f) },
        )
        statusBox.addView(
            statusActionBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = activity.dp(10f) },
        )
        mediaStage.addView(statusBox, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        val mediaController = MediaController(activity).apply {
            setAnchorView(mediaStage)
        }
        var activeDownloadCancel: AtomicBoolean? = null

        fun bindCurrentItem() {
            activeDownloadCancel?.set(true)
            activeDownloadCancel = null
            val att = visualItems[currentIndex]
            titleView.text = att.name
            if (visualItems.size > 1) {
                indexPill.visibility = View.VISIBLE
                indexPill.text = "${currentIndex + 1} / ${visualItems.size}"
                prevBtn.visibility = View.VISIBLE
                nextBtn.visibility = View.VISIBLE
                prevBtn.alpha = if (currentIndex > 0) 1f else 0.35f
                nextBtn.alpha = if (currentIndex < visualItems.lastIndex) 1f else 0.35f
            } else {
                indexPill.visibility = View.GONE
                prevBtn.visibility = View.GONE
                nextBtn.visibility = View.GONE
            }

            if (videoView.isPlaying) videoView.stopPlayback()
            videoView.visibility = View.GONE
            zoomImage.visibility = View.VISIBLE
            zoomImage.resetZoom()
            val needsDownload = resolveLocalFile(activity, att) == null && att.uriString?.startsWith("content://") != true
            statusLabel.text = "正在加载媒体…"
            statusProgress.isIndeterminate = true
            statusProgress.visibility = View.VISIBLE
            statusActionBtn.visibility = View.GONE
            statusBox.visibility = if (needsDownload) View.VISIBLE else View.GONE

            val dm = activity.resources.displayMetrics
            val isVideo = isVideoAttachment(att)
            bindThumbnail(
                imageView = zoomImage,
                attachment = att,
                reqWidthPx = dm.widthPixels,
                reqHeightPx = dm.heightPixels,
                fullResolution = !isVideo,
            ) { ok ->
                if (ok) {
                    statusBox.visibility = View.GONE
                } else {
                    statusLabel.text = "媒体加载失败，请检查网络连接"
                    statusProgress.visibility = View.GONE
                    statusActionBtn.text = "重试"
                    statusActionBtn.visibility = View.VISIBLE
                    statusActionBtn.setOnClickListener { bindCurrentItem() }
                    statusBox.visibility = View.VISIBLE
                }
            }

            videoPlayBtn.visibility = if (isVideo) View.VISIBLE else View.GONE
            videoPlayBtn.setOnClickListener {
                videoPlayBtn.visibility = View.GONE
                val dlCancel = AtomicBoolean(false)
                activeDownloadCancel?.set(true)
                activeDownloadCancel = dlCancel
                statusLabel.text = "正在缓冲视频…"
                statusProgress.isIndeterminate = true
                statusProgress.visibility = View.VISIBLE
                statusActionBtn.text = "取消"
                statusActionBtn.visibility = View.VISIBLE
                statusActionBtn.setOnClickListener {
                    dlCancel.set(true)
                    statusBox.visibility = View.GONE
                    videoPlayBtn.visibility = View.VISIBLE
                }
                statusBox.visibility = View.VISIBLE
                val appCtx = activity.applicationContext
                decodeExecutor.execute {
                    val localFile = resolveOrDownloadFileBlocking(appCtx, att, cancelFlag = dlCancel) { recv, total ->
                        mainHandler.post {
                            if (dlCancel.get() || activity.isDestroyed) return@post
                            if (total > 0L) {
                                statusProgress.isIndeterminate = false
                                val pct = ((recv * 100L) / total).toInt().coerceIn(0, 100)
                                statusProgress.progress = pct
                                statusLabel.text = "正在缓冲视频 $pct% · ${ComposerAttachment.formatByteCount(recv)}/${ComposerAttachment.formatByteCount(total)}"
                            } else {
                                statusLabel.text = "正在缓冲视频 ${ComposerAttachment.formatByteCount(recv)}"
                            }
                        }
                    }
                    val playUri = when {
                        dlCancel.get() -> null
                        localFile != null -> Uri.fromFile(localFile)
                        att.uriString?.startsWith("content://") == true -> Uri.parse(att.uriString)
                        else -> null
                    }
                    mainHandler.post {
                        if (activity.isDestroyed || currentIndex >= visualItems.size || visualItems[currentIndex].id != att.id) return@post
                        statusBox.visibility = View.GONE
                        if (dlCancel.get()) {
                            videoPlayBtn.visibility = View.VISIBLE
                            return@post
                        }
                        if (playUri == null) {
                            videoPlayBtn.visibility = View.VISIBLE
                            Toast.makeText(activity, "无法获取视频文件", Toast.LENGTH_SHORT).show()
                            return@post
                        }
                        zoomImage.visibility = View.GONE
                        videoView.visibility = View.VISIBLE
                        try {
                            videoView.setMediaController(mediaController)
                            videoView.setVideoURI(playUri)
                            videoView.setOnPreparedListener { mp ->
                                mp.isLooping = false
                                val vw = mp.videoWidth
                                val vh = mp.videoHeight
                                val stageW = mediaStage.width.takeIf { it > 0 } ?: dm.widthPixels
                                val stageH = mediaStage.height.takeIf { it > 0 } ?: dm.heightPixels
                                if (vw > 0 && vh > 0) {
                                    val ratio = min(stageW.toFloat() / vw.toFloat(), stageH.toFloat() / vh.toFloat())
                                    val fitW = (vw * ratio).roundToInt().coerceAtLeast(1)
                                    val fitH = (vh * ratio).roundToInt().coerceAtLeast(1)
                                    videoView.layoutParams = FrameLayout.LayoutParams(fitW, fitH, Gravity.CENTER)
                                }
                                videoView.start()
                            }
                            videoView.setOnCompletionListener {
                                videoPlayBtn.visibility = View.VISIBLE
                            }
                            videoView.setOnErrorListener { _, _, _ ->
                                videoView.visibility = View.GONE
                                zoomImage.visibility = View.VISIBLE
                                videoPlayBtn.visibility = View.VISIBLE
                                Toast.makeText(activity, "视频无法播放", Toast.LENGTH_SHORT).show()
                                true
                            }
                        } catch (_: Throwable) {
                            videoView.visibility = View.GONE
                            zoomImage.visibility = View.VISIBLE
                            videoPlayBtn.visibility = View.VISIBLE
                        }
                    }
                }
            }
        }

        zoomImage.onSingleTap = {
            if (!isVideoAttachment(visualItems[currentIndex]) || videoPlayBtn.visibility != View.VISIBLE) {
                toggleChrome()
            }
        }
        videoView.setOnClickListener {
            if (videoView.isPlaying) {
                videoView.pause()
                videoPlayBtn.visibility = View.VISIBLE
            } else {
                toggleChrome()
            }
        }

        prevBtn.setOnClickListener {
            if (currentIndex > 0) {
                HapticsEngine.selectionTick(it)
                currentIndex--
                bindCurrentItem()
            }
        }
        nextBtn.setOnClickListener {
            if (currentIndex < visualItems.lastIndex) {
                HapticsEngine.selectionTick(it)
                currentIndex++
                bindCurrentItem()
            }
        }
        closeCircle.setOnClickListener {
            HapticsEngine.selectionTick(it)
            dialog.dismiss()
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()).top
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            topBar.setPadding(activity.dp(16f), top + activity.dp(10f), activity.dp(16f), activity.dp(10f))
            bottomBar.setPadding(activity.dp(16f), activity.dp(10f), activity.dp(16f), nav + activity.dp(16f))
            insets
        }

        val enterSpring = ChoreographerSpringAnimator(
            stiffness = 480f,
            dampingRatio = 0.90f,
            onUpdate = { pos ->
                val frac = (pos / 1000f).coerceIn(0f, 1.05f)
                root.alpha = frac.coerceIn(0f, 1f)
                val sc = 0.92f + 0.08f * frac
                mediaStage.scaleX = sc
                mediaStage.scaleY = sc
            },
        )
        dialog.onBackPressedDispatcher.addCallback(
            dialog,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    dialog.dismiss()
                }
            },
        )
        dialog.setOnDismissListener {
            activeDownloadCancel?.set(true)
            activeDownloadCancel = null
            enterSpring.stop()
            runCatching { videoView.stopPlayback() }
        }
        bindCurrentItem()
        dialog.show()
        enterSpring.animateTo(0f, 1000f)
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

    private class ZoomableImageView(context: Context) : AppCompatImageView(context) {
        var onSingleTap: (() -> Unit)? = null

        private val drawMatrix = Matrix()
        private var currentBitmap: Bitmap? = null
        private var currentScale = 1f
        private var transX = 0f
        private var transY = 0f
        private var lastTouchX = 0f
        private var lastTouchY = 0f
        private var activePointerId = MotionEvent.INVALID_POINTER_ID
        private var isDragging = false

        private val scaleDetector = ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val prev = currentScale
                    val next = (prev * detector.scaleFactor).coerceIn(1f, 4f)
                    if (next != prev) {
                        val factor = next / prev
                        transX = detector.focusX - (detector.focusX - transX) * factor
                        transY = detector.focusY - (detector.focusY - transY) * factor
                        currentScale = next
                        clampTranslation()
                        invalidate()
                    }
                    return true
                }
            },
        )

        private val gestureDetector = GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    onSingleTap?.invoke()
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    val prev = currentScale
                    val next = if (prev > 1.25f) 1f else 2.4f
                    if (next == 1f) {
                        resetZoom()
                    } else {
                        val factor = next / prev
                        transX = e.x - (e.x - transX) * factor
                        transY = e.y - (e.y - transY) * factor
                        currentScale = next
                        clampTranslation()
                        invalidate()
                    }
                    return true
                }
            },
        )

        override fun setImageBitmap(bm: Bitmap?) {
            currentBitmap = bm
            resetZoom()
        }

        fun resetZoom() {
            currentScale = 1f
            transX = 0f
            transY = 0f
            fitCenterInBounds()
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            fitCenterInBounds()
        }

        private fun baseMetrics(): Triple<Float, Float, Float>? {
            val bm = currentBitmap ?: return null
            if (width <= 0 || height <= 0 || bm.width <= 0 || bm.height <= 0) return null
            val baseScale = min(width.toFloat() / bm.width.toFloat(), height.toFloat() / bm.height.toFloat())
            val drawnW = bm.width * baseScale
            val drawnH = bm.height * baseScale
            return Triple(baseScale, drawnW, drawnH)
        }

        private fun fitCenterInBounds() {
            val metrics = baseMetrics() ?: return
            val (_, drawnW, drawnH) = metrics
            transX = (width - drawnW) * 0.5f
            transY = (height - drawnH) * 0.5f
        }

        private fun clampTranslation() {
            val metrics = baseMetrics() ?: return
            val (_, baseW, baseH) = metrics
            val scaledW = baseW * currentScale
            val scaledH = baseH * currentScale
            transX = if (scaledW <= width) {
                (width - scaledW) * 0.5f
            } else {
                transX.coerceIn(width - scaledW, 0f)
            }
            transY = if (scaledH <= height) {
                (height - scaledH) * 0.5f
            } else {
                transY.coerceIn(height - scaledH, 0f)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            scaleDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePointerId = event.getPointerId(0)
                    lastTouchX = event.x
                    lastTouchY = event.y
                    isDragging = true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    isDragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val idx = if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                        event.findPointerIndex(activePointerId)
                    } else {
                        -1
                    }
                    if (scaleDetector.isInProgress) {
                        if (idx >= 0) {
                            lastTouchX = event.getX(idx)
                            lastTouchY = event.getY(idx)
                        }
                    } else if (isDragging && idx >= 0 && currentScale > 1.02f) {
                        val curX = event.getX(idx)
                        val curY = event.getY(idx)
                        transX += curX - lastTouchX
                        transY += curY - lastTouchY
                        lastTouchX = curX
                        lastTouchY = curY
                        clampTranslation()
                        invalidate()
                    } else if (idx >= 0) {
                        lastTouchX = event.getX(idx)
                        lastTouchY = event.getY(idx)
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val liftedIdx = event.actionIndex
                    val liftedId = event.getPointerId(liftedIdx)
                    if (liftedId == activePointerId) {
                        val newIdx = if (liftedIdx == 0) 1 else 0
                        if (newIdx in 0 until event.pointerCount) {
                            activePointerId = event.getPointerId(newIdx)
                            lastTouchX = event.getX(newIdx)
                            lastTouchY = event.getY(newIdx)
                        }
                    } else {
                        val remainIdx = event.findPointerIndex(activePointerId)
                        if (remainIdx >= 0) {
                            lastTouchX = event.getX(remainIdx)
                            lastTouchY = event.getY(remainIdx)
                        }
                    }
                    isDragging = event.pointerCount <= 2
                }
                MotionEvent.ACTION_UP -> {
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    isDragging = false
                    performClick()
                }
                MotionEvent.ACTION_CANCEL -> {
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    isDragging = false
                }
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        override fun onDraw(canvas: Canvas) {
            val bm = currentBitmap ?: return
            val metrics = baseMetrics() ?: return
            val (baseScale, _, _) = metrics
            val totalScale = baseScale * currentScale
            drawMatrix.reset()
            drawMatrix.setScale(totalScale, totalScale)
            drawMatrix.postTranslate(transX, transY)
            canvas.drawBitmap(bm, drawMatrix, null)
        }
    }
}
