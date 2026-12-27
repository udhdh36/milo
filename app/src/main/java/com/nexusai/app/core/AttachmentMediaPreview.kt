package com.nexusai.app.core

import android.animation.ValueAnimator
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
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
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.TextUtils
import android.util.LruCache
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.OverScroller
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.AttachmentUploadStatus
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.runtime.MiloRemoteClient
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.chat.ChatMarkdownRenderer
import com.nexusai.app.ui.components.MiloToast
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Thumbnail decoding cache, local media persistence, remote daemon fetch/cache,
 * built-in file/PDF/audio/markdown previews, and 120Hz swipeable gallery with
 * pinch-to-zoom, pull-to-dismiss, and custom non-overlapping TextureView video player.
 */
object AttachmentMediaPreview {

    private const val MAX_COPY_BYTES = 512L * 1024L * 1024L
    private const val MAX_TEXT_PREVIEW_BYTES = 256L * 1024L
    private val TEXT_PREVIEW_EXTS = setOf(
        "txt", "md", "markdown", "json", "jsonl", "yaml", "yml", "xml", "csv", "tsv", "log",
        "kt", "kts", "java", "swift", "go", "py", "js", "mjs", "cjs", "ts", "tsx", "jsx", "rs",
        "c", "cc", "cpp", "h", "hpp", "sh", "zsh", "bash", "sql", "html", "htm", "css", "scss",
        "toml", "ini", "env", "gradle", "properties", "cfg", "conf", "diff", "patch", "dockerfile",
        "makefile", "cmake", "proto", "graphql", "vue", "svelte", "rb", "php", "lua", "r",
    )
    private val VIDEO_EXTS = setOf("mp4", "mov", "m4v", "webm", "mkv", "avi", "3gp", "mpeg", "mpg")
    private val IMAGE_EXTS = setOf("png", "jpg", "jpeg", "gif", "webp", "heic", "heif", "bmp", "tiff", "tif")
    private val AUDIO_EXTS = setOf("mp3", "m4a", "wav", "ogg", "flac", "aac", "opus", "amr", "wma")

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val decodeExecutor = Executors.newFixedThreadPool(3)
    private val networkDownloadExecutor = Executors.newFixedThreadPool(3)
    private val pdfRenderExecutor = Executors.newSingleThreadExecutor()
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

    fun isAudioAttachment(att: ComposerAttachment): Boolean {
        if (att.mimeType?.lowercase(Locale.US)?.startsWith("audio/") == true) return true
        return att.inferredExtension().lowercase(Locale.US) in AUDIO_EXTS
    }

    fun isPdfAttachment(att: ComposerAttachment): Boolean {
        if (att.mimeType?.lowercase(Locale.US) == "application/pdf") return true
        return att.inferredExtension().lowercase(Locale.US) == "pdf"
    }

    internal fun isTextPreviewable(ext: String, mimeType: String?): Boolean {
        val lowerExt = ext.lowercase(Locale.US)
        val mimeBase = mimeType?.lowercase(Locale.US)?.substringBefore(';')?.trim().orEmpty()
        return lowerExt in TEXT_PREVIEW_EXTS ||
            mimeBase.startsWith("text/") ||
            mimeBase == "application/json" ||
            mimeBase.endsWith("+json") ||
            mimeBase == "application/xml" ||
            (mimeBase.endsWith("+xml") && !mimeBase.startsWith("image/")) ||
            mimeBase == "application/javascript" ||
            mimeBase == "application/x-javascript" ||
            mimeBase == "application/ecmascript" ||
            mimeBase == "application/yaml" ||
            mimeBase == "application/x-yaml" ||
            mimeBase == "application/toml"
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
            return false to L("文件不存在，无法保存", "File does not exist, cannot save")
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
                        L("已保存到相册 (Pictures/Milo)", "Saved to Gallery (Pictures/Milo)"),
                    )
                    isVideo -> Triple(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        "${Environment.DIRECTORY_MOVIES}/Milo",
                        L("已保存到相册 (Movies/Milo)", "Saved to Gallery (Movies/Milo)"),
                    )
                    else -> Triple(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        "${Environment.DIRECTORY_DOWNLOADS}/Milo",
                        L("已保存到下载目录 (Download/Milo)", "Saved to Downloads (Download/Milo)"),
                    )
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(collection, values)
                    ?: return@runCatching false to L("无法创建系统保存条目", "Unable to create system media entry")
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        FileInputStream(file).use { inp ->
                            inp.copyTo(out, 64 * 1024)
                            out.flush()
                        }
                    } ?: return@runCatching false to L("无法写入目标文件", "Unable to write target file")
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
                true to L("已保存到 ${dest.name}", "Saved to ${dest.name}")
            }
        }.getOrElse { false to L("保存失败：${it.message ?: "未知错误"}", "Save failed: ${it.message ?: "Unknown error"}") }
    }

    private fun resolveMimeType(file: File?, att: ComposerAttachment): String {
        val explicit = att.mimeType?.trim()?.takeIf { it.isNotEmpty() && it != "application/octet-stream" }
        if (explicit != null) return explicit
        val ext = (file?.extension?.takeIf { it.isNotEmpty() } ?: att.inferredExtension()).lowercase(Locale.US)
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        return when {
            ext in VIDEO_EXTS -> "video/*"
            ext in IMAGE_EXTS -> "image/*"
            ext in AUDIO_EXTS -> "audio/*"
            ext == "pdf" -> "application/pdf"
            ext in TEXT_PREVIEW_EXTS -> "text/plain"
            else -> "*/*"
        }
    }

    fun openAttachmentExternally(context: Context, att: ComposerAttachment, useChooser: Boolean = false): Boolean {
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
            val targetIntent = if (useChooser) {
                Intent.createChooser(intent, L("选择打开方式", "Open With")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                intent
            }
            context.startActivity(targetIntent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun shareResolvedFile(activity: Activity, file: File, att: ComposerAttachment) {
        val contentUri = runCatching {
            FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        }.getOrNull()
        if (contentUri == null) {
            MiloToast.show(activity, L("无法读取文件以供分享", "Unable to access file for sharing"))
            return
        }
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = resolveMimeType(file, att)
            putExtra(Intent.EXTRA_TEXT, att.name)
            putExtra(Intent.EXTRA_STREAM, contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            activity.startActivity(Intent.createChooser(sendIntent, L("分享文件", "Share File")))
        }.onFailure {
            MiloToast.show(activity, L("未找到可用的分享应用", "No sharing app found"))
        }
    }

    private fun saveResolvedFileWithToast(activity: Activity, file: File, att: ComposerAttachment) {
        val appCtx = activity.applicationContext
        decodeExecutor.execute {
            val (_, msg) = saveAttachmentToDeviceBlocking(appCtx, file, att)
            mainHandler.post {
                if (!activity.isDestroyed) MiloToast.show(activity, msg)
            }
        }
    }

    private fun makeActionPillButton(
        activity: Activity,
        icon: AppIcon,
        label: String,
        accent: Boolean = false,
        onTap: () -> Unit,
    ): LinearLayout {
        val p = AppStore.palette
        val fg = if (accent) p.onAccent else p.textPrimary
        val bg = if (accent) p.accent else p.bgElevated
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            minimumHeight = activity.dp(42f)
            contentDescription = label
            setPadding(activity.dp(14f), activity.dp(9f), activity.dp(14f), activity.dp(9f))
            background = roundedBg(bg, activity.dpF(14f), if (accent) 0 else activity.dp(0.75f).coerceAtLeast(1), p.borderStrong)
            addView(
                ImageView(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(activity.dp(15f), activity.dp(15f)).apply { marginEnd = activity.dp(6f) }
                    setImageDrawable(AppIconDrawable(icon, fg, activity.dpF(1.85f)))
                },
            )
            addView(
                TextView(activity).apply {
                    text = label
                    textSize = 13.5f
                    typeface = fontMedium
                    setTextColor(fg)
                    maxLines = 1
                },
            )
            setOnClickListener {
                onTap()
            }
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
        val appCtx = context.applicationContext
        decodeExecutor.execute {
            val localNow = resolveLocalFile(appCtx, att)
            mainHandler.post {
                if (activity != null && activity.isDestroyed) return@post
                if (localNow != null) {
                    openResolvedFileOrPreview(activity ?: appCtx, localNow, att)
                    return@post
                }
                if (activity != null) {
                    showFileDownloadDialog(activity, att)
                    return@post
                }
                MiloToast.show(appCtx, L("正在准备文件「${att.name}」…", "Preparing file \"${att.name}\"…"))
                networkDownloadExecutor.execute {
                    val fetched = resolveOrDownloadFileBlocking(appCtx, att)
                    mainHandler.post {
                        if (fetched != null) {
                            openResolvedFileOrPreview(appCtx, fetched, att)
                        } else if (!openAttachmentExternally(appCtx, att)) {
                            MiloToast.show(appCtx, L("无法下载或读取文件：${att.name}", "Unable to download or read file: ${att.name}"))
                        }
                    }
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
            text = L("正在连接宿主机下载…", "Connecting to host to download…")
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
                        text = L("下载「${att.name}」", "Download \"${att.name}\"")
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
                    text = L("取消下载", "Cancel Download")
                    textSize = 14f
                    typeface = fontMedium
                    setTextColor(p.textSecondary)
                    gravity = Gravity.CENTER
                    minimumHeight = activity.dp(44f)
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
            DisplayRefreshRateHelper.applyPeakRefreshRate(window, activity, card)
            setOnCancelListener { cancelFlag.set(true) }
        }
        registerManagedDialog(
            context = activity,
            dialog = dialog,
            onDismiss = { cancelFlag.set(true) },
        )
        dialog.show()
        val appCtx = activity.applicationContext
        networkDownloadExecutor.execute {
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
                        statusTv.text = L("已下载 ${ComposerAttachment.formatByteCount(received)}", "Downloaded ${ComposerAttachment.formatByteCount(received)}")
                    }
                }
            }
            mainHandler.post {
                if (dialog.isShowing) runCatching { dialog.dismiss() }
                if (cancelFlag.get() || activity.isDestroyed) return@post
                if (fetched != null) {
                    openResolvedFileOrPreview(activity, fetched, att)
                } else if (!openAttachmentExternally(activity, att)) {
                    MiloToast.show(activity, L("无法下载或读取文件：${att.name}", "Unable to download or read file: ${att.name}"))
                }
            }
        }
    }

    private fun openResolvedFileOrPreview(context: Context, file: File, att: ComposerAttachment) {
        val ext = file.extension.lowercase(Locale.US).ifEmpty { att.inferredExtension().lowercase(Locale.US) }
        val activity = context.findActivity()
        if (activity != null && !activity.isDestroyed) {
            if (isPdfAttachment(att) || ext == "pdf") {
                showPdfPreviewDialog(activity, file, att)
                return
            }
            if (isAudioAttachment(att) || ext in AUDIO_EXTS) {
                showAudioPreviewDialog(activity, file, att)
                return
            }
            if (isTextPreviewable(ext, att.mimeType)) {
                decodeExecutor.execute {
                    val fileLen = file.length()
                    val truncated = fileLen > MAX_TEXT_PREVIEW_BYTES
                    val snippet = runCatching {
                        FileInputStream(file).use { inp ->
                            val maxRead = min(fileLen, MAX_TEXT_PREVIEW_BYTES).toInt()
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
                            showTextFilePreviewDialog(activity, file, att, snippet, truncated, fileLen)
                        } else {
                            showFileInfoSheet(activity, file, att)
                        }
                    }
                }
                return
            }
            showFileInfoSheet(activity, file, att)
            return
        }
        val opened = openAttachmentExternally(context, att.copy(uriString = Uri.fromFile(file).toString()), useChooser = true)
        if (!opened) {
            MiloToast.show(context, L("未找到可打开 .${ext.ifBlank { "bin" }} 文件的应用", "No app found to open .${ext.ifBlank { "bin" }} files"))
        }
    }

    private fun showTextFilePreviewDialog(
        activity: Activity,
        file: File,
        att: ComposerAttachment,
        content: String,
        truncated: Boolean = false,
        knownFileSizeBytes: Long = -1L,
    ) {
        val p = AppStore.palette
        val ext = file.extension.lowercase(Locale.US).ifEmpty { att.inferredExtension().lowercase(Locale.US) }
        val isMarkdown = ext == "md" || ext == "markdown"
        val formattedFileSize = ComposerAttachment.formatByteCount(
            if (knownFileSizeBytes >= 0L) knownFileSizeBytes else (att.sizeBytes?.takeIf { it > 0L } ?: file.length()),
        )
        var wrapLines = true
        var renderMarkdown = isMarkdown

        val dialog = object : ComponentDialog(activity) {
            override fun onCreate(savedInstanceState: Bundle?) {
                requestWindowFeature(Window.FEATURE_NO_TITLE)
                super.onCreate(savedInstanceState)
                val root = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(p.bgSurface)
                }

                // Clean uncluttered top bar: title + metadata + 44dp close button
                val topBar = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(activity.dp(16f), activity.dp(12f), activity.dp(12f), activity.dp(10f))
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
                val metaParts = mutableListOf<String>()
                att.inferredExtension().takeIf { it.isNotBlank() }?.let { metaParts.add(it) }
                metaParts.add(formattedFileSize)
                val lineCount = content.count { it == '\n' } + 1
                metaParts.add(L("${lineCount} 行", "$lineCount lines"))
                titleCol.addView(
                    TextView(activity).apply {
                        text = metaParts.joinToString(" · ")
                        textSize = 12f
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                    },
                )
                topBar.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8f) })

                val closeBtn = FrameLayout(activity).apply {
                    contentDescription = L("关闭文件预览", "Close file preview")
                    background = roundedBg(p.bgElevated, activity.dpF(20f), activity.dp(0.75f).coerceAtLeast(1), p.border)
                    addView(
                        ImageView(activity).apply {
                            layoutParams = FrameLayout.LayoutParams(activity.dp(18f), activity.dp(18f), Gravity.CENTER)
                            setImageDrawable(AppIconDrawable(AppIcon.CLOSE, p.textPrimary, activity.dpF(2f)))
                        },
                    )
                    setOnClickListener {
                        dismiss()
                    }
                }
                topBar.addView(closeBtn, LinearLayout.LayoutParams(activity.dp(44f), activity.dp(44f)))
                root.addView(topBar)

                // Compact secondary control bar: Mode/Wrap + Copy
                val toolRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(activity.dp(16f), 0, activity.dp(16f), activity.dp(10f))
                }
                val contentHost = FrameLayout(activity)

                lateinit var modeBtn: TextView
                lateinit var wrapBtn: TextView

                fun rebuildContent() {
                    contentHost.removeAllViews()
                    if (isMarkdown && renderMarkdown) {
                        val mdScroll = ScrollView(activity).apply {
                            setPadding(activity.dp(16f), activity.dp(14f), activity.dp(16f), activity.dp(20f))
                            clipToPadding = false
                        }
                        val mdCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                        ChatMarkdownRenderer.renderInto(
                            container = mdCol,
                            text = content,
                            onCopyCode = { code ->
                                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("code", code))
                                MiloToast.show(activity, L("已复制代码", "Copied code"))
                            },
                        )
                        mdScroll.addView(mdCol, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                        contentHost.addView(mdScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    } else {
                        val codeTv = TextView(activity).apply {
                            text = content
                            textSize = 13f
                            typeface = android.graphics.Typeface.MONOSPACE
                            setTextColor(p.textPrimary)
                            setTextIsSelectable(true)
                            setLineSpacing(activity.dpF(4f), 1f)
                            setHorizontallyScrolling(!wrapLines)
                        }
                        val vScroll = ScrollView(activity).apply {
                            clipToPadding = false
                        }
                        if (wrapLines) {
                            vScroll.setPadding(activity.dp(16f), activity.dp(14f), activity.dp(16f), activity.dp(20f))
                            vScroll.addView(codeTv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                        } else {
                            val hScroll = HorizontalScrollView(activity).apply {
                                isFillViewport = true
                                setPadding(activity.dp(16f), activity.dp(14f), activity.dp(16f), activity.dp(20f))
                                clipToPadding = false
                            }
                            hScroll.addView(codeTv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                            vScroll.addView(hScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                        }
                        contentHost.addView(vScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    }
                    wrapBtn.visibility = if (isMarkdown && renderMarkdown) View.GONE else View.VISIBLE
                }

                if (isMarkdown) {
                    modeBtn = TextView(activity).apply {
                        text = if (renderMarkdown) L("查看源码", "Raw Source") else L("渲染预览", "Rendered")
                        textSize = 12.5f
                        typeface = fontMedium
                        setTextColor(p.textPrimary)
                        setPadding(activity.dp(12f), activity.dp(6f), activity.dp(12f), activity.dp(6f))
                        background = roundedBg(p.bgElevated, activity.dpF(12f), activity.dp(0.75f).coerceAtLeast(1), p.border)
                        setOnClickListener {
                            renderMarkdown = !renderMarkdown
                            text = if (renderMarkdown) L("查看源码", "Raw Source") else L("渲染预览", "Rendered")
                            rebuildContent()
                        }
                    }
                    toolRow.addView(modeBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = activity.dp(8f) })
                }

                wrapBtn = TextView(activity).apply {
                    text = if (wrapLines) L("自动换行：开", "Wrap: On") else L("自动换行：关", "Wrap: Off")
                    textSize = 12.5f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                    setPadding(activity.dp(12f), activity.dp(6f), activity.dp(12f), activity.dp(6f))
                    background = roundedBg(p.bgElevated, activity.dpF(12f), activity.dp(0.75f).coerceAtLeast(1), p.border)
                    setOnClickListener {
                        wrapLines = !wrapLines
                        text = if (wrapLines) L("自动换行：开", "Wrap: On") else L("自动换行：关", "Wrap: Off")
                        rebuildContent()
                    }
                }
                toolRow.addView(wrapBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = activity.dp(8f) })

                val copyAllBtn = TextView(activity).apply {
                    text = L("复制内容", "Copy")
                    textSize = 12.5f
                    typeface = fontMedium
                    setTextColor(p.accent)
                    setPadding(activity.dp(12f), activity.dp(6f), activity.dp(12f), activity.dp(6f))
                    background = roundedBg(p.bgElevated, activity.dpF(12f), activity.dp(0.75f).coerceAtLeast(1), p.border)
                    setOnClickListener {
                        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText(att.name, content))
                        MiloToast.show(activity, L("已复制到剪贴板", "Copied to clipboard"))
                    }
                }
                toolRow.addView(copyAllBtn)
                root.addView(toolRow)

                if (truncated) {
                    root.addView(
                        TextView(activity).apply {
                            text = L(
                                "文件较大（$formattedFileSize），当前仅预览前 256 KB，可保存或外部打开查看完整内容",
                                "Large file ($formattedFileSize); showing first 256 KB. Save or open externally for full file.",
                            )
                            textSize = 12f
                            typeface = fontRegular
                            setTextColor(p.textSecondary)
                            setBackgroundColor(p.bgElevated)
                            setPadding(activity.dp(16f), activity.dp(8f), activity.dp(16f), activity.dp(8f))
                        },
                    )
                }

                root.addView(View(activity).apply { setBackgroundColor(p.border) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(0.75f).coerceAtLeast(1)))
                root.addView(contentHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
                root.addView(View(activity).apply { setBackgroundColor(p.border) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(0.75f).coerceAtLeast(1)))

                // Clean bottom action bar
                val bottomActions = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setBackgroundColor(p.bgSurface)
                    setPadding(activity.dp(14f), activity.dp(10f), activity.dp(14f), activity.dp(14f))
                }
                val savePill = makeActionPillButton(activity, AppIcon.FOLDER_INPUT, L("保存", "Save")) {
                    saveResolvedFileWithToast(activity, file, att)
                }
                val sharePill = makeActionPillButton(activity, AppIcon.SHARE, L("分享", "Share")) {
                    shareResolvedFile(activity, file, att)
                }
                val openPill = makeActionPillButton(activity, AppIcon.FOLDER_OUTPUT, L("外部打开", "Open")) {
                    if (!openAttachmentExternally(activity, att.copy(uriString = Uri.fromFile(file).toString()), useChooser = true)) {
                        MiloToast.show(activity, L("未找到外部应用", "No external app found"))
                    }
                }
                bottomActions.addView(savePill, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8f) })
                bottomActions.addView(sharePill, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8f) })
                bottomActions.addView(openPill, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                root.addView(bottomActions)

                rebuildContent()

                ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
                    val top = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()).top
                    val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                    topBar.setPadding(activity.dp(16f), top + activity.dp(12f), activity.dp(12f), activity.dp(10f))
                    bottomActions.setPadding(activity.dp(14f), activity.dp(10f), activity.dp(14f), nav + activity.dp(14f))
                    insets
                }
                setContentView(root)
                window?.apply {
                    WindowCompat.setDecorFitsSystemWindows(this, false)
                    setBackgroundDrawable(ColorDrawable(p.bgSurface))
                    setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    DisplayRefreshRateHelper.applyPeakRefreshRate(this, activity, root)
                }
            }
        }
        registerManagedDialog(context = activity, dialog = dialog)
        dialog.show()
    }

    /** Native Android PdfRenderer document viewer with lazy page rendering, page counter, Save/Share/Open. */
    private fun showPdfPreviewDialog(
        activity: Activity,
        file: File,
        att: ComposerAttachment,
    ) {
        pdfRenderExecutor.execute {
            val fileSizeBytes = runCatching { file.length() }.getOrDefault((att.sizeBytes ?: 0L).coerceAtLeast(0L))
            val openedRenderer: Pair<ParcelFileDescriptor, PdfRenderer>? = runCatching {
                val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                val renderer = PdfRenderer(pfd)
                if (renderer.pageCount <= 0) {
                    renderer.close()
                    pfd.close()
                    null
                } else {
                    pfd to renderer
                }
            }.getOrNull()
            mainHandler.post {
                if (activity.isDestroyed) {
                    if (openedRenderer != null) {
                        pdfRenderExecutor.execute {
                            runCatching { openedRenderer.second.close() }
                            runCatching { openedRenderer.first.close() }
                        }
                    }
                    return@post
                }
                if (openedRenderer == null) {
                    showFileInfoSheet(activity, file, att)
                } else {
                    presentPdfPreviewDialog(activity, file, att, openedRenderer.first, openedRenderer.second, fileSizeBytes)
                }
            }
        }
    }

    private fun presentPdfPreviewDialog(
        activity: Activity,
        file: File,
        att: ComposerAttachment,
        pfd: ParcelFileDescriptor,
        renderer: PdfRenderer,
        fileSizeBytes: Long,
    ) {
        val pageCount = renderer.pageCount
        val formattedFileSize = ComposerAttachment.formatByteCount(fileSizeBytes)
        val renderLock = Any()
        val closed = AtomicBoolean(false)
        val pageCache = object : LruCache<Int, Bitmap>(16 * 1024 * 1024) {
            override fun sizeOf(key: Int, value: Bitmap): Int = value.allocationByteCount
        }
        val p = AppStore.palette

        val dialog = object : ComponentDialog(activity) {
            override fun onCreate(savedInstanceState: Bundle?) {
                requestWindowFeature(Window.FEATURE_NO_TITLE)
                super.onCreate(savedInstanceState)
                val root = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(p.bgPrimary)
                }
                val topBar = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundColor(p.bgSurface)
                    setPadding(activity.dp(16f), activity.dp(12f), activity.dp(12f), activity.dp(10f))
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
                val pageIndicator = TextView(activity).apply {
                    text = L("PDF · 第 1 / $pageCount 页 · $formattedFileSize", "PDF · Page 1 / $pageCount · $formattedFileSize")
                    textSize = 12f
                    typeface = fontRegular
                    setTextColor(p.textMuted)
                }
                titleCol.addView(pageIndicator)
                topBar.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8f) })

                val closeBtn = FrameLayout(activity).apply {
                    contentDescription = L("关闭 PDF 预览", "Close PDF preview")
                    background = roundedBg(p.bgElevated, activity.dpF(20f), activity.dp(0.75f).coerceAtLeast(1), p.border)
                    addView(
                        ImageView(activity).apply {
                            layoutParams = FrameLayout.LayoutParams(activity.dp(18f), activity.dp(18f), Gravity.CENTER)
                            setImageDrawable(AppIconDrawable(AppIcon.CLOSE, p.textPrimary, activity.dpF(2f)))
                        },
                    )
                    setOnClickListener {
                        dismiss()
                    }
                }
                topBar.addView(closeBtn, LinearLayout.LayoutParams(activity.dp(44f), activity.dp(44f)))
                root.addView(topBar)
                root.addView(View(activity).apply { setBackgroundColor(p.border) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(0.75f).coerceAtLeast(1)))

                val targetW = (activity.resources.displayMetrics.widthPixels - activity.dp(24f)).coerceIn(360, 1800)
                val lm = LinearLayoutManager(activity, LinearLayoutManager.VERTICAL, false)
                val rv = RecyclerView(activity).apply {
                    layoutManager = lm
                    clipToPadding = false
                    setPadding(activity.dp(12f), activity.dp(12f), activity.dp(12f), activity.dp(12f))
                    adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                        override fun getItemCount(): Int = pageCount
                        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                            val box = FrameLayout(activity).apply {
                                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                    bottomMargin = activity.dp(12f)
                                }
                                background = roundedBg(Color.WHITE, activity.dpF(10f), activity.dp(0.75f).coerceAtLeast(1), p.border)
                                clipToOutline = true
                                outlineProvider = object : android.view.ViewOutlineProvider() {
                                    override fun getOutline(view: View, outline: android.graphics.Outline) {
                                        outline.setRoundRect(0, 0, view.width, view.height, activity.dpF(10f))
                                    }
                                }
                            }
                            val iv = ImageView(activity).apply {
                                adjustViewBounds = true
                                scaleType = ImageView.ScaleType.FIT_CENTER
                                minimumHeight = activity.dp(260f)
                            }
                            val badge = TextView(activity).apply {
                                textSize = 11f
                                typeface = android.graphics.Typeface.MONOSPACE
                                setTextColor(0xFFFFFFFF.toInt())
                                setPadding(activity.dp(7f), activity.dp(3f), activity.dp(7f), activity.dp(3f))
                                background = roundedBg(0x99000000.toInt(), activity.dpF(8f))
                            }
                            box.addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                            box.addView(
                                badge,
                                FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                                    bottomMargin = activity.dp(8f)
                                    marginEnd = activity.dp(8f)
                                },
                            )
                            return object : RecyclerView.ViewHolder(box) {}
                        }

                        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                            val box = holder.itemView as FrameLayout
                            val iv = box.getChildAt(0) as ImageView
                            val badge = box.getChildAt(1) as TextView
                            badge.text = "${position + 1} / $pageCount"
                            iv.tag = position
                            val cached = pageCache.get(position)
                            if (cached != null && !cached.isRecycled) {
                                iv.setImageBitmap(cached)
                                return
                            }
                            iv.setImageDrawable(null)
                            pdfRenderExecutor.execute {
                                if (closed.get()) return@execute
                                val rendered = synchronized(renderLock) {
                                    if (closed.get()) return@synchronized null
                                    runCatching {
                                        renderer.openPage(position).use { page ->
                                            val scale = (targetW.toFloat() / max(1, page.width).toFloat()).coerceIn(0.5f, 3.0f)
                                            val bw = (page.width * scale).roundToInt().coerceIn(64, 2048)
                                            val bh = (page.height * scale).roundToInt().coerceAtLeast(64).coerceAtMost(3200)
                                            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                                            bmp.eraseColor(Color.WHITE)
                                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                            bmp
                                        }
                                    }.getOrNull()
                                }
                                if (rendered != null) {
                                    pageCache.put(position, rendered)
                                    mainHandler.post {
                                        if (!closed.get() && iv.tag == position) {
                                            iv.setImageBitmap(rendered)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    addOnScrollListener(
                        object : RecyclerView.OnScrollListener() {
                            private var lastShownPage = 0
                            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                                val first = lm.findFirstVisibleItemPosition().coerceIn(0, pageCount - 1)
                                if (first != lastShownPage) {
                                    lastShownPage = first
                                    pageIndicator.text = L(
                                        "PDF · 第 ${first + 1} / $pageCount 页 · $formattedFileSize",
                                        "PDF · Page ${first + 1} / $pageCount · $formattedFileSize",
                                    )
                                }
                            }
                        },
                    )
                }
                root.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
                root.addView(View(activity).apply { setBackgroundColor(p.border) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(0.75f).coerceAtLeast(1)))

                val bottomActions = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setBackgroundColor(p.bgSurface)
                    setPadding(activity.dp(14f), activity.dp(10f), activity.dp(14f), activity.dp(14f))
                }
                val savePill = makeActionPillButton(activity, AppIcon.FOLDER_INPUT, L("保存", "Save")) {
                    saveResolvedFileWithToast(activity, file, att)
                }
                val sharePill = makeActionPillButton(activity, AppIcon.SHARE, L("分享", "Share")) {
                    shareResolvedFile(activity, file, att)
                }
                val openPill = makeActionPillButton(activity, AppIcon.FOLDER_OUTPUT, L("外部打开", "Open")) {
                    if (!openAttachmentExternally(activity, att.copy(uriString = Uri.fromFile(file).toString()), useChooser = true)) {
                        MiloToast.show(activity, L("未找到可打开 PDF 的外部应用", "No external PDF app found"))
                    }
                }
                bottomActions.addView(savePill, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8f) })
                bottomActions.addView(sharePill, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8f) })
                bottomActions.addView(openPill, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                root.addView(bottomActions)

                ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
                    val top = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()).top
                    val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                    topBar.setPadding(activity.dp(16f), top + activity.dp(12f), activity.dp(12f), activity.dp(10f))
                    bottomActions.setPadding(activity.dp(14f), activity.dp(10f), activity.dp(14f), nav + activity.dp(14f))
                    insets
                }
                setContentView(root)
                window?.apply {
                    WindowCompat.setDecorFitsSystemWindows(this, false)
                    setBackgroundDrawable(ColorDrawable(p.bgPrimary))
                    setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    DisplayRefreshRateHelper.applyPeakRefreshRate(this, activity, root)
                }
            }
        }
        registerManagedDialog(
            context = activity,
            dialog = dialog,
            onDismiss = {
                closed.set(true)
                pageCache.evictAll()
                pdfRenderExecutor.execute {
                    synchronized(renderLock) {
                        runCatching { renderer.close() }
                        runCatching { pfd.close() }
                    }
                }
            },
        )
        dialog.show()
    }

    /** Built-in audio player sheet with autoplay, seekbar, speed control, Save/Share/Open. */
    private fun showAudioPreviewDialog(
        activity: Activity,
        file: File,
        att: ComposerAttachment,
    ) {
        val p = AppStore.palette
        var mediaPlayer: MediaPlayer? = null
        var isPrepared = false
        var isScrubbing = false
        val speeds = floatArrayOf(1.0f, 1.25f, 1.5f, 2.0f, 0.75f)
        var speedIdx = 0

        val dialog = ComponentDialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val playIconIv = ImageView(activity).apply {
            setImageDrawable(AppIconDrawable(AppIcon.PAUSE, p.onAccent, activity.dpF(2f)))
        }
        val curTimeTv = TextView(activity).apply {
            text = "0:00"
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(p.textSecondary)
        }
        val totTimeTv = TextView(activity).apply {
            text = "0:00"
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(p.textSecondary)
        }
        val seekBar = SeekBar(activity).apply {
            max = 1000
            progress = 0
            progressTintList = ColorStateList.valueOf(p.accent)
            thumbTintList = ColorStateList.valueOf(p.accent)
            progressBackgroundTintList = ColorStateList.valueOf(p.borderStrong)
        }
        val speedBtn = TextView(activity).apply {
            text = "1.0x"
            textSize = 12.5f
            typeface = fontSemibold
            setTextColor(p.textPrimary)
            gravity = Gravity.CENTER
            setPadding(activity.dp(12f), activity.dp(8f), activity.dp(12f), activity.dp(8f))
            background = roundedBg(p.bgElevated, activity.dpF(12f), activity.dp(0.75f).coerceAtLeast(1), p.border)
        }

        val tickRunnable = object : Runnable {
            override fun run() {
                val mp = mediaPlayer ?: return
                if (isPrepared && !isScrubbing) {
                    val dur = runCatching { mp.duration }.getOrDefault(0).coerceAtLeast(1)
                    val pos = runCatching { mp.currentPosition }.getOrDefault(0).coerceIn(0, dur)
                    seekBar.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
                    curTimeTv.text = formatDurationMs(pos.toLong()) ?: "0:00"
                    totTimeTv.text = formatDurationMs(dur.toLong()) ?: "0:00"
                }
                if (dialog.isShowing) mainHandler.postDelayed(this, 200L)
            }
        }

        val playBtn = FrameLayout(activity).apply {
            contentDescription = L("播放或暂停音频", "Play or pause audio")
            background = roundedBg(p.accent, activity.dpF(24f))
            addView(playIconIv, FrameLayout.LayoutParams(activity.dp(20f), activity.dp(20f), Gravity.CENTER))
            setOnClickListener {
                val mp = mediaPlayer ?: return@setOnClickListener
                if (!isPrepared) return@setOnClickListener
                if (mp.isPlaying) {
                    mp.pause()
                    playIconIv.setImageDrawable(AppIconDrawable(AppIcon.PLAY, p.onAccent, activity.dpF(2f)))
                } else {
                    mp.start()
                    playIconIv.setImageDrawable(AppIconDrawable(AppIcon.PAUSE, p.onAccent, activity.dpF(2f)))
                }
            }
        }

        speedBtn.setOnClickListener {
            speedIdx = (speedIdx + 1) % speeds.size
            val sp = speeds[speedIdx]
            speedBtn.text = if (sp == 1.0f || sp == 2.0f) "${sp.toInt()}.0x" else "${sp}x"
            val mp = mediaPlayer
            if (mp != null && isPrepared) {
                runCatching {
                    val wasPlaying = mp.isPlaying
                    mp.playbackParams = PlaybackParams().setSpeed(sp)
                    if (!wasPlaying) mp.pause()
                }
            }
        }

        seekBar.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(sb: SeekBar?) {
                    isScrubbing = true
                }
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser || !isPrepared) return
                    val dur = runCatching { mediaPlayer?.duration ?: 0 }.getOrDefault(0).coerceAtLeast(1)
                    val targetMs = ((progress.toLong() * dur) / 1000L).toInt()
                    curTimeTv.text = formatDurationMs(targetMs.toLong()) ?: "0:00"
                }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    val mp = mediaPlayer
                    if (mp != null && isPrepared) {
                        val dur = runCatching { mp.duration }.getOrDefault(0).coerceAtLeast(1)
                        val targetMs = (((sb?.progress ?: 0).toLong() * dur) / 1000L)
                        runCatching { mp.seekTo(targetMs, MediaPlayer.SEEK_CLOSEST) }
                    }
                    isScrubbing = false
                }
            },
        )

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(20f), activity.dp(18f), activity.dp(20f), activity.dp(18f))
            background = roundedBg(p.bgSurface, activity.dpF(20f), activity.dp(0.75f).coerceAtLeast(1), p.borderStrong)
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            FrameLayout(activity).apply {
                background = roundedBg(p.bgElevated, activity.dpF(14f))
                addView(
                    ImageView(activity).apply {
                        layoutParams = FrameLayout.LayoutParams(activity.dp(22f), activity.dp(22f), Gravity.CENTER)
                        setImageDrawable(AppIconDrawable(AppIcon.VOICE, p.accent, activity.dpF(1.9f)))
                    },
                )
            },
            LinearLayout.LayoutParams(activity.dp(44f), activity.dp(44f)).apply { marginEnd = activity.dp(12f) },
        )
        val infoCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        infoCol.addView(
            TextView(activity).apply {
                text = att.name
                textSize = 15f
                typeface = fontSemibold
                setTextColor(p.textPrimary)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.MIDDLE
            },
        )
        infoCol.addView(
            TextView(activity).apply {
                text = "${att.inferredExtension()} · ${ComposerAttachment.formatByteCount(file.length())}"
                textSize = 12f
                typeface = fontRegular
                setTextColor(p.textMuted)
            },
        )
        header.addView(infoCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8f) })
        header.addView(
            FrameLayout(activity).apply {
                contentDescription = L("关闭音频播放", "Close audio player")
                background = roundedBg(p.bgElevated, activity.dpF(18f))
                addView(
                    ImageView(activity).apply {
                        layoutParams = FrameLayout.LayoutParams(activity.dp(16f), activity.dp(16f), Gravity.CENTER)
                        setImageDrawable(AppIconDrawable(AppIcon.CLOSE, p.textPrimary, activity.dpF(2f)))
                    },
                )
                setOnClickListener { dialog.dismiss() }
            },
            LinearLayout.LayoutParams(activity.dp(38f), activity.dp(38f)),
        )
        card.addView(header)

        val timeRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        timeRow.addView(curTimeTv)
        timeRow.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
        timeRow.addView(totTimeTv)
        card.addView(timeRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = activity.dp(16f) })
        card.addView(seekBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(40f)))

        val ctrlRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        ctrlRow.addView(speedBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = activity.dp(16f) })
        ctrlRow.addView(playBtn, LinearLayout.LayoutParams(activity.dp(48f), activity.dp(48f)))
        card.addView(ctrlRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = activity.dp(6f) })

        val actionRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        actionRow.addView(
            makeActionPillButton(activity, AppIcon.FOLDER_INPUT, L("保存", "Save")) {
                saveResolvedFileWithToast(activity, file, att)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8f) },
        )
        actionRow.addView(
            makeActionPillButton(activity, AppIcon.SHARE, L("分享", "Share")) {
                shareResolvedFile(activity, file, att)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8f) },
        )
        actionRow.addView(
            makeActionPillButton(activity, AppIcon.FOLDER_OUTPUT, L("打开", "Open")) {
                if (!openAttachmentExternally(activity, att.copy(uriString = Uri.fromFile(file).toString()), useChooser = true)) {
                    MiloToast.show(activity, L("未找到外部应用", "No external app found"))
                }
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        card.addView(actionRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = activity.dp(18f) })

        dialog.setContentView(card)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout((activity.resources.displayMetrics.widthPixels * 0.90f).roundToInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            DisplayRefreshRateHelper.applyPeakRefreshRate(this, activity, card)
        }
        registerManagedDialog(
            context = activity,
            dialog = dialog,
            onDismiss = {
                mainHandler.removeCallbacks(tickRunnable)
                runCatching { mediaPlayer?.stop() }
                runCatching { mediaPlayer?.release() }
                mediaPlayer = null
            },
        )
        dialog.show()

        runCatching {
            val mp = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnPreparedListener { ready ->
                    isPrepared = true
                    totTimeTv.text = formatDurationMs(ready.duration.toLong()) ?: "0:00"
                    ready.start()
                    playIconIv.setImageDrawable(AppIconDrawable(AppIcon.PAUSE, p.onAccent, activity.dpF(2f)))
                    mainHandler.post(tickRunnable)
                }
                setOnCompletionListener {
                    playIconIv.setImageDrawable(AppIconDrawable(AppIcon.PLAY, p.onAccent, activity.dpF(2f)))
                    seekBar.progress = 1000
                }
                setOnErrorListener { _, _, _ ->
                    MiloToast.show(activity, L("音频无法内置播放，请点击「打开」使用外部应用", "Cannot play audio inline; tap Open for external app"))
                    true
                }
                prepareAsync()
            }
            mediaPlayer = mp
        }.onFailure {
            dialog.dismiss()
            showFileInfoSheet(activity, file, att)
        }
    }

    /** Clean file card dialog for binary/document/archive files with Open With, Save to Downloads, and Share. */
    private fun showFileInfoSheet(
        activity: Activity,
        file: File,
        att: ComposerAttachment,
    ) {
        val p = AppStore.palette
        val ext = file.extension.uppercase(Locale.US).ifEmpty { att.inferredExtension().uppercase(Locale.US) }.ifEmpty { "FILE" }
        val mime = resolveMimeType(file, att)
        val dialog = ComponentDialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(activity.dp(22f), activity.dp(22f), activity.dp(22f), activity.dp(18f))
            background = roundedBg(p.bgSurface, activity.dpF(22f), activity.dp(0.75f).coerceAtLeast(1), p.borderStrong)
        }
        card.addView(
            FrameLayout(activity).apply {
                background = roundedBg(p.bgElevated, activity.dpF(18f), activity.dp(0.75f).coerceAtLeast(1), p.border)
                addView(
                    ImageView(activity).apply {
                        layoutParams = FrameLayout.LayoutParams(activity.dp(28f), activity.dp(28f), Gravity.CENTER)
                        setImageDrawable(AppIconDrawable(AppIcon.FILE, p.accent, activity.dpF(1.85f)))
                    },
                )
            },
            LinearLayout.LayoutParams(activity.dp(60f), activity.dp(60f)),
        )
        card.addView(
            TextView(activity).apply {
                text = att.name
                textSize = 16f
                typeface = fontSemibold
                setTextColor(p.textPrimary)
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.MIDDLE
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = activity.dp(12f)
            },
        )
        val metaLine = listOfNotNull(
            ext,
            ComposerAttachment.formatByteCount(file.length()),
            mime.takeIf { it != "*/*" },
        ).joinToString(" · ")
        card.addView(
            TextView(activity).apply {
                text = metaLine
                textSize = 12.5f
                typeface = fontRegular
                setTextColor(p.textMuted)
                gravity = Gravity.CENTER
                maxLines = 2
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = activity.dp(5f)
            },
        )

        val openPrimaryBtn = makeActionPillButton(activity, AppIcon.FOLDER_OUTPUT, L("用其他应用打开", "Open With App"), accent = true) {
            if (!openAttachmentExternally(activity, att.copy(uriString = Uri.fromFile(file).toString()), useChooser = true)) {
                MiloToast.show(activity, L("未找到可打开 .${ext.lowercase(Locale.US)} 文件的应用，可先保存到下载目录", "No app found to open .${ext.lowercase(Locale.US)} files; you can save to Downloads"))
            }
        }
        card.addView(
            openPrimaryBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = activity.dp(18f)
            },
        )

        val secondaryRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        secondaryRow.addView(
            makeActionPillButton(activity, AppIcon.FOLDER_INPUT, L("保存到下载", "Save")) {
                saveResolvedFileWithToast(activity, file, att)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8f) },
        )
        secondaryRow.addView(
            makeActionPillButton(activity, AppIcon.SHARE, L("分享", "Share")) {
                shareResolvedFile(activity, file, att)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        card.addView(
            secondaryRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = activity.dp(10f)
            },
        )

        val closeBtn = TextView(activity).apply {
            text = L("关闭", "Close")
            textSize = 14f
            typeface = fontMedium
            setTextColor(p.textSecondary)
            gravity = Gravity.CENTER
            minimumHeight = activity.dp(44f)
            setPadding(activity.dp(16f), activity.dp(10f), activity.dp(16f), activity.dp(10f))
            setOnClickListener { dialog.dismiss() }
        }
        card.addView(
            closeBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = activity.dp(6f)
            },
        )
        dialog.setContentView(card)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout((activity.resources.displayMetrics.widthPixels * 0.88f).roundToInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            DisplayRefreshRateHelper.applyPeakRefreshRate(this, activity, card)
        }
        registerManagedDialog(context = activity, dialog = dialog)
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
                    uploadError = if (oversize) L("超过 512 MB 上限", "Exceeds 512 MB limit") else null,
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
        val isLocalOnly = attachment.remotePath.isNullOrBlank() &&
            attachment.uriString?.let { it.startsWith("file://") || it.startsWith("content://") } == true
        val targetExecutor = if (isLocalOnly) decodeExecutor else networkDownloadExecutor
        targetExecutor.execute {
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

    private fun fetchOrLoadRemoteThumbFile(context: Context, att: ComposerAttachment, maxDim: Int): Pair<File, String?>? {
        val cand = listOfNotNull(att.remotePath, att.uriString)
            .map { it.trim() }
            .firstOrNull { it.contains("/v1/attachments/") } ?: return null
        val fileName = extractCandidateFileName(cand, att.name)
        val bucket = currentServerCacheBucket()
        val thumbDim = maxDim.coerceIn(128, 1024)
        val thumbDir = File(File(File(context.filesDir, "remote_attachments"), bucket), ".thumbs").apply { mkdirs() }
        // Bump filename suffix to _v2 so stale black video thumbs or unrotated EXIF thumbs refresh cleanly.
        val thumbFile = File(thumbDir, "${fileName}_${thumbDim}_v2.jpg")
        val durFile = File(thumbDir, "${thumbFile.name}.dur")
        fun readCachedDuration(): String? {
            val ms = runCatching { durFile.takeIf { it.exists() }?.readText()?.trim()?.toLongOrNull() }.getOrNull() ?: 0L
            return formatDurationMs(ms)
        }
        if (thumbFile.exists() && thumbFile.length() > 0L) return thumbFile to readCachedDuration()
        val lockObj = downloadLocks.computeIfAbsent("th/$bucket/$fileName/$thumbDim/v2") { Any() }
        synchronized(lockObj) {
            if (thumbFile.exists() && thumbFile.length() > 0L) return thumbFile to readCachedDuration()
            if (MiloRemoteClient.fetchAttachmentThumbBlocking(cand, thumbFile, thumbDim) &&
                thumbFile.exists() && thumbFile.length() > 0L
            ) {
                return thumbFile to readCachedDuration()
            }
        }
        return null
    }

    internal fun formatDurationMs(ms: Long): String? {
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

    internal fun candidateVideoFrameTimesUs(durationMs: Long): List<Long> {
        if (durationMs <= 0L) {
            return listOf(1_500_000L, 3_500_000L, 500_000L, 0L)
        }
        if (durationMs <= 1200L) {
            return listOf((durationMs * 350L), 0L).distinct()
        }
        val maxUs = ((durationMs - 150L).coerceAtLeast(0L)) * 1000L
        val raw = listOf(
            min(1_500_000L, durationMs * 120L),
            min(4_000_000L, durationMs * 220L),
            min(10_000_000L, durationMs * 380L),
            durationMs * 550L,
            500_000L,
            0L,
        )
        return raw.map { it.coerceIn(0L, maxUs) }.distinct()
    }

    internal fun scorePosterLumaSamples(lumaSamples: DoubleArray): Pair<Double, Boolean> {
        if (lumaSamples.isEmpty()) return 0.0 to false
        var sum = 0.0
        var sumSq = 0.0
        for (v in lumaSamples) {
            sum += v
            sumSq += v * v
        }
        val n = lumaSamples.size.toDouble()
        val mean = sum / n
        val variance = (sumSq / n - mean * mean).coerceAtLeast(0.0)
        val std = sqrt(variance)
        val midTone = min(mean, 255.0 - mean)
        val score = std + midTone * 0.35
        val acceptable = mean >= 22.0 && mean <= 242.0 && std >= 10.0
        return score to acceptable
    }

    internal fun scorePosterBitmap(bmp: Bitmap): Pair<Double, Boolean> {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return 0.0 to false
        val stepX = (w / 20).coerceAtLeast(1)
        val stepY = (h / 20).coerceAtLeast(1)
        val cols = (w + stepX - 1) / stepX
        val rows = (h + stepY - 1) / stepY
        val samples = DoubleArray(cols * rows)
        var idx = 0
        if (w.toLong() * h.toLong() <= 2_500_000L) {
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            var y = 0
            while (y < h) {
                val rowBase = y * w
                var x = 0
                while (x < w) {
                    val px = pixels[rowBase + x]
                    val r = (px shr 16) and 0xFF
                    val g = (px shr 8) and 0xFF
                    val b = px and 0xFF
                    samples[idx++] = r * 0.299 + g * 0.587 + b * 0.114
                    x += stepX
                }
                y += stepY
            }
        } else {
            val rowPixels = IntArray(w)
            var y = 0
            while (y < h) {
                bmp.getPixels(rowPixels, 0, w, 0, y, w, 1)
                var x = 0
                while (x < w) {
                    val px = rowPixels[x]
                    val r = (px shr 16) and 0xFF
                    val g = (px shr 8) and 0xFF
                    val b = px and 0xFF
                    samples[idx++] = r * 0.299 + g * 0.587 + b * 0.114
                    x += stepX
                }
                y += stepY
            }
        }
        return scorePosterLumaSamples(if (idx == samples.size) samples else samples.copyOf(idx))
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
            // (+ X-Milo-Duration-Ms sidecar) so video bubbles & high-res photos render instantly without pulling 50-500 MB payloads first.
            if (existingLocal == null && preferRemoteThumb && att.uriString?.startsWith("content://") != true) {
                val thumbResult = fetchOrLoadRemoteThumbFile(context, att, max(reqW, reqH))
                if (thumbResult != null) {
                    val (thumbFile, thumbDur) = thumbResult
                    val bmp = BitmapFactory.decodeFile(thumbFile.absolutePath)
                    if (bmp != null) {
                        return downscaleIfNeeded(bmp, reqW.coerceAtMost(2048), reqH.coerceAtMost(2048)) to thumbDur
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
                    var bestFrame: Bitmap? = null
                    var bestScore = -1.0
                    for (tUs in candidateVideoFrameTimesUs(durMs)) {
                        val candidate = runCatching {
                            retriever.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST)
                        }.getOrNull() ?: runCatching {
                            retriever.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        }.getOrNull() ?: continue
                        val (score, ok) = scorePosterBitmap(candidate)
                        if (bestFrame == null || score > bestScore) {
                            if (bestFrame != null && !bestFrame.isRecycled) {
                                bestFrame.recycle()
                            }
                            bestFrame = candidate
                            bestScore = score
                        } else if (!candidate.isRecycled) {
                            candidate.recycle()
                        }
                        if (ok) break
                    }
                    val finalFrame = bestFrame ?: retriever.frameAtTime
                    return (finalFrame?.let { downscaleIfNeeded(it, reqW, reqH) }) to durLabel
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
        val scaled = Bitmap.createScaledBitmap(bmp, dstW, dstH, true)
        if (scaled !== bmp && !bmp.isRecycled) {
            bmp.recycle()
        }
        return scaled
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
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (rotated !== bmp && !bmp.isRecycled) {
                bmp.recycle()
            }
            rotated
        } catch (_: Throwable) {
            bmp
        }
    }

    private fun findAnyCachedBitmapFor(att: ComposerAttachment): Bitmap? {
        val sourceKey = att.remotePath?.takeIf { it.isNotBlank() }
            ?: att.uriString?.takeIf { it.isNotBlank() }
            ?: return null
        val snapshot = bitmapCache.snapshot()
        return snapshot.entries
            .firstOrNull { (k, v) -> k.startsWith("${sourceKey}_") && !v.isRecycled }
            ?.value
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
        var isDismissing = false
        var activeVideoPage: InlineVideoPageView? = null
        var isUserScrubbing = false
        val playbackSpeeds = floatArrayOf(1.0f, 1.25f, 1.5f, 2.0f, 0.75f)
        var currentSpeedIndex = 0
        var isMuted = false

        val root = FrameLayout(activity)
        // Pure opaque OLED black backdrop — eliminates chat text bleed-through behind photos & videos;
        // alpha dynamically fades ONLY during open spring and interactive vertical pull-to-dismiss.
        val backdropView = View(activity).apply {
            setBackgroundColor(Color.BLACK)
            alpha = 0f
        }
        root.addView(backdropView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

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
                    @Suppress("DEPRECATION")
                    statusBarColor = Color.TRANSPARENT
                    @Suppress("DEPRECATION")
                    navigationBarColor = Color.TRANSPARENT
                    WindowInsetsControllerCompat(this, decorView).apply {
                        isAppearanceLightStatusBars = false
                        isAppearanceLightNavigationBars = false
                    }
                    DisplayRefreshRateHelper.applyPeakRefreshRate(this, activity, root)
                }
            }
        }

        val pageHolders = HashMap<Int, MediaPageHolder>()

        val topBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xD8000000.toInt(), 0x77000000, 0x00000000),
            )
            setPadding(activity.dp(16f), activity.dp(12f), activity.dp(12f), activity.dp(18f))
        }
        val titleView = TextView(activity).apply {
            textSize = 15f
            typeface = fontSemibold
            setTextColor(0xFFECECEC.toInt())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        val indexPill = TextView(activity).apply {
            textSize = 12.5f
            typeface = fontMedium
            setTextColor(0xFFECECEC.toInt())
            setPadding(activity.dp(10f), activity.dp(4f), activity.dp(10f), activity.dp(4f))
            background = roundedBg(0x38FFFFFF, activity.dpF(12f))
        }
        val closeCircle = FrameLayout(activity).apply {
            contentDescription = L("关闭媒体预览", "Close media viewer")
            background = roundedBg(0x38FFFFFF, activity.dpF(22f))
            addView(
                ImageView(activity).apply {
                    layoutParams = FrameLayout.LayoutParams(activity.dp(18f), activity.dp(18f), Gravity.CENTER)
                    setImageDrawable(AppIconDrawable(AppIcon.CLOSE, 0xFFFFFFFF.toInt(), activity.dpF(2.1f)))
                },
            )
        }
        topBar.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(10f) })
        topBar.addView(indexPill, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = activity.dp(10f) })
        topBar.addView(closeCircle, LinearLayout.LayoutParams(activity.dp(44f), activity.dp(44f)))

        // Bottom overlay: subtle gradient scrim containing:
        // 1) videoControlDeck (stacked cleanly ABOVE actionRow — impossible to overlap actions or system gesture bar!)
        // 2) actionRow (< Save Share Open >)
        val bottomContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xE6000000.toInt(), 0x99000000.toInt(), 0x00000000),
            )
            setPadding(activity.dp(14f), activity.dp(18f), activity.dp(14f), activity.dp(16f))
        }

        val videoControlDeck = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(activity.dp(6f), activity.dp(6f), activity.dp(6f), activity.dp(10f))
        }
        val scrubTooltip = TextView(activity).apply {
            textSize = 13f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(activity.dp(12f), activity.dp(5f), activity.dp(12f), activity.dp(5f))
            background = roundedBg(0xCC171717.toInt(), activity.dpF(12f), activity.dp(0.75f).coerceAtLeast(1), 0x44FFFFFF)
            visibility = View.GONE
            gravity = Gravity.CENTER
        }
        videoControlDeck.addView(
            scrubTooltip,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = activity.dp(6f)
            },
        )
        val scrubRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val videoCurTimeTv = TextView(activity).apply {
            text = "0:00"
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(0xFFECECEC.toInt())
            minWidth = activity.dp(40f)
        }
        val videoDurTimeTv = TextView(activity).apply {
            text = "0:00"
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(0xFFB4B4B4.toInt())
            minWidth = activity.dp(40f)
            gravity = Gravity.END
        }
        val videoSeekBar = SeekBar(activity).apply {
            max = 1000
            progress = 0
            secondaryProgress = 0
            minimumHeight = activity.dp(44f)
            setPadding(activity.dp(10f), activity.dp(10f), activity.dp(10f), activity.dp(10f))
            progressTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
            thumbTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
            progressBackgroundTintList = ColorStateList.valueOf(0x55FFFFFF)
            secondaryProgressTintList = ColorStateList.valueOf(0x77FFFFFF)
            contentDescription = L("视频播放进度条", "Video seek bar")
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                if (v.width > 0 && v.height > 0) {
                    ViewCompat.setSystemGestureExclusionRects(v, listOf(Rect(0, 0, v.width, v.height)))
                }
            }
        }
        scrubRow.addView(videoCurTimeTv)
        scrubRow.addView(videoSeekBar, LinearLayout.LayoutParams(0, activity.dp(44f), 1f).apply {
            marginStart = activity.dp(4f)
            marginEnd = activity.dp(4f)
        })
        scrubRow.addView(videoDurTimeTv)
        videoControlDeck.addView(scrubRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val videoTransportRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(2f), activity.dp(2f), activity.dp(2f), 0)
        }
        val videoPlayPauseIcon = ImageView(activity).apply {
            setImageDrawable(AppIconDrawable(AppIcon.PLAY, 0xFFFFFFFF.toInt(), activity.dpF(2f)))
        }
        val videoPlayPauseBtn = FrameLayout(activity).apply {
            contentDescription = L("播放或暂停视频", "Play or pause video")
            background = roundedBg(0x33FFFFFF, activity.dpF(20f))
            addView(videoPlayPauseIcon, FrameLayout.LayoutParams(activity.dp(18f), activity.dp(18f), Gravity.CENTER))
        }
        val videoMuteBtn = TextView(activity).apply {
            text = L("声音", "Sound")
            textSize = 12.5f
            typeface = fontMedium
            setTextColor(0xFFECECEC.toInt())
            gravity = Gravity.CENTER
            minimumHeight = activity.dp(38f)
            setPadding(activity.dp(12f), activity.dp(6f), activity.dp(12f), activity.dp(6f))
            background = roundedBg(0x2BFFFFFF, activity.dpF(16f))
            contentDescription = L("切换静音", "Toggle mute")
        }
        val videoSpeedBtn = TextView(activity).apply {
            text = "1.0x"
            textSize = 12.5f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(0xFFECECEC.toInt())
            gravity = Gravity.CENTER
            minimumHeight = activity.dp(38f)
            setPadding(activity.dp(12f), activity.dp(6f), activity.dp(12f), activity.dp(6f))
            background = roundedBg(0x2BFFFFFF, activity.dpF(16f))
            contentDescription = L("切换倍速", "Change playback speed")
        }
        val videoSeekBackBtn = TextView(activity).apply {
            text = "-10s"
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(0xFFECECEC.toInt())
            gravity = Gravity.CENTER
            minimumHeight = activity.dp(38f)
            setPadding(activity.dp(10f), activity.dp(6f), activity.dp(10f), activity.dp(6f))
            background = roundedBg(0x22FFFFFF, activity.dpF(16f))
            contentDescription = L("快退 10 秒", "Rewind 10 seconds")
        }
        val videoSeekFwdBtn = TextView(activity).apply {
            text = "+10s"
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(0xFFECECEC.toInt())
            gravity = Gravity.CENTER
            minimumHeight = activity.dp(38f)
            setPadding(activity.dp(10f), activity.dp(6f), activity.dp(10f), activity.dp(6f))
            background = roundedBg(0x22FFFFFF, activity.dpF(16f))
            contentDescription = L("快进 10 秒", "Forward 10 seconds")
        }
        videoTransportRow.addView(videoPlayPauseBtn, LinearLayout.LayoutParams(activity.dp(40f), activity.dp(40f)).apply { marginEnd = activity.dp(8f) })
        videoTransportRow.addView(videoSeekBackBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, activity.dp(38f)).apply { marginEnd = activity.dp(6f) })
        videoTransportRow.addView(videoSeekFwdBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, activity.dp(38f)))
        videoTransportRow.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
        videoTransportRow.addView(videoMuteBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, activity.dp(38f)).apply { marginEnd = activity.dp(6f) })
        videoTransportRow.addView(videoSpeedBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, activity.dp(38f)))
        videoControlDeck.addView(videoTransportRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        bottomContainer.addView(videoControlDeck)

        val actionRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        fun makeDarkFooterBtn(icon: AppIcon, label: String, onTap: () -> Unit): LinearLayout {
            return LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                minimumHeight = activity.dp(42f)
                contentDescription = label
                setPadding(activity.dp(15f), activity.dp(9f), activity.dp(15f), activity.dp(9f))
                background = roundedBg(0x2EFFFFFF, activity.dpF(18f), activity.dp(0.5f).coerceAtLeast(1), 0x38FFFFFF)
                addView(
                    ImageView(activity).apply {
                        layoutParams = LinearLayout.LayoutParams(activity.dp(15f), activity.dp(15f)).apply { marginEnd = activity.dp(6f) }
                        setImageDrawable(AppIconDrawable(icon, 0xFFECECEC.toInt(), activity.dpF(1.85f)))
                    },
                )
                addView(
                    TextView(activity).apply {
                        text = label
                        textSize = 13.5f
                        typeface = fontMedium
                        setTextColor(0xFFECECEC.toInt())
                    },
                )
                setOnClickListener {
                    onTap()
                }
            }
        }
        val prevBtn = FrameLayout(activity).apply {
            contentDescription = L("上一项", "Previous item")
            background = roundedBg(0x2EFFFFFF, activity.dpF(21f))
            addView(
                ImageView(activity).apply {
                    layoutParams = FrameLayout.LayoutParams(activity.dp(18f), activity.dp(18f), Gravity.CENTER)
                    setImageDrawable(AppIconDrawable(AppIcon.BACK, 0xFFFFFFFF.toInt(), activity.dpF(2f)))
                },
            )
        }
        val nextBtn = FrameLayout(activity).apply {
            contentDescription = L("下一项", "Next item")
            background = roundedBg(0x2EFFFFFF, activity.dpF(21f))
            addView(
                ImageView(activity).apply {
                    layoutParams = FrameLayout.LayoutParams(activity.dp(18f), activity.dp(18f), Gravity.CENTER)
                    setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, 0xFFFFFFFF.toInt(), activity.dpF(2f)))
                },
            )
        }

        fun launchShareWithUri(att: ComposerAttachment, contentUri: Uri?) {
            if (contentUri == null) {
                MiloToast.show(activity, L("无法获取媒体文件以供分享", "Unable to access media file for sharing"))
                return
            }
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = if (isVideoAttachment(att)) "video/*" else "image/*"
                putExtra(Intent.EXTRA_TEXT, att.name)
                putExtra(Intent.EXTRA_STREAM, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching {
                activity.startActivity(Intent.createChooser(sendIntent, L("分享附件", "Share Attachment")))
            }.onFailure {
                MiloToast.show(activity, L("未找到可用的分享应用", "No sharing app found"))
            }
        }

        val saveBtn = makeDarkFooterBtn(AppIcon.FOLDER_INPUT, L("保存", "Save")) {
            val att = visualItems[currentIndex]
            val appCtx = activity.applicationContext
            networkDownloadExecutor.execute {
                val localFile = resolveLocalFile(appCtx, att)
                val targetFile = if (localFile != null) {
                    localFile
                } else {
                    mainHandler.post {
                        if (!activity.isDestroyed) {
                            MiloToast.show(activity, L("正在下载原文件以保存…", "Downloading original file to save…"))
                        }
                    }
                    resolveOrDownloadFileBlocking(appCtx, att)
                }
                val msg = if (targetFile != null) {
                    saveAttachmentToDeviceBlocking(appCtx, targetFile, att).second
                } else {
                    L("下载失败，无法保存到相册", "Download failed, cannot save to Gallery")
                }
                mainHandler.post {
                    if (!activity.isDestroyed) MiloToast.show(activity, msg)
                }
            }
        }
        val shareBtn = makeDarkFooterBtn(AppIcon.SHARE, L("分享", "Share")) {
            val att = visualItems[currentIndex]
            val rawUri = att.uriString?.trim().orEmpty()
            val uri = rawUri.takeIf { it.isNotEmpty() }?.let { Uri.parse(it) }
            if (uri != null && uri.scheme == "content") {
                launchShareWithUri(att, uri)
                return@makeDarkFooterBtn
            }
            val appCtx = activity.applicationContext
            networkDownloadExecutor.execute {
                val localFile = resolveLocalFile(appCtx, att)
                val resolved = if (localFile != null) {
                    localFile
                } else {
                    mainHandler.post {
                        if (!activity.isDestroyed) {
                            MiloToast.show(activity, L("正在下载附件以便分享…", "Downloading attachment to share…"))
                        }
                    }
                    resolveOrDownloadFileBlocking(appCtx, att)
                }
                val fetchedUri = resolved?.let {
                    runCatching { FileProvider.getUriForFile(appCtx, "${appCtx.packageName}.fileprovider", it) }.getOrNull()
                }
                mainHandler.post {
                    if (!activity.isDestroyed) launchShareWithUri(att, fetchedUri)
                }
            }
        }
        val openExtBtn = makeDarkFooterBtn(AppIcon.FOLDER_OUTPUT, L("打开", "Open")) {
            val att = visualItems[currentIndex]
            activeVideoPage?.pausePlayback()
            val appCtx = activity.applicationContext
            networkDownloadExecutor.execute {
                val localFile = resolveLocalFile(appCtx, att)
                val fetched = if (localFile != null) {
                    localFile
                } else {
                    mainHandler.post {
                        if (!activity.isDestroyed) {
                            MiloToast.show(activity, L("正在下载原文件…", "Downloading original file…"))
                        }
                    }
                    resolveOrDownloadFileBlocking(appCtx, att)
                }
                mainHandler.post {
                    if (activity.isDestroyed) return@post
                    if (fetched == null || !openAttachmentExternally(activity, att.copy(uriString = Uri.fromFile(fetched).toString()), useChooser = true)) {
                        MiloToast.show(activity, L("无法在外部打开该媒体", "Unable to open media externally"))
                    }
                }
            }
        }

        actionRow.addView(prevBtn, LinearLayout.LayoutParams(activity.dp(42f), activity.dp(42f)).apply { marginEnd = activity.dp(8f) })
        actionRow.addView(saveBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = activity.dp(8f) })
        actionRow.addView(shareBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = activity.dp(8f) })
        actionRow.addView(openExtBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        actionRow.addView(nextBtn, LinearLayout.LayoutParams(activity.dp(42f), activity.dp(42f)).apply { marginStart = activity.dp(8f) })
        bottomContainer.addView(actionRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        lateinit var autoHideChromeRunnable: Runnable
        fun setChromeVisible(visible: Boolean, animate: Boolean = true) {
            chromeVisible = visible
            mainHandler.removeCallbacks(autoHideChromeRunnable)
            if (visible) {
                topBar.visibility = View.VISIBLE
                bottomContainer.visibility = View.VISIBLE
                if (animate) {
                    topBar.animate().cancel()
                    bottomContainer.animate().cancel()
                    topBar.animate().alpha(1f).setDuration(MiloMotion.QUICK_MS).setInterpolator(MiloMotion.EASE_OUT).start()
                    bottomContainer.animate().alpha(1f).setDuration(MiloMotion.QUICK_MS).setInterpolator(MiloMotion.EASE_OUT).start()
                } else {
                    topBar.alpha = 1f
                    bottomContainer.alpha = 1f
                }
                if (activeVideoPage?.isPlayingNow() == true && !isUserScrubbing) {
                    mainHandler.postDelayed(autoHideChromeRunnable, 3500L)
                }
            } else {
                if (animate) {
                    topBar.animate().cancel()
                    bottomContainer.animate().cancel()
                    topBar.animate().alpha(0f).setDuration(MiloMotion.QUICK_MS).setInterpolator(MiloMotion.EASE_OUT).withEndAction {
                        if (!chromeVisible) topBar.visibility = View.GONE
                    }.start()
                    bottomContainer.animate().alpha(0f).setDuration(MiloMotion.QUICK_MS).setInterpolator(MiloMotion.EASE_OUT).withEndAction {
                        if (!chromeVisible) bottomContainer.visibility = View.GONE
                    }.start()
                } else {
                    topBar.alpha = 0f
                    bottomContainer.alpha = 0f
                    topBar.visibility = View.GONE
                    bottomContainer.visibility = View.GONE
                }
            }
        }
        autoHideChromeRunnable = Runnable {
            if (chromeVisible && !isUserScrubbing && activeVideoPage?.isPlayingNow() == true) {
                setChromeVisible(false, animate = true)
            }
        }
        fun scheduleAutoHideIfPlaying() {
            mainHandler.removeCallbacks(autoHideChromeRunnable)
            if (chromeVisible && !isUserScrubbing && activeVideoPage?.isPlayingNow() == true) {
                mainHandler.postDelayed(autoHideChromeRunnable, 3500L)
            }
        }

        fun updateVideoHudControls(vp: InlineVideoPageView?) {
            if (vp == null) {
                videoControlDeck.visibility = View.GONE
                return
            }
            videoControlDeck.visibility = View.VISIBLE
            val playing = vp.isPlayingNow()
            videoPlayPauseIcon.setImageDrawable(
                AppIconDrawable(if (playing) AppIcon.PAUSE else AppIcon.PLAY, 0xFFFFFFFF.toInt(), activity.dpF(2f)),
            )
            val dur = vp.durationMs().coerceAtLeast(0)
            val pos = vp.currentPositionMs().coerceIn(0, max(1, dur))
            if (!isUserScrubbing) {
                videoCurTimeTv.text = formatDurationMs(pos.toLong()) ?: "0:00"
                videoDurTimeTv.text = formatDurationMs(dur.toLong()) ?: "0:00"
                videoSeekBar.progress = if (dur > 0) ((pos * 1000L) / dur).toInt().coerceIn(0, 1000) else 0
            }
            videoMuteBtn.text = if (isMuted) L("静音", "Muted") else L("声音", "Sound")
            val sp = playbackSpeeds[currentSpeedIndex]
            videoSpeedBtn.text = if (sp == 1.0f || sp == 2.0f) "${sp.toInt()}.0x" else "${sp}x"
        }

        val videoProgressTick = object : Runnable {
            override fun run() {
                val vp = activeVideoPage
                if (vp != null && dialog.isShowing) {
                    updateVideoHudControls(vp)
                    mainHandler.postDelayed(this, 200L)
                }
            }
        }

        videoPlayPauseBtn.setOnClickListener {
            activeVideoPage?.togglePlayPause()
            updateVideoHudControls(activeVideoPage)
            scheduleAutoHideIfPlaying()
        }
        videoSeekBackBtn.setOnClickListener {
            activeVideoPage?.seekRelativeMs(-10_000)
            updateVideoHudControls(activeVideoPage)
            scheduleAutoHideIfPlaying()
        }
        videoSeekFwdBtn.setOnClickListener {
            activeVideoPage?.seekRelativeMs(10_000)
            updateVideoHudControls(activeVideoPage)
            scheduleAutoHideIfPlaying()
        }
        videoMuteBtn.setOnClickListener {
            isMuted = !isMuted
            activeVideoPage?.setMuted(isMuted)
            updateVideoHudControls(activeVideoPage)
            scheduleAutoHideIfPlaying()
        }
        videoSpeedBtn.setOnClickListener {
            currentSpeedIndex = (currentSpeedIndex + 1) % playbackSpeeds.size
            activeVideoPage?.setSpeed(playbackSpeeds[currentSpeedIndex])
            updateVideoHudControls(activeVideoPage)
            scheduleAutoHideIfPlaying()
        }
        videoSeekBar.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(sb: SeekBar?) {
                    isUserScrubbing = true
                    mainHandler.removeCallbacks(autoHideChromeRunnable)
                    scrubTooltip.visibility = View.VISIBLE
                }

                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val dur = activeVideoPage?.durationMs() ?: 0
                    val targetMs = if (dur > 0) ((progress.toLong() * dur) / 1000L) else 0L
                    val curStr = formatDurationMs(targetMs) ?: "0:00"
                    val totStr = formatDurationMs(dur.toLong()) ?: "0:00"
                    videoCurTimeTv.text = curStr
                    scrubTooltip.text = "$curStr / $totStr"
                }

                override fun onStopTrackingTouch(sb: SeekBar?) {
                    val dur = activeVideoPage?.durationMs() ?: 0
                    if (dur > 0) {
                        val targetMs = (((sb?.progress ?: 0).toLong() * dur) / 1000L).toInt()
                        activeVideoPage?.seekToMs(targetMs)
                    }
                    isUserScrubbing = false
                    scrubTooltip.visibility = View.GONE
                    updateVideoHudControls(activeVideoPage)
                    scheduleAutoHideIfPlaying()
                }
            },
        )

        val layoutManager = LinearLayoutManager(activity, LinearLayoutManager.HORIZONTAL, false)
        val snapHelper = PagerSnapHelper()

        fun dismissWithAnimation() {
            if (isDismissing) return
            isDismissing = true
            dialog.dismiss()
        }

        val dismissLayout = DismissDragLayout(
            context = activity,
            canStartVerticalDismiss = {
                val curHolder = pageHolders[currentIndex]
                val zoomed = curHolder?.zoomImage?.isZoomedIn() == true
                !zoomed && !isUserScrubbing
            },
            onDragProgress = { progress ->
                backdropView.alpha = (1f - progress * 0.78f).coerceIn(0.12f, 1f)
                if (progress > 0.04f) {
                    topBar.alpha = (1f - progress * 3.5f).coerceIn(0f, 1f)
                    bottomContainer.alpha = (1f - progress * 3.5f).coerceIn(0f, 1f)
                } else if (chromeVisible) {
                    topBar.alpha = 1f
                    bottomContainer.alpha = 1f
                }
            },
            onDragSettled = {
                backdropView.alpha = 1f
                if (chromeVisible) {
                    topBar.alpha = 1f
                    bottomContainer.alpha = 1f
                }
            },
            onDismissTriggered = {
                dismissWithAnimation()
            },
        )

        val pager = RecyclerView(activity).apply {
            this.layoutManager = layoutManager
            overScrollMode = View.OVER_SCROLL_NEVER
            setHasFixedSize(true)
            setItemViewCacheSize(2)
        }
        snapHelper.attachToRecyclerView(pager)

        fun onPageActivated(newIdx: Int, autoPlayVideo: Boolean) {
            val safeIdx = newIdx.coerceIn(0, visualItems.lastIndex)
            val prevVideo = activeVideoPage
            currentIndex = safeIdx
            val att = visualItems[safeIdx]
            titleView.text = att.name
            if (visualItems.size > 1) {
                indexPill.visibility = View.VISIBLE
                indexPill.text = "${safeIdx + 1} / ${visualItems.size}"
                prevBtn.visibility = View.VISIBLE
                nextBtn.visibility = View.VISIBLE
                prevBtn.alpha = if (safeIdx > 0) 1f else 0.32f
                nextBtn.alpha = if (safeIdx < visualItems.lastIndex) 1f else 0.32f
                prevBtn.isEnabled = safeIdx > 0
                nextBtn.isEnabled = safeIdx < visualItems.lastIndex
            } else {
                indexPill.visibility = View.GONE
                prevBtn.visibility = View.GONE
                nextBtn.visibility = View.GONE
            }

            pageHolders.forEach { (pos, h) ->
                if (pos != safeIdx) {
                    h.videoPage?.pausePlayback()
                    h.zoomImage?.resetZoom()
                }
            }

            val curHolder = pageHolders[safeIdx]
            val newVideo = curHolder?.videoPage
            if (prevVideo != null && prevVideo !== newVideo) {
                prevVideo.pausePlayback()
            }
            activeVideoPage = newVideo
            mainHandler.removeCallbacks(videoProgressTick)
            if (newVideo != null) {
                newVideo.setMuted(isMuted)
                newVideo.setSpeed(playbackSpeeds[currentSpeedIndex])
                updateVideoHudControls(newVideo)
                if (autoPlayVideo) {
                    newVideo.ensureLoadedAndPlay()
                }
                mainHandler.post(videoProgressTick)
                setChromeVisible(true, animate = true)
            } else {
                videoControlDeck.visibility = View.GONE
                mainHandler.removeCallbacks(autoHideChromeRunnable)
            }
        }

        val galleryAdapter = object : RecyclerView.Adapter<MediaPageHolder>() {
            override fun getItemCount(): Int = visualItems.size

            override fun getItemViewType(position: Int): Int =
                if (isVideoAttachment(visualItems[position])) 1 else 0

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MediaPageHolder {
                val pageFrame = FrameLayout(activity).apply {
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                }
                return if (viewType == 1) {
                    val vp = InlineVideoPageView(
                        activity = activity,
                        onSingleTap = {
                            setChromeVisible(!chromeVisible, animate = true)
                        },
                        onPlaybackStateChanged = {
                            if (activeVideoPage != null) {
                                updateVideoHudControls(activeVideoPage)
                                scheduleAutoHideIfPlaying()
                            }
                        },
                    )
                    pageFrame.addView(vp, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    MediaPageHolder(pageFrame, zoomImage = null, videoPage = vp, statusBox = null, statusLabel = null, statusProgress = null, statusRetry = null)
                } else {
                    val zi = ZoomableImageView(activity).apply {
                        onSingleTap = { setChromeVisible(!chromeVisible, animate = true) }
                    }
                    val statusBox = LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        setPadding(activity.dp(18f), activity.dp(12f), activity.dp(18f), activity.dp(12f))
                        background = roundedBg(0xCC171717.toInt(), activity.dpF(16f), activity.dp(0.75f).coerceAtLeast(1), 0x33FFFFFF)
                        visibility = View.GONE
                    }
                    val statusLabel = TextView(activity).apply {
                        text = L("正在加载高清图片…", "Loading high-res image…")
                        textSize = 13f
                        typeface = fontMedium
                        setTextColor(0xFFECECEC.toInt())
                    }
                    val statusProgress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = 100
                        isIndeterminate = true
                        progressTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
                        indeterminateTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
                    }
                    val statusRetry = TextView(activity).apply {
                        text = L("重试", "Retry")
                        textSize = 13f
                        typeface = fontMedium
                        setTextColor(0xFFFFFFFF.toInt())
                        setPadding(activity.dp(16f), activity.dp(7f), activity.dp(16f), activity.dp(7f))
                        background = roundedBg(0x33FFFFFF, activity.dpF(12f))
                        visibility = View.GONE
                    }
                    statusBox.addView(statusLabel)
                    statusBox.addView(statusProgress, LinearLayout.LayoutParams(activity.dp(170f), activity.dp(5f)).apply { topMargin = activity.dp(8f) })
                    statusBox.addView(statusRetry, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = activity.dp(10f) })
                    pageFrame.addView(zi, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    pageFrame.addView(statusBox, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
                    MediaPageHolder(pageFrame, zoomImage = zi, videoPage = null, statusBox = statusBox, statusLabel = statusLabel, statusProgress = statusProgress, statusRetry = statusRetry)
                }
            }

            override fun onBindViewHolder(holder: MediaPageHolder, position: Int) {
                val att = visualItems[position]
                holder.boundPos = position
                pageHolders[position] = holder
                val dm = activity.resources.displayMetrics
                if (holder.videoPage != null) {
                    holder.videoPage.bind(att, dm.widthPixels, dm.heightPixels)
                    if (position == currentIndex) {
                        onPageActivated(position, autoPlayVideo = true)
                    }
                } else if (holder.zoomImage != null) {
                    val zi = holder.zoomImage
                    val statusBox = holder.statusBox!!
                    val statusLabel = holder.statusLabel!!
                    val statusProgress = holder.statusProgress!!
                    val statusRetry = holder.statusRetry!!
                    fun loadFullImage() {
                        zi.tag = att.id
                        val previewBmp = findAnyCachedBitmapFor(att)
                        if (previewBmp != null) {
                            zi.setImageBitmap(previewBmp)
                            statusBox.visibility = View.GONE
                        } else {
                            zi.setImageBitmap(null)
                            statusLabel.text = L("正在加载图片…", "Loading image…")
                            statusProgress.visibility = View.VISIBLE
                            statusRetry.visibility = View.GONE
                            statusBox.visibility = View.VISIBLE
                        }
                        bindThumbnail(
                            imageView = zi,
                            attachment = att,
                            reqWidthPx = max(dm.widthPixels * 2, 1600),
                            reqHeightPx = max(dm.heightPixels * 2, 1600),
                            fullResolution = true,
                        ) { ok ->
                            if (zi.tag != att.id) return@bindThumbnail
                            if (ok) {
                                statusBox.visibility = View.GONE
                            } else if (previewBmp == null) {
                                statusLabel.text = L("图片加载失败，请检查网络连接", "Failed to load image. Check network connection")
                                statusProgress.visibility = View.GONE
                                statusRetry.visibility = View.VISIBLE
                                statusRetry.setOnClickListener { loadFullImage() }
                                statusBox.visibility = View.VISIBLE
                            }
                        }
                    }
                    loadFullImage()
                }
            }

            override fun onViewRecycled(holder: MediaPageHolder) {
                if (pageHolders[holder.boundPos] === holder) {
                    pageHolders.remove(holder.boundPos)
                }
                holder.videoPage?.releasePlayer()
                holder.zoomImage?.setImageBitmap(null)
                super.onViewRecycled(holder)
            }
        }
        pager.adapter = galleryAdapter
        pager.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                        val snapView = snapHelper.findSnapView(layoutManager) ?: return
                        val pos = layoutManager.getPosition(snapView)
                        if (pos != RecyclerView.NO_POSITION && pos != currentIndex) {
                            onPageActivated(pos, autoPlayVideo = true)
                        }
                    }
                }
            },
        )

        dismissLayout.addView(pager, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(dismissLayout, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(topBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        root.addView(bottomContainer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        prevBtn.setOnClickListener {
            if (currentIndex > 0) {
                pager.smoothScrollToPosition(currentIndex - 1)
            }
        }
        nextBtn.setOnClickListener {
            if (currentIndex < visualItems.lastIndex) {
                pager.smoothScrollToPosition(currentIndex + 1)
            }
        }
        closeCircle.setOnClickListener {
            dismissWithAnimation()
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()).top
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            topBar.setPadding(activity.dp(16f), top + activity.dp(10f), activity.dp(12f), activity.dp(18f))
            // Generous clearance above system gesture bar so actionRow + videoControlDeck never collide with OS gestures
            bottomContainer.setPadding(activity.dp(14f), activity.dp(16f), activity.dp(14f), nav + activity.dp(16f))
            insets
        }

        val enterSpring = ChoreographerSpringAnimator(
            stiffness = 500f,
            dampingRatio = 0.92f,
            onUpdate = { pos ->
                val frac = (pos / 1000f).coerceIn(0f, 1.04f)
                backdropView.alpha = frac.coerceIn(0f, 1f)
                val sc = 0.93f + 0.07f * frac
                dismissLayout.scaleX = sc
                dismissLayout.scaleY = sc
                dismissLayout.alpha = frac.coerceIn(0f, 1f)
            },
        )

        dialog.onBackPressedDispatcher.addCallback(
            dialog,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    dismissWithAnimation()
                }
            },
        )
        registerManagedDialog(
            context = activity,
            dialog = dialog,
            onDismiss = {
                mainHandler.removeCallbacks(autoHideChromeRunnable)
                mainHandler.removeCallbacks(videoProgressTick)
                enterSpring.stop()
                pageHolders.values.forEach { it.videoPage?.releasePlayer() }
                pageHolders.clear()
                activeVideoPage = null
            },
        )

        pager.scrollToPosition(currentIndex)
        dialog.show()
        pager.post {
            onPageActivated(currentIndex, autoPlayVideo = true)
        }
        enterSpring.animateTo(0f, 1000f)
    }

    private class MediaPageHolder(
        itemView: View,
        val zoomImage: ZoomableImageView?,
        val videoPage: InlineVideoPageView?,
        val statusBox: LinearLayout?,
        val statusLabel: TextView?,
        val statusProgress: ProgressBar?,
        val statusRetry: TextView?,
    ) : RecyclerView.ViewHolder(itemView) {
        var boundPos: Int = -1
    }

    /**
     * Vertical pull-down/up-to-dismiss container wrapping the full-screen gallery pager.
     * Cooperates seamlessly with horizontal RecyclerView swiping and pinch-to-zoom.
     */
    private class DismissDragLayout(
        context: Context,
        private val canStartVerticalDismiss: () -> Boolean,
        private val onDragProgress: (Float) -> Unit,
        private val onDragSettled: () -> Unit,
        private val onDismissTriggered: () -> Unit,
    ) : FrameLayout(context) {

        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var isVerticalDragging = false
        private var velocityTracker: VelocityTracker? = null

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x
                    downY = ev.y
                    isVerticalDragging = false
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain().also { it.addMovement(ev) }
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    isVerticalDragging = false
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(ev)
                    if (ev.pointerCount > 1 || !canStartVerticalDismiss()) {
                        return false
                    }
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    if (abs(dy) > touchSlop * 1.15f && abs(dy) > abs(dx) * 1.35f) {
                        isVerticalDragging = true
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isVerticalDragging = false
                    velocityTracker?.recycle()
                    velocityTracker = null
                }
            }
            return super.onInterceptTouchEvent(ev)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!isVerticalDragging) return super.onTouchEvent(event)
            velocityTracker?.addMovement(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    translationY = dy
                    translationX = dx * 0.35f
                    val progress = (abs(dy) / (height.coerceAtLeast(1) * 0.42f)).coerceIn(0f, 1f)
                    val sc = (1f - progress * 0.24f).coerceIn(0.74f, 1f)
                    scaleX = sc
                    scaleY = sc
                    onDragProgress(progress)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dy = event.y - downY
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vy = abs(velocityTracker?.yVelocity ?: 0f)
                    velocityTracker?.recycle()
                    velocityTracker = null
                    isVerticalDragging = false
                    val threshold = context.dpF(108f)
                    val velocityThreshold = context.dpF(1100f)
                    if (event.actionMasked == MotionEvent.ACTION_UP && (abs(dy) > threshold || vy > velocityThreshold)) {
                        val exitY = if (dy >= 0f) height.toFloat() * 0.45f else -height.toFloat() * 0.45f
                        animate()
                            .translationY(exitY)
                            .alpha(0f)
                            .scaleX(0.76f)
                            .scaleY(0.76f)
                            .setDuration(MiloMotion.QUICK_MS)
                            .setInterpolator(MiloMotion.EASE_OUT)
                            .withEndAction { onDismissTriggered() }
                            .start()
                    } else {
                        animate()
                            .translationX(0f)
                            .translationY(0f)
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(MiloMotion.STANDARD_MS)
                            .setInterpolator(MiloMotion.EASE_OUT)
                            .withEndAction { onDragSettled() }
                            .start()
                    }
                }
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }
    }

    /**
     * Custom TextureView + MediaPlayer video page:
     * - Smoothly participates in horizontal pager swipes and vertical pull-to-dismiss transforms (unlike SurfaceView)
     * - Auto-plays on activation, resumes from paused position without restarting from 00:00
     * - Supports single-tap chrome toggle and double-tap -10s / play-pause / +10s gestures
     */
    private class InlineVideoPageView(
        private val activity: Activity,
        private val onSingleTap: () -> Unit,
        private val onPlaybackStateChanged: () -> Unit,
    ) : FrameLayout(activity) {

        private var boundAttachment: ComposerAttachment? = null
        private var mediaPlayer: MediaPlayer? = null
        private var renderSurface: Surface? = null
        private var isPrepared = false
        private var isCompleted = false
        private var isLoadingVideo = false
        private var wantAutoPlay = false
        private var videoW = 0
        private var videoH = 0
        private var muted = false
        private var speed = 1.0f
        private var activeDownloadCancel: AtomicBoolean? = null
        private var resolvedLocalUri: Uri? = null

        private val posterView = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        private val textureView = TextureView(activity).apply {
            visibility = View.INVISIBLE
        }
        private val centerPlayBadge = FrameLayout(activity).apply {
            visibility = View.GONE
            background = roundedBg(0xAA000000.toInt(), activity.dpF(32f), activity.dp(1f), 0x44FFFFFF)
            contentDescription = L("播放视频", "Play video")
            addView(
                ImageView(activity).apply {
                    layoutParams = FrameLayout.LayoutParams(activity.dp(26f), activity.dp(26f), Gravity.CENTER).apply {
                        marginStart = activity.dp(2f)
                    }
                    setImageDrawable(AppIconDrawable(AppIcon.PLAY, 0xFFFFFFFF.toInt(), activity.dpF(2.1f)))
                },
            )
            setOnClickListener {
                togglePlayPause()
            }
        }
        private val seekFeedbackPill = TextView(activity).apply {
            textSize = 14f
            typeface = fontSemibold
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(activity.dp(16f), activity.dp(8f), activity.dp(16f), activity.dp(8f))
            background = roundedBg(0xCC171717.toInt(), activity.dpF(18f), activity.dp(0.75f).coerceAtLeast(1), 0x44FFFFFF)
            visibility = View.GONE
        }
        private val statusBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(activity.dp(18f), activity.dp(12f), activity.dp(18f), activity.dp(12f))
            background = roundedBg(0xCC171717.toInt(), activity.dpF(16f), activity.dp(0.75f).coerceAtLeast(1), 0x33FFFFFF)
            visibility = View.GONE
        }
        private val statusLabel = TextView(activity).apply {
            text = L("正在缓冲视频…", "Buffering video…")
            textSize = 13f
            typeface = fontMedium
            setTextColor(0xFFECECEC.toInt())
        }
        private val statusProgress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = true
            progressTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
            indeterminateTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
        }
        private val statusCancelBtn = TextView(activity).apply {
            text = L("取消", "Cancel")
            textSize = 12.5f
            typeface = fontMedium
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(activity.dp(14f), activity.dp(6f), activity.dp(14f), activity.dp(6f))
            background = roundedBg(0x33FFFFFF, activity.dpF(12f))
        }

        private val hideFeedbackRunnable = Runnable {
            seekFeedbackPill.animate().alpha(0f).setDuration(MiloMotion.STANDARD_MS).setInterpolator(MiloMotion.EASE_OUT).withEndAction {
                seekFeedbackPill.visibility = View.GONE
                seekFeedbackPill.alpha = 1f
            }.start()
        }

        private val gestureDetector = GestureDetector(
            activity,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    onSingleTap()
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    val w = width.coerceAtLeast(1)
                    when {
                        e.x < w * 0.34f -> {
                            seekRelativeMs(-10_000)
                            showSeekFeedback(L("快退 10 秒", "-10s"))
                        }
                        e.x > w * 0.66f -> {
                            seekRelativeMs(10_000)
                            showSeekFeedback(L("快进 10 秒", "+10s"))
                        }
                        else -> {
                            togglePlayPause()
                        }
                    }
                    return true
                }
            },
        )

        init {
            statusBox.addView(statusLabel)
            statusBox.addView(statusProgress, LinearLayout.LayoutParams(activity.dp(180f), activity.dp(5f)).apply { topMargin = activity.dp(8f) })
            statusBox.addView(statusCancelBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = activity.dp(10f) })

            addView(posterView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(textureView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
            addView(centerPlayBadge, LayoutParams(activity.dp(64f), activity.dp(64f), Gravity.CENTER))
            addView(statusBox, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            addView(seekFeedbackPill, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

            textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                    renderSurface?.release()
                    renderSurface = Surface(st)
                    runCatching { mediaPlayer?.setSurface(renderSurface) }
                    updateVideoAspectLayout()
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                    updateVideoAspectLayout()
                }

                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    runCatching { mediaPlayer?.setSurface(null) }
                    renderSurface?.release()
                    renderSurface = null
                    return true
                }

                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            updateVideoAspectLayout()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            gestureDetector.onTouchEvent(event)
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        private fun showSeekFeedback(text: String) {
            mainHandler.removeCallbacks(hideFeedbackRunnable)
            seekFeedbackPill.animate().cancel()
            seekFeedbackPill.alpha = 1f
            seekFeedbackPill.text = text
            seekFeedbackPill.visibility = View.VISIBLE
            mainHandler.postDelayed(hideFeedbackRunnable, 650L)
        }

        private fun updateVideoAspectLayout() {
            if (videoW <= 0 || videoH <= 0 || width <= 0 || height <= 0) return
            val ratio = min(width.toFloat() / videoW.toFloat(), height.toFloat() / videoH.toFloat())
            val fitW = (videoW * ratio).roundToInt().coerceAtLeast(1)
            val fitH = (videoH * ratio).roundToInt().coerceAtLeast(1)
            val cur = textureView.layoutParams as? LayoutParams
            if (cur == null || cur.width != fitW || cur.height != fitH) {
                textureView.layoutParams = LayoutParams(fitW, fitH, Gravity.CENTER)
            }
        }

        fun bind(att: ComposerAttachment, reqW: Int, reqH: Int) {
            if (boundAttachment?.id == att.id && (mediaPlayer != null || isLoadingVideo)) {
                return
            }
            releasePlayer()
            boundAttachment = att
            resolvedLocalUri = null
            posterView.visibility = View.VISIBLE
            posterView.setImageDrawable(null)
            textureView.visibility = View.INVISIBLE
            centerPlayBadge.visibility = View.VISIBLE
            statusBox.visibility = View.GONE
            findAnyCachedBitmapFor(att)?.let { posterView.setImageBitmap(it) }
            bindThumbnail(
                imageView = posterView,
                attachment = att,
                reqWidthPx = reqW,
                reqHeightPx = reqH,
                fullResolution = false,
            )
        }

        fun ensureLoadedAndPlay() {
            val att = boundAttachment ?: return
            if (isPrepared && mediaPlayer != null) {
                startPreparedPlayback()
                return
            }
            wantAutoPlay = true
            if (isLoadingVideo) return

            val cachedOrContent = resolvedLocalUri
                ?: att.uriString?.takeIf { it.startsWith("content://") }?.let { Uri.parse(it) }
            if (cachedOrContent != null) {
                resolvedLocalUri = cachedOrContent
                prepareMediaPlayer(cachedOrContent)
                return
            }

            isLoadingVideo = true
            centerPlayBadge.visibility = View.GONE
            val dlCancel = AtomicBoolean(false)
            activeDownloadCancel?.set(true)
            activeDownloadCancel = dlCancel
            statusLabel.text = L("正在缓冲视频…", "Buffering video…")
            statusProgress.isIndeterminate = true
            statusProgress.visibility = View.VISIBLE
            statusCancelBtn.text = L("取消", "Cancel")
            statusCancelBtn.visibility = View.VISIBLE
            statusCancelBtn.setOnClickListener {
                dlCancel.set(true)
                wantAutoPlay = false
                isLoadingVideo = false
                statusBox.visibility = View.GONE
                centerPlayBadge.visibility = View.VISIBLE
            }
            val appCtx = activity.applicationContext
            networkDownloadExecutor.execute {
                val existingLocal = resolveLocalFile(appCtx, att)
                if (existingLocal != null) {
                    val localUri = Uri.fromFile(existingLocal)
                    mainHandler.post {
                        if (activity.isDestroyed || boundAttachment?.id != att.id) return@post
                        isLoadingVideo = false
                        statusBox.visibility = View.GONE
                        if (dlCancel.get()) {
                            centerPlayBadge.visibility = View.VISIBLE
                            return@post
                        }
                        resolvedLocalUri = localUri
                        prepareMediaPlayer(localUri)
                    }
                    return@execute
                }
                mainHandler.post {
                    if (!dlCancel.get() && !activity.isDestroyed && boundAttachment?.id == att.id && isLoadingVideo) {
                        statusBox.visibility = View.VISIBLE
                    }
                }
                val localFile = resolveOrDownloadFileBlocking(appCtx, att, cancelFlag = dlCancel) { recv, total ->
                    mainHandler.post {
                        if (dlCancel.get() || activity.isDestroyed || boundAttachment?.id != att.id) return@post
                        if (total > 0L) {
                            statusProgress.isIndeterminate = false
                            val pct = ((recv * 100L) / total).toInt().coerceIn(0, 100)
                            statusProgress.progress = pct
                            statusLabel.text = L(
                                "正在缓冲视频 $pct% · ${ComposerAttachment.formatByteCount(recv)}/${ComposerAttachment.formatByteCount(total)}",
                                "Buffering video $pct% · ${ComposerAttachment.formatByteCount(recv)}/${ComposerAttachment.formatByteCount(total)}",
                            )
                        } else {
                            statusLabel.text = L(
                                "正在缓冲视频 ${ComposerAttachment.formatByteCount(recv)}",
                                "Buffering video ${ComposerAttachment.formatByteCount(recv)}",
                            )
                        }
                    }
                }
                mainHandler.post {
                    if (activity.isDestroyed || boundAttachment?.id != att.id) return@post
                    isLoadingVideo = false
                    statusBox.visibility = View.GONE
                    if (dlCancel.get()) {
                        centerPlayBadge.visibility = View.VISIBLE
                        return@post
                    }
                    if (localFile == null) {
                        centerPlayBadge.visibility = View.VISIBLE
                        MiloToast.show(activity, L("无法获取视频文件，请检查网络连接", "Unable to load video file"))
                        return@post
                    }
                    val uri = Uri.fromFile(localFile)
                    resolvedLocalUri = uri
                    prepareMediaPlayer(uri)
                }
            }
        }

        private fun prepareMediaPlayer(uri: Uri) {
            releaseOnlyMediaPlayer()
            isPrepared = false
            isCompleted = false
            centerPlayBadge.visibility = View.GONE
            textureView.visibility = View.VISIBLE
            runCatching {
                val mp = MediaPlayer().apply {
                    if (uri.scheme == "file" && uri.path != null) {
                        setDataSource(uri.path)
                    } else {
                        setDataSource(activity, uri)
                    }
                    if (textureView.isAvailable && textureView.surfaceTexture != null) {
                        renderSurface?.release()
                        renderSurface = Surface(textureView.surfaceTexture)
                        setSurface(renderSurface)
                    }
                    setOnVideoSizeChangedListener { _, w, h ->
                        if (w > 0 && h > 0) {
                            videoW = w
                            videoH = h
                            updateVideoAspectLayout()
                        }
                    }
                    setOnInfoListener { _, what, _ ->
                        if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                            posterView.visibility = View.GONE
                        }
                        false
                    }
                    setOnPreparedListener { ready ->
                        isPrepared = true
                        videoW = ready.videoWidth
                        videoH = ready.videoHeight
                        updateVideoAspectLayout()
                        applyAudioAndSpeed(ready)
                        if (wantAutoPlay) {
                            startPreparedPlayback()
                        } else {
                            centerPlayBadge.visibility = View.VISIBLE
                        }
                        onPlaybackStateChanged()
                    }
                    setOnCompletionListener {
                        isCompleted = true
                        centerPlayBadge.visibility = View.VISIBLE
                        onPlaybackStateChanged()
                    }
                    setOnErrorListener { _, _, _ ->
                        isPrepared = false
                        posterView.visibility = View.VISIBLE
                        textureView.visibility = View.INVISIBLE
                        centerPlayBadge.visibility = View.VISIBLE
                        MiloToast.show(activity, L("内置播放器无法解码此视频，可点右下角「打开」使用系统播放器", "Cannot decode video inline; tap Open to use an external player"))
                        onPlaybackStateChanged()
                        true
                    }
                    prepareAsync()
                }
                mediaPlayer = mp
            }.onFailure {
                posterView.visibility = View.VISIBLE
                textureView.visibility = View.INVISIBLE
                centerPlayBadge.visibility = View.VISIBLE
                MiloToast.show(activity, L("视频无法播放", "Cannot play video"))
            }
        }

        private fun applyAudioAndSpeed(mp: MediaPlayer) {
            val vol = if (muted) 0f else 1f
            runCatching { mp.setVolume(vol, vol) }
            if (speed != 1.0f) {
                runCatching {
                    val wasPlaying = mp.isPlaying
                    mp.playbackParams = PlaybackParams().setSpeed(speed)
                    if (!wasPlaying) mp.pause()
                }
            }
        }

        private fun startPreparedPlayback() {
            val mp = mediaPlayer ?: return
            if (!isPrepared) return
            if (isCompleted) {
                runCatching { mp.seekTo(0) }
                isCompleted = false
            }
            textureView.visibility = View.VISIBLE
            runCatching {
                mp.start()
                if (speed != 1.0f) {
                    mp.playbackParams = PlaybackParams().setSpeed(speed)
                }
            }
            centerPlayBadge.visibility = View.GONE
            onPlaybackStateChanged()
        }

        fun togglePlayPause() {
            val mp = mediaPlayer
            if (mp == null || !isPrepared) {
                ensureLoadedAndPlay()
                return
            }
            if (mp.isPlaying) {
                pausePlayback()
            } else {
                startPreparedPlayback()
            }
        }

        fun pausePlayback() {
            wantAutoPlay = false
            val mp = mediaPlayer
            if (mp != null && isPrepared && runCatching { mp.isPlaying }.getOrDefault(false)) {
                runCatching { mp.pause() }
                centerPlayBadge.visibility = View.VISIBLE
                onPlaybackStateChanged()
            }
        }

        fun seekToMs(ms: Int) {
            val mp = mediaPlayer ?: return
            if (!isPrepared) return
            val dur = durationMs().coerceAtLeast(1)
            val clamped = ms.coerceIn(0, dur)
            isCompleted = false
            runCatching { mp.seekTo(clamped.toLong(), MediaPlayer.SEEK_CLOSEST) }
        }

        fun seekRelativeMs(deltaMs: Int) {
            if (!isPrepared) return
            seekToMs(currentPositionMs() + deltaMs)
        }

        fun setMuted(mute: Boolean) {
            muted = mute
            val mp = mediaPlayer ?: return
            val vol = if (mute) 0f else 1f
            runCatching { mp.setVolume(vol, vol) }
        }

        fun setSpeed(newSpeed: Float) {
            speed = newSpeed
            val mp = mediaPlayer ?: return
            if (!isPrepared) return
            runCatching {
                val wasPlaying = mp.isPlaying
                mp.playbackParams = PlaybackParams().setSpeed(newSpeed)
                if (!wasPlaying) mp.pause()
            }
        }

        fun isPlayingNow(): Boolean = isPrepared && runCatching { mediaPlayer?.isPlaying == true }.getOrDefault(false)

        fun currentPositionMs(): Int = if (isPrepared) runCatching { mediaPlayer?.currentPosition ?: 0 }.getOrDefault(0) else 0

        fun durationMs(): Int = if (isPrepared) runCatching { mediaPlayer?.duration ?: 0 }.getOrDefault(0) else 0

        private fun releaseOnlyMediaPlayer() {
            val mp = mediaPlayer
            mediaPlayer = null
            isPrepared = false
            isCompleted = false
            if (mp != null) {
                runCatching { mp.setSurface(null) }
                runCatching { mp.stop() }
                runCatching { mp.release() }
            }
        }

        fun releasePlayer() {
            mainHandler.removeCallbacks(hideFeedbackRunnable)
            activeDownloadCancel?.set(true)
            activeDownloadCancel = null
            isLoadingVideo = false
            wantAutoPlay = false
            releaseOnlyMediaPlayer()
            renderSurface?.release()
            renderSurface = null
        }

        override fun onDetachedFromWindow() {
            releasePlayer()
            super.onDetachedFromWindow()
        }
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

    /**
     * Hardware-filtered, 120Hz pinch-to-zoom & inertial-pan ImageView with:
     * - Smooth animated double-tap zoom (1x <-> 2.5x)
     * - Rubber-band pinch limits (0.82x..6.6x -> springs cleanly to 1x..6x)
     * - OverScroller pan fling inertia
     * - Smart edge handoff to parent horizontal RecyclerView gallery pager
     */
    private class ZoomableImageView(context: Context) : AppCompatImageView(context) {
        var onSingleTap: (() -> Unit)? = null

        private val drawMatrix = Matrix()
        private val drawPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private val scroller = OverScroller(context)
        private var zoomAnimator: ValueAnimator? = null
        private var currentBitmap: Bitmap? = null
        private var currentScale = 1f
        private var transX = 0f
        private var transY = 0f
        private var lastTouchX = 0f
        private var lastTouchY = 0f
        private var activePointerId = MotionEvent.INVALID_POINTER_ID
        private var isDragging = false

        private val flingRunnable = object : Runnable {
            override fun run() {
                if (scroller.computeScrollOffset()) {
                    transX = scroller.currX.toFloat()
                    transY = scroller.currY.toFloat()
                    clampTranslation()
                    invalidate()
                    postOnAnimation(this)
                }
            }
        }

        private val scaleDetector = ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    stopAnimations()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val prev = currentScale
                    val next = (prev * detector.scaleFactor).coerceIn(0.82f, 6.6f)
                    if (next != prev) {
                        val factor = next / prev
                        transX = detector.focusX - (detector.focusX - transX) * factor
                        transY = detector.focusY - (detector.focusY - transY) * factor
                        currentScale = next
                        clampTranslation(allowUnderscaleCenter = true)
                        invalidate()
                    }
                    return true
                }

                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    val target = currentScale.coerceIn(1f, 6f)
                    if (abs(target - currentScale) > 0.01f) {
                        animateZoomTo(target, detector.focusX, detector.focusY, 180L)
                    }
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
                    stopAnimations()
                    val target = if (currentScale > 1.18f) 1f else 2.5f
                    animateZoomTo(target, e.x, e.y, 220L)
                    return true
                }

                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float,
                ): Boolean {
                    if (currentScale <= 1.03f) return false
                    val metrics = baseMetrics() ?: return false
                    val (_, baseW, baseH) = metrics
                    val scaledW = baseW * currentScale
                    val scaledH = baseH * currentScale
                    val minX = if (scaledW <= width) ((width - scaledW) * 0.5f).roundToInt() else (width - scaledW).roundToInt()
                    val maxX = if (scaledW <= width) minX else 0
                    val minY = if (scaledH <= height) ((height - scaledH) * 0.5f).roundToInt() else (height - scaledH).roundToInt()
                    val maxY = if (scaledH <= height) minY else 0
                    scroller.forceFinished(true)
                    scroller.fling(
                        transX.roundToInt(),
                        transY.roundToInt(),
                        velocityX.roundToInt(),
                        velocityY.roundToInt(),
                        minX,
                        maxX,
                        minY,
                        maxY,
                    )
                    postOnAnimation(flingRunnable)
                    return true
                }
            },
        )

        fun isZoomedIn(): Boolean = currentScale > 1.03f

        private fun stopAnimations() {
            zoomAnimator?.cancel()
            zoomAnimator = null
            scroller.forceFinished(true)
            removeCallbacks(flingRunnable)
        }

        private fun animateZoomTo(targetScale: Float, focusX: Float, focusY: Float, durationMs: Long) {
            stopAnimations()
            val metrics = baseMetrics() ?: run {
                currentScale = targetScale.coerceIn(1f, 6f)
                fitCenterInBounds()
                invalidate()
                return
            }
            val (_, baseW, baseH) = metrics
            val startScale = currentScale
            val startX = transX
            val startY = transY
            val endScale = targetScale.coerceIn(1f, 6f)
            val endX: Float
            val endY: Float
            if (endScale <= 1.01f) {
                endX = (width - baseW) * 0.5f
                endY = (height - baseH) * 0.5f
            } else {
                val factor = endScale / max(0.01f, startScale)
                val rawX = focusX - (focusX - startX) * factor
                val rawY = focusY - (focusY - startY) * factor
                val scaledW = baseW * endScale
                val scaledH = baseH * endScale
                endX = if (scaledW <= width) (width - scaledW) * 0.5f else rawX.coerceIn(width - scaledW, 0f)
                endY = if (scaledH <= height) (height - scaledH) * 0.5f else rawY.coerceIn(height - scaledH, 0f)
            }
            zoomAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs
                interpolator = MiloMotion.EASE_OUT
                addUpdateListener { anim ->
                    val t = anim.animatedValue as Float
                    currentScale = startScale + (endScale - startScale) * t
                    transX = startX + (endX - startX) * t
                    transY = startY + (endY - startY) * t
                    invalidate()
                }
                start()
            }
        }

        override fun setImageBitmap(bm: Bitmap?) {
            val preserveZoom = currentBitmap != null && bm != null && currentScale > 1.03f
            currentBitmap = bm
            if (preserveZoom) {
                clampTranslation()
                invalidate()
            } else {
                resetZoom()
            }
        }

        fun resetZoom() {
            stopAnimations()
            currentScale = 1f
            transX = 0f
            transY = 0f
            fitCenterInBounds()
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (currentScale <= 1.02f) {
                fitCenterInBounds()
            } else {
                clampTranslation()
            }
        }

        override fun onDetachedFromWindow() {
            stopAnimations()
            super.onDetachedFromWindow()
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

        private fun clampTranslation(allowUnderscaleCenter: Boolean = false) {
            val metrics = baseMetrics() ?: return
            val (_, baseW, baseH) = metrics
            val scaledW = baseW * currentScale
            val scaledH = baseH * currentScale
            transX = if (scaledW <= width || (allowUnderscaleCenter && currentScale < 1f)) {
                (width - scaledW) * 0.5f
            } else {
                transX.coerceIn(width - scaledW, 0f)
            }
            transY = if (scaledH <= height || (allowUnderscaleCenter && currentScale < 1f)) {
                (height - scaledH) * 0.5f
            } else {
                transY.coerceIn(height - scaledH, 0f)
            }
        }

        private fun canPanHorizontally(dx: Float): Boolean {
            if (currentScale <= 1.03f) return false
            val metrics = baseMetrics() ?: return false
            val scaledW = metrics.second * currentScale
            if (scaledW <= width + 1f) return false
            val minX = width - scaledW
            return if (dx > 0f) transX < -1.5f else transX > minX + 1.5f
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            scaleDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    stopAnimations()
                    activePointerId = event.getPointerId(0)
                    lastTouchX = event.x
                    lastTouchY = event.y
                    isDragging = true
                    parent?.requestDisallowInterceptTouchEvent(currentScale > 1.03f)
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    isDragging = false
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    val idx = if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                        event.findPointerIndex(activePointerId)
                    } else {
                        -1
                    }
                    if (scaleDetector.isInProgress || event.pointerCount > 1) {
                        parent?.requestDisallowInterceptTouchEvent(true)
                        if (idx >= 0) {
                            lastTouchX = event.getX(idx)
                            lastTouchY = event.getY(idx)
                        }
                    } else if (isDragging && idx >= 0 && currentScale > 1.03f) {
                        val curX = event.getX(idx)
                        val curY = event.getY(idx)
                        val dx = curX - lastTouchX
                        val dy = curY - lastTouchY
                        if (abs(dx) > abs(dy) * 1.4f && !canPanHorizontally(dx)) {
                            // At horizontal edge of zoomed photo: hand off cleanly to horizontal pager
                            parent?.requestDisallowInterceptTouchEvent(false)
                        } else {
                            parent?.requestDisallowInterceptTouchEvent(true)
                            transX += dx
                            transY += dy
                            clampTranslation()
                            invalidate()
                        }
                        lastTouchX = curX
                        lastTouchY = curY
                    } else if (idx >= 0) {
                        parent?.requestDisallowInterceptTouchEvent(false)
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
                    parent?.requestDisallowInterceptTouchEvent(false)
                    performClick()
                }
                MotionEvent.ACTION_CANCEL -> {
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    isDragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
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
            if (bm.isRecycled) return
            val metrics = baseMetrics() ?: return
            val (baseScale, _, _) = metrics
            val totalScale = baseScale * currentScale
            drawMatrix.reset()
            drawMatrix.setScale(totalScale, totalScale)
            drawMatrix.postTranslate(transX, transY)
            canvas.drawBitmap(bm, drawMatrix, drawPaint)
        }
    }
}
