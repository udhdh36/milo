package com.nexusai.app

import android.Manifest
import android.animation.ValueAnimator
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat
import com.nexusai.app.core.AttachmentMediaPreview
import com.nexusai.app.core.ChoreographerSpringAnimator
import com.nexusai.app.core.DisplayRefreshRateHelper
import com.nexusai.app.core.L
import com.nexusai.app.core.ManagedDialogRegistry
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.core.ResolvedLanguage
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.BotOverlayForm
import com.nexusai.app.model.BotSubTab
import com.nexusai.app.model.ChatSubPage
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.model.ComposerMediaAction
import com.nexusai.app.model.DockItemKind
import com.nexusai.app.model.PinnableKind
import com.nexusai.app.runtime.MiloOfferCodec
import com.nexusai.app.runtime.MiloStreamService
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.bot.BotChatDetailView
import com.nexusai.app.ui.bot.BotProfileView
import com.nexusai.app.ui.bot.BotTabView
import com.nexusai.app.ui.chat.BottomFadeScrimView
import com.nexusai.app.ui.chat.LeftEdgeShadowView
import com.nexusai.app.ui.chat.SessionDrawerView
import com.nexusai.app.ui.chat.SessionTabView
import com.nexusai.app.ui.components.AnchoredPopover
import com.nexusai.app.ui.components.BorderlessDockMath
import com.nexusai.app.ui.components.FullScreenPushDrawerLayout
import com.nexusai.app.ui.components.GlobalSearchOverlayView
import com.nexusai.app.ui.components.HostSwitchProgressOverlay
import com.nexusai.app.ui.components.MiloToast
import com.nexusai.app.ui.components.MonochromeDialog
import com.nexusai.app.ui.components.PrimaryBottomDockView
import com.nexusai.app.ui.components.TiboDragController
import com.nexusai.app.ui.miniprogram.MiniProgramModalSheet
import com.nexusai.app.ui.panel.PanelTabView
import com.nexusai.app.ui.panel.PinnedFeatureWorkspaceView
import java.io.File
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

internal data class SettledImeState(
    val imeBottomPx: Int,
    val imeOpen: Boolean,
    val upperImeBottomPx: Int,
    val fraction: Float,
)

internal object ImeInsetResolver {
    /**
     * Resolves authoritative settled IME metrics from system insets.
     * Never inverts ground-truth system insets back to stale animation-progress values,
     * preventing both "composer stuck behind open IME" and "composer stuck floating after IME hide".
     */
    fun resolveSettledIme(
        rootImeVisible: Boolean?,
        rootImeBottomPx: Int?,
        latestAppliedImeVisible: Boolean?,
        latestAppliedImeBottomPx: Int?,
        navBottomPx: Int,
        minOpenThresholdPx: Int,
        prevUpperImeBottomPx: Int,
    ): SettledImeState {
        val resolvedIme = when {
            rootImeVisible != null && rootImeBottomPx != null ->
                if (rootImeVisible) rootImeBottomPx.coerceAtLeast(0) else 0
            latestAppliedImeVisible != null && latestAppliedImeBottomPx != null ->
                if (latestAppliedImeVisible) latestAppliedImeBottomPx.coerceAtLeast(0) else 0
            rootImeBottomPx != null -> rootImeBottomPx.coerceAtLeast(0)
            latestAppliedImeBottomPx != null -> latestAppliedImeBottomPx.coerceAtLeast(0)
            else -> 0
        }
        val safeNav = navBottomPx.coerceAtLeast(0)
        val imeOpen = resolvedIme > safeNav + minOpenThresholdPx
        val effectiveIme = if (imeOpen) resolvedIme else 0
        val upper = if (imeOpen) effectiveIme else prevUpperImeBottomPx
        return SettledImeState(
            imeBottomPx = effectiveIme,
            imeOpen = imeOpen,
            upperImeBottomPx = upper,
            fraction = if (imeOpen) 1f else 0f,
        )
    }
}

internal object PanelNavigationTransitionMath {
    const val DOCK_TAB_SHIFT_DP = 0f

    /**
     * Primary bottom-dock tab switches are instant and direct ("tap where you want, land there"):
     * zero horizontal micro-glide and zero alpha fade ghosting.
     */
    fun computeDockTabEntryShiftPx(
        fromIndex: Int,
        toIndex: Int,
        density: Float,
    ): Float = 0f

    fun shouldAnimatePanelPreviewExit(
        hasRenderedMainOnce: Boolean,
        viewportWidthPx: Int,
        exitWasBack: Boolean,
    ): Boolean = hasRenderedMainOnce && viewportWidthPx > 0 && exitWasBack

    fun shouldAnimateDockTabSwitch(
        hasRenderedMainOnce: Boolean,
        dockChanged: Boolean,
        anyPushedOverlayActive: Boolean,
        anyOverlayJustExited: Boolean,
        isStreamingTick: Boolean,
    ): Boolean = false
}

internal object BottomDockDrawerPolicy {
    /**
     * Unified ChatGPT-style drawer swipe contract:
     * Every bottom-dock root screen (Chat, Bot, Panel, docked Chief of Staff, and any pinned
     * Panel feature or project tab) allows swiping right from the left to open the Session Drawer,
     * while pushed sub-pages, unpinned Panel previews, modal overlays, pull-down shelves, inline
     * search, and multi-select mode block drawer swipe so back/gesture navigation stays unambiguous.
     */
    fun canSwipeOpenDrawer(
        activeDockId: String,
        isPushedWorkspaceActive: Boolean,
        isBotPushedActive: Boolean,
        isPanelPreviewActive: Boolean,
        hasActiveMiniProgram: Boolean,
        isBotDarkShelfOpen: Boolean = false,
        isBotSearchExpanded: Boolean = false,
        isPanelDarkShelfOpen: Boolean = false,
        isDockedChiefMultiSelectActive: Boolean = false,
    ): Boolean {
        if (isPushedWorkspaceActive || isBotPushedActive || isPanelPreviewActive || hasActiveMiniProgram) {
            return false
        }
        return when (activeDockId) {
            AppStore.CORE_BOT_ID -> !isBotDarkShelfOpen && !isBotSearchExpanded
            AppStore.CORE_PANEL_ID -> !isPanelDarkShelfOpen
            AppStore.DOCK_CHIEF_ID -> !isDockedChiefMultiSelectActive
            else -> true
        }
    }
}

class MainActivity : AppCompatActivity() {

    private enum class PredictiveMode { NONE, INNER_WORKSPACE, OUTER_EXIT, PANEL_PREVIEW_EXIT, BOT_INNER_POP, BOT_OUTER_EXIT, BOT_PROFILE_SECTION_POP, DRAWER_CLOSE }

    private lateinit var overlayRoot: FrameLayout
    private lateinit var pushDrawerLayout: FullScreenPushDrawerLayout
    private lateinit var sessionDrawerView: SessionDrawerView
    private lateinit var mainScaffold: FrameLayout
    private lateinit var screenHost: FrameLayout

    private lateinit var rootChatTabView: SessionTabView
    private lateinit var outerStackDimScrim: View
    private lateinit var outerStackEdgeShadow: LeftEdgeShadowView
    private lateinit var pushedWorkspaceView: SessionTabView

    private lateinit var botTabView: BotTabView
    private lateinit var panelTabView: PanelTabView
    private lateinit var dockedChiefChatView: BotChatDetailView
    private lateinit var pinnedWorkspaceView: PinnedFeatureWorkspaceView
    private lateinit var panelPreviewDimScrim: View
    private lateinit var panelPreviewEdgeShadow: LeftEdgeShadowView
    private lateinit var panelPreviewWorkspaceView: PinnedFeatureWorkspaceView
    private lateinit var dockBottomScrimView: BottomFadeScrimView
    private lateinit var primaryDockView: PrimaryBottomDockView

    private lateinit var botPushedStage: FrameLayout
    private lateinit var botProfileView: BotProfileView
    private lateinit var botGroupProfileView: BotProfileView
    private lateinit var botInnerDimScrim: View
    private lateinit var botInnerEdgeShadow: LeftEdgeShadowView
    private lateinit var botChatDetailView: BotChatDetailView
    private lateinit var globalSearchOverlayView: GlobalSearchOverlayView
    private lateinit var miniProgramModal: MiniProgramModalSheet
    private lateinit var dragController: TiboDragController

    private var pendingMediaCallback: ((List<ComposerAttachment>) -> Unit)? = null

    private val mediaCopyExecutor = Executors.newFixedThreadPool(2)

    private val pickImagesLauncher: ActivityResultLauncher<String> =
        registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
            val cb = pendingMediaCallback
            pendingMediaCallback = null
            if (cb == null) return@registerForActivityResult
            if (uris.isEmpty()) {
                cb(emptyList())
                return@registerForActivityResult
            }
            val fallbackNames = uris.mapIndexed { idx, uri -> queryDisplayName(uri, "图片_${idx + 1}.jpg") }
            val appCtx = applicationContext
            mediaCopyExecutor.execute {
                val list = uris.mapIndexed { idx, uri ->
                    AttachmentMediaPreview.copyPickedUriToPersistentStorage(
                        context = appCtx,
                        uri = uri,
                        fallbackDisplayName = fallbackNames[idx],
                        fallbackKind = AttachmentKind.IMAGE,
                        idPrefix = "img",
                        index = idx,
                    )
                }
                runOnUiThread {
                    if (!isDestroyed) cb(list)
                }
            }
        }

    private val pickFilesLauncher: ActivityResultLauncher<Array<String>> =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            val cb = pendingMediaCallback
            pendingMediaCallback = null
            if (cb == null) return@registerForActivityResult
            if (uris.isEmpty()) {
                cb(emptyList())
                return@registerForActivityResult
            }
            val fallbackNames = uris.mapIndexed { idx, uri ->
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
                queryDisplayName(uri, "文件_${idx + 1}")
            }
            val appCtx = applicationContext
            mediaCopyExecutor.execute {
                val list = uris.mapIndexed { idx, uri ->
                    AttachmentMediaPreview.copyPickedUriToPersistentStorage(
                        context = appCtx,
                        uri = uri,
                        fallbackDisplayName = fallbackNames[idx],
                        fallbackKind = AttachmentKind.FILE,
                        idPrefix = "file",
                        index = idx,
                    )
                }
                runOnUiThread {
                    if (!isDestroyed) cb(list)
                }
            }
        }

    private val pickVideosLauncher: ActivityResultLauncher<String> =
        registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
            val cb = pendingMediaCallback
            pendingMediaCallback = null
            if (cb == null) return@registerForActivityResult
            if (uris.isEmpty()) {
                cb(emptyList())
                return@registerForActivityResult
            }
            val fallbackNames = uris.mapIndexed { idx, uri -> queryDisplayName(uri, "视频_${idx + 1}.mp4") }
            val appCtx = applicationContext
            mediaCopyExecutor.execute {
                val list = uris.mapIndexed { idx, uri ->
                    AttachmentMediaPreview.copyPickedUriToPersistentStorage(
                        context = appCtx,
                        uri = uri,
                        fallbackDisplayName = fallbackNames[idx],
                        fallbackKind = AttachmentKind.VIDEO,
                        idPrefix = "vid",
                        index = idx,
                    )
                }
                runOnUiThread {
                    if (!isDestroyed) cb(list)
                }
            }
        }

    private var pendingCameraPhotoFile: File? = null
    private var pendingPermissionCallback: ((Boolean) -> Unit)? = null
    private var pendingQrScanCallback: ((String) -> Unit)? = null

    private val requestPermissionLauncher: ActivityResultLauncher<String> =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val cb = pendingPermissionCallback
            pendingPermissionCallback = null
            cb?.invoke(granted)
        }

    private val qrScannerLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val cb = pendingQrScanCallback
            pendingQrScanCallback = null
            if (result.resultCode == RESULT_OK) {
                val scanned = result.data?.getStringExtra(com.nexusai.app.ui.components.QrScannerActivity.EXTRA_QR_RESULT)
                    ?.trim()
                    .orEmpty()
                if (scanned.isNotEmpty()) {
                    cb?.invoke(scanned)
                }
            }
        }

    private val takePhotoLauncher: ActivityResultLauncher<Uri> =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
            val cb = pendingMediaCallback
            val file = pendingCameraPhotoFile
            pendingMediaCallback = null
            pendingCameraPhotoFile = null
            if (cb == null) return@registerForActivityResult
            if (!success || file == null || !file.exists() || file.length() <= 0L) {
                file?.delete()
                cb(emptyList())
                return@registerForActivityResult
            }
            val stamp = SimpleDateFormat("HHmmss", Locale.US).format(Date())
            val sizeBytes = file.length()
            cb(
                listOf(
                    ComposerAttachment(
                        id = "cam_${System.currentTimeMillis()}",
                        kind = AttachmentKind.CAMERA_PHOTO,
                        name = "拍照_${stamp}.jpg",
                        uriString = Uri.fromFile(file).toString(),
                        mimeType = "image/jpeg",
                        sizeBytes = sizeBytes,
                    ),
                ),
            )
        }

    companion object {
        private var currentActivityRef: WeakReference<MainActivity>? = null

        fun ensurePermission(context: Context, permission: String, onResult: (Boolean) -> Unit) {
            if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) {
                onResult(true)
                return
            }
            val act = currentActivityRef?.get()
            if (act == null || act.isFinishing || act.isDestroyed) {
                onResult(false)
                return
            }
            act.pendingPermissionCallback = onResult
            act.requestPermissionLauncher.launch(permission)
        }

        fun launchQrScanner(onScanned: (String) -> Unit) {
            val act = currentActivityRef?.get()
            if (act == null || act.isFinishing || act.isDestroyed) return
            act.pendingQrScanCallback = onScanned
            act.qrScannerLauncher.launch(com.nexusai.app.ui.components.QrScannerActivity.createIntent(act))
        }
    }

    private var unsubscribeStore: (() -> Unit)? = null
    private var lastTopInset = 0
    private var lastNavBottom = 0
    private var lastImeBottom = 0
    private var lastImeFraction = 0f
    private var isImeAnimating = false
    private var inImePrepare = false
    private val activeImeAnimations = LinkedHashSet<WindowInsetsAnimationCompat>()
    private var latestAppliedImeVisible: Boolean? = null
    private var latestAppliedImeBottom: Int? = null
    private var animUpperImeBottom = 0
    private val imePrepareWatchdog = Runnable {
        if (inImePrepare && activeImeAnimations.isEmpty()) {
            inImePrepare = false
            isImeAnimating = false
            reconcileImeWithRootInsets()
        }
    }
    private val imePostSettleReconcile = Runnable {
        if (!isImeAnimating && !inImePrepare && activeImeAnimations.isEmpty()) {
            reconcileImeWithRootInsets()
        }
    }

    private var hasRenderedMainOnce = false
    private var wasStoppedInBackground = false
    private var lastRenderedIsDark: Boolean? = null
    private var lastRenderedLanguage: ResolvedLanguage? = null
    private var lastWindowBgColor: Int? = null
    private var lastAppliedLightStatusBars: Boolean? = null
    private var lastAppliedLightNavBars: Boolean? = null
    private var drawerDirtyWhileClosed = false
    private var lastDockRenderSig = 0
    private var lastRenderedDockId: String? = null
    private var wasPushedActive = false
    private var outerStackProgress = 0f
    private var outerLayersActive = false
    private var outerUnderLayerView: View? = null
    private var wasPanelPreviewActive = false
    private var panelPreviewProgress = 0f
    private var panelPreviewLayersActive = false
    private var predictiveMode = PredictiveMode.NONE
    private var lastCompletedPredictiveMode = PredictiveMode.NONE

    private val panelPreviewSpring = ChoreographerSpringAnimator(
        stiffness = 460f,
        dampingRatio = 0.98f,
        onUpdate = { pos -> applyPanelPreviewProgress((pos / 1000f).coerceIn(0f, 1f)) },
        onSettle = {
            releasePanelPreviewLayers()
            val liveActive = AppStore.activeDockId == AppStore.CORE_PANEL_ID && AppStore.previewFeatureTile != null
            val snapped = if (liveActive && panelPreviewProgress >= 0.5f) 1f else 0f
            applyPanelPreviewProgress(snapped)
            if (snapped == 0f && ::panelTabView.isInitialized) {
                panelTabView.clearLatchedSelection()
            }
        },
    )

    private val outerStackSpring = ChoreographerSpringAnimator(
        stiffness = 460f,
        dampingRatio = 0.98f,
        onUpdate = { pos -> applyOuterStackProgress((pos / 1000f).coerceIn(0f, 1f)) },
        onSettle = {
            releaseOuterStackLayers()
            val snapped = if (AppStore.isPushedWorkspaceDockActive() && outerStackProgress >= 0.5f) 1f else 0f
            applyOuterStackProgress(snapped)
            if (snapped == 0f) {
                if (::panelTabView.isInitialized) panelTabView.clearLatchedSelection()
                if (::botTabView.isInitialized) botTabView.clearLatchedSelection()
            }
        },
    )

    // Bot 120Hz C++20 multi-level parallax stack state
    private var wasBotPushedActive = false
    private var wasBotChatForeground = false
    private var wasBotProfileForeground = false
    private var wasDockedChiefActive = false
    private var prevBotStackDepth = 0
    private var prevTopBotNavEntry: AppStore.BotNavEntry? = null
    private var predictiveProfileView: BotProfileView? = null
    private var botOuterProgress = 0f
    private var botOuterLayersActive = false
    private var botInnerDepth = 1f
    private var botInnerLayersActive = false
    private var botInnerUnderView: View? = null
    private var botInnerOverView: View? = null

    private val botOuterSpring = ChoreographerSpringAnimator(
        stiffness = 460f,
        dampingRatio = 0.98f,
        onUpdate = { pos -> applyBotOuterProgress((pos / 1000f).coerceIn(0f, 1f)) },
        onSettle = {
            releaseBotOuterLayers()
            val snapped = if (AppStore.isBotPushedActive && botOuterProgress >= 0.5f) 1f else 0f
            applyBotOuterProgress(snapped)
            if (snapped == 0f && ::botTabView.isInitialized) {
                botTabView.clearLatchedSelection()
            }
        },
    )

    private val botInnerSpring = ChoreographerSpringAnimator(
        stiffness = 460f,
        dampingRatio = 0.98f,
        onUpdate = { pos -> applyBotInnerProgress((pos / 1000f).coerceIn(0f, 1f)) },
        onSettle = {
            releaseBotInnerLayers()
            applyBotInnerSettled()
        },
    )

    private fun animateOrSnapSpring(
        spring: ChoreographerSpringAnimator,
        startPos: Float,
        targetPos: Float,
        enableLayers: (() -> Unit)? = null,
    ) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            spring.animateTo(targetPos, targetPos)
        } else {
            enableLayers?.invoke()
            spring.animateTo(startPos, targetPos)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (AppCompatDelegate.getDefaultNightMode() != AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM) {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        }
        super.onCreate(savedInstanceState)
        currentActivityRef = WeakReference(this)
        AppStore.attachAppContext(applicationContext)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && Build.VERSION.SDK_INT < 35) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        syncSystemDarkFromConfiguration(resources.configuration)

        overlayRoot = FrameLayout(this)
        pushDrawerLayout = FullScreenPushDrawerLayout(this)
        mainScaffold = FrameLayout(this)
        screenHost = FrameLayout(this)

        primaryDockView = PrimaryBottomDockView(
            context = this,
            onItemClick = { item ->
                predictiveMode = PredictiveMode.NONE
                predictiveProfileView = null
                AnchoredPopover.dismissAll()
                if (AppStore.activeMiniProgram != null) {
                    AppStore.closeMiniProgram()
                }
                if (pushDrawerLayout.isOpen) {
                    pushDrawerLayout.closeDrawer(animate = true)
                }
                botTabView.closePullShelfIfOpen()
                panelTabView.closePluginPullIfOpen()
                if (AppStore.isDockedChiefTabActive && item.id != AppStore.DOCK_CHIEF_ID) {
                    dockedChiefChatView.collapseIme()
                }
                if (item.id != AppStore.activeDockId) {
                    pinnedWorkspaceView.clearEmbeddedFocusAndHideIme()
                }
                AppStore.selectDockItem(item.id)
            },
            onPinnedItemLongPress = { item ->
                if (AppStore.unpinDockItem(item.id)) {
                    val itemTitle = MiloL10n.localize(item.title)
                    MiloToast.show(this, L("已从底栏移除「$itemTitle」", "Removed \"$itemTitle\" from dock"))
                }
            },
        )

        dragController = TiboDragController(
            overlayRoot = overlayRoot,
            dockView = primaryDockView,
            onPinnedSuccess = { tile, slot ->
                val tileTitle = MiloL10n.localize(tile.title)
                MiloToast.show(this, L("已将「$tileTitle」固定到底栏第 ${slot + 1} 格", "Pinned \"$tileTitle\" to dock slot ${slot + 1}"))
            },
            onDockFull = {
                MiloToast.show(this, L("底栏最多固定 ${AppStore.MAX_DOCK_ITEMS} 项，可长按已固定项移除", "Dock allows up to ${AppStore.MAX_DOCK_ITEMS} items; long-press a pinned item to remove"))
            },
        ).also { controller ->
            controller.onDragStateChanged = { dragging ->
                if (::panelTabView.isInitialized) {
                    panelTabView.setSearchPillHiddenForDrag(dragging)
                }
            }
        }

        sessionDrawerView = SessionDrawerView(
            context = this,
            onSessionPicked = { session ->
                if (session.messages.isEmpty()) {
                    AppStore.bumpEmptyGreetingRefresh()
                }
                AppStore.selectSession(session.id)
            },
            onCloseRequested = {
                pushDrawerLayout.closeDrawer(animate = true)
            },
            onOpenGlobalSearch = {
                openGlobalSearch()
            },
        )

        rootChatTabView = SessionTabView(
            context = this,
            isPushedWorkspace = false,
            onOpenDrawer = {
                pushDrawerLayout.openDrawer(animate = true)
            },
            onRequestComposerMedia = ::launchComposerMedia,
        )
        outerStackDimScrim = View(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            alpha = 0f
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        outerStackEdgeShadow = LeftEdgeShadowView(this).apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        pushedWorkspaceView = SessionTabView(
            context = this,
            isPushedWorkspace = true,
            onNavigateBack = {
                AppStore.navigateBackWithinChatTab()
            },
            onRequestComposerMedia = ::launchComposerMedia,
        ).apply {
            visibility = View.INVISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            translationX = resources.displayMetrics.widthPixels.toFloat()
            isClickable = true
            isFocusable = true
        }

        botTabView = BotTabView(
            context = this,
            onOpenDrawer = {
                pushDrawerLayout.openDrawer(animate = true)
            },
            onOpenBotChat = { botId ->
                AppStore.openBotChat(botId)
            },
            onOpenBotConversation = { convId ->
                AppStore.openBotConversation(convId)
            },
            onOpenBotProfile = { botId ->
                AppStore.openBotProfile(botId)
            },
            onLaunchMiniProgram = { mp ->
                AppStore.openMiniProgram(mp)
            },
        ).also { tabsView ->
            tabsView.onPageBackgroundChanged = { bgColor ->
                if (::dockBottomScrimView.isInitialized && AppStore.activeDockId == AppStore.CORE_BOT_ID) {
                    dockBottomScrimView.baseColor = bgColor
                    primaryDockView.surfaceBackdropColor = bgColor
                }
            }
            tabsView.onDarkShelfVisibilityChanged = {
                syncSystemBarAppearance(force = true)
                syncDrawerSwipeEnabled()
            }
            tabsView.onSearchExpandedChanged = {
                syncDrawerSwipeEnabled()
            }
        }
        panelTabView = PanelTabView(
            context = this,
            onOpenDrawer = {
                pushDrawerLayout.openDrawer(animate = true)
            },
            onStartTileDrag = { tile, view, rawX, rawY ->
                dragController.startDrag(tile, view, rawX, rawY)
            },
            onTileClick = { tile ->
                when {
                    AppStore.isTilePinned(tile) -> {
                        AppStore.selectDockItem("dock_${tile.targetId}")
                    }
                    tile.kind == PinnableKind.PROJECT -> {
                        AppStore.openProjectOverview(tile.targetId, fromProjectsHub = false)
                    }
                    tile.targetId == "feat_chief" -> {
                        if (!AppStore.openChiefConversation(preserveActiveDock = true)) {
                            MiloToast.show(this, L("未找到幕僚长会话，请先在 Bot 页面创建", "Chief of Staff chat not found — create one in Bot first"))
                        }
                    }
                    else -> {
                        AppStore.openPanelFeaturePreview(tile)
                    }
                }
            },
            onOpenGlobalSearch = {
                openGlobalSearch()
            },
        ).also { panel ->
            panel.onDarkShelfVisibilityChanged = {
                syncSystemBarAppearance(force = true)
                syncDrawerSwipeEnabled()
            }
        }

        pinnedWorkspaceView = PinnedFeatureWorkspaceView(
            context = this,
            onSendToChat = { text ->
                val root = AppStore.rootStandaloneSession()
                if (AppStore.activeSessionId != root.id) {
                    AppStore.selectSession(root.id)
                }
                AppStore.sendChatMessage(text)
                AppStore.selectDockItem(AppStore.CORE_CHAT_ID)
            },
            onUnpinSelf = { dockId ->
                AppStore.unpinDockItem(dockId)
            },
            onOpenDrawer = {
                pushDrawerLayout.openDrawer(animate = true)
            },
        )

        panelPreviewDimScrim = View(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            alpha = 0f
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        panelPreviewEdgeShadow = LeftEdgeShadowView(this).apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        panelPreviewWorkspaceView = PinnedFeatureWorkspaceView(
            context = this,
            onSendToChat = { text ->
                val root = AppStore.rootStandaloneSession()
                if (AppStore.activeSessionId != root.id) {
                    AppStore.selectSession(root.id)
                }
                AppStore.sendChatMessage(text)
                AppStore.selectDockItem(AppStore.CORE_CHAT_ID)
            },
            onUnpinSelf = { dockId ->
                AppStore.unpinDockItem(dockId)
            },
            onBackFromPreview = {
                AppStore.closePanelFeaturePreview()
            },
            onPinFromPreview = { tile ->
                val tileTitle = MiloL10n.localize(tile.title)
                val pinned = AppStore.pinTileToDock(tile, AppStore.dockItems.size)
                if (pinned) {
                    MiloToast.show(this, L("已固定「$tileTitle」到底栏", "Pinned \"$tileTitle\" to dock"))
                    AppStore.selectDockItem("dock_${tile.targetId}")
                } else {
                    MiloToast.show(this, L("底栏已满（最多 ${AppStore.MAX_DOCK_ITEMS} 项），可长按已固定项移除", "Dock is full (max ${AppStore.MAX_DOCK_ITEMS} items). Long-press a pinned item to remove"))
                }
            },
        ).apply {
            visibility = View.INVISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            translationX = resources.displayMetrics.widthPixels.toFloat()
            isClickable = true
            isFocusable = true
        }

        dockedChiefChatView = BotChatDetailView(
            context = this,
            onBack = { AppStore.selectDockItem(AppStore.CORE_CHAT_ID) },
            onOpenDrawer = {
                pushDrawerLayout.openDrawer(animate = true)
            },
            onOpenProfile = { botId -> AppStore.openBotProfile(botId, fromChat = true) },
            onLaunchMiniProgram = { mp -> AppStore.openMiniProgram(mp) },
            onRequestComposerMedia = ::launchComposerMedia,
            isDockedTab = true,
        ).apply {
            visibility = View.GONE
            onMultiSelectChanged = { syncDrawerSwipeEnabled() }
        }

        screenHost.addView(rootChatTabView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        screenHost.addView(botTabView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        screenHost.addView(panelTabView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        screenHost.addView(dockedChiefChatView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        screenHost.addView(pinnedWorkspaceView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        dockBottomScrimView = BottomFadeScrimView(this).apply {
            isClickable = false
            isFocusable = false
            featherHeightDp = 36f
            maxAlpha = 1f
        }
        mainScaffold.addView(screenHost, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        mainScaffold.addView(dockBottomScrimView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        mainScaffold.addView(
            primaryDockView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM),
        )
        mainScaffold.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncPrimaryDockFrame()
        }

        pushDrawerLayout.onBeginOpenDrag = {
            AnchoredPopover.dismissAll()
            rootChatTabView.collapseComposerIfExpanded()
            dockedChiefChatView.collapseIme()
            pinnedWorkspaceView.clearEmbeddedFocusAndHideIme()
            drawerDirtyWhileClosed = false
            sessionDrawerView.refresh()
        }
        pushDrawerLayout.onOpenStateChanged = { opened ->
            if (opened && drawerDirtyWhileClosed) {
                drawerDirtyWhileClosed = false
                sessionDrawerView.refresh()
            }
            syncPrimaryDockFrame()
        }
        pushDrawerLayout.onMorphProgress = { morphState ->
            sessionDrawerView.applyMorphProgress(morphState)
        }
        pushDrawerLayout.setDrawerContent(sessionDrawerView)
        pushDrawerLayout.setMainContent(mainScaffold)

        botPushedStage = FrameLayout(this).apply {
            visibility = View.INVISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            translationX = resources.displayMetrics.widthPixels.toFloat()
            isClickable = true
            isFocusable = true
        }
        botProfileView = BotProfileView(
            context = this,
            onBack = { AppStore.navigateBackInBotStack() },
            onOpenConversation = { convId -> AppStore.openBotConversation(convId, fromProfile = true) },
            onOpenConversationAtMessage = { convId, bubbleId, topicId ->
                AppStore.openBotConversation(
                    conversationId = convId,
                    fromProfile = true,
                    targetTopicId = topicId,
                    highlightBubbleId = bubbleId,
                )
            },
        ).apply {
            visibility = View.INVISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        botGroupProfileView = BotProfileView(
            context = this,
            onBack = { AppStore.navigateBackInBotStack() },
            onOpenConversation = { convId -> AppStore.openBotConversation(convId, fromProfile = true) },
            onOpenConversationAtMessage = { convId, bubbleId, topicId ->
                AppStore.openBotConversation(
                    conversationId = convId,
                    fromProfile = true,
                    targetTopicId = topicId,
                    highlightBubbleId = bubbleId,
                )
            },
        ).apply {
            visibility = View.INVISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        botInnerDimScrim = View(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            alpha = 0f
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        botInnerEdgeShadow = LeftEdgeShadowView(this).apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        botChatDetailView = BotChatDetailView(
            context = this,
            onBack = { AppStore.navigateBackInBotStack() },
            onOpenProfile = { botId -> AppStore.openBotProfile(botId, fromChat = true) },
            onLaunchMiniProgram = { mp -> AppStore.openMiniProgram(mp) },
            onRequestComposerMedia = ::launchComposerMedia,
        ).apply {
            visibility = View.INVISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        botPushedStage.addView(botGroupProfileView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        botPushedStage.addView(botProfileView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        botPushedStage.addView(botInnerDimScrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        botPushedStage.addView(botInnerEdgeShadow, FrameLayout.LayoutParams(overlayRoot.dp(16f), FrameLayout.LayoutParams.MATCH_PARENT))
        botPushedStage.addView(botChatDetailView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        globalSearchOverlayView = GlobalSearchOverlayView(
            context = this,
            onDismissed = {
                syncDrawerSwipeEnabled()
                syncSystemBarAppearance(force = true)
            },
            onResultNavigated = {
                if (pushDrawerLayout.isOpen) {
                    pushDrawerLayout.closeDrawer(animate = false)
                }
            },
            onOpenCreateProject = {
                MonochromeDialog.showCreateProject(this) { name, desc ->
                    val proj = AppStore.createProject(
                        name = name,
                        subtitle = desc,
                        fromProjectsHub = false,
                    )
                    MiloToast.show(this, L("已创建项目「${proj.name}」", "Created project \"${proj.name}\""))
                }
            },
            onOpenCreateTask = {
                MonochromeDialog.showScheduledTaskEditor(this) { title, prompt, cadence, timeLabel, targetSessionId ->
                    val task = AppStore.createScheduledTask(title, prompt, cadence, timeLabel, targetSessionId)
                    MiloToast.show(this, L("已创建定时任务「${task.title}」", "Created scheduled task \"${task.title}\""))
                }
            },
            onOpenPluginVault = {
                AppStore.selectDockItem(AppStore.CORE_PANEL_ID)
                panelTabView.post { panelTabView.openPluginPull() }
            },
        )

        miniProgramModal = MiniProgramModalSheet(
            context = this,
            onSendPromptToChat = { prompt ->
                val root = AppStore.rootStandaloneSession()
                if (AppStore.activeSessionId != root.id) {
                    AppStore.selectSession(root.id)
                }
                AppStore.sendChatMessage(prompt)
                AppStore.selectDockItem(AppStore.CORE_CHAT_ID)
            },
            onSendPromptToBot = { convId, prompt, mpName ->
                AppStore.sendBotConversationMessage(convId, prompt, miniProgramTag = mpName)
            },
            onDismiss = {
                miniProgramModal.resetClosedState()
                AppStore.closeMiniProgram()
            },
        ).apply {
            visibility = View.GONE
        }

        overlayRoot.addView(pushDrawerLayout, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        overlayRoot.addView(panelPreviewDimScrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        overlayRoot.addView(panelPreviewEdgeShadow, FrameLayout.LayoutParams(overlayRoot.dp(16f), FrameLayout.LayoutParams.MATCH_PARENT))
        overlayRoot.addView(panelPreviewWorkspaceView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        overlayRoot.addView(outerStackDimScrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        overlayRoot.addView(outerStackEdgeShadow, FrameLayout.LayoutParams(overlayRoot.dp(16f), FrameLayout.LayoutParams.MATCH_PARENT))
        overlayRoot.addView(pushedWorkspaceView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        overlayRoot.addView(botPushedStage, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        overlayRoot.addView(globalSearchOverlayView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        overlayRoot.addView(miniProgramModal, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        setContentView(overlayRoot)
        DisplayRefreshRateHelper.applyPeakRefreshRate(this, overlayRoot)

        // Keep pushDrawerLayout edge-to-edge behind status bar while safely insetting contents
        ViewCompat.setOnApplyWindowInsetsListener(overlayRoot) { view, windowInsets ->
            val topAndSide = windowInsets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())
            val navBottom = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val imeVisible = windowInsets.isVisible(WindowInsetsCompat.Type.ime())
            val imeBottom = if (imeVisible) windowInsets.getInsets(WindowInsetsCompat.Type.ime()).bottom else 0
            lastTopInset = topAndSide.top
            lastNavBottom = navBottom
            latestAppliedImeVisible = imeVisible
            latestAppliedImeBottom = imeBottom

            view.setPadding(topAndSide.left, 0, topAndSide.right, 0)
            rootChatTabView.setTopSafeInset(topAndSide.top)
            pushedWorkspaceView.setTopSafeInset(topAndSide.top)
            botTabView.setTopSafeInset(topAndSide.top)
            panelTabView.setTopSafeInset(topAndSide.top)
            dockedChiefChatView.setTopSafeInset(topAndSide.top)
            pinnedWorkspaceView.setTopSafeInset(topAndSide.top)
            panelPreviewWorkspaceView.setTopSafeInset(topAndSide.top)
            botProfileView.setTopSafeInset(topAndSide.top)
            botGroupProfileView.setTopSafeInset(topAndSide.top)
            botChatDetailView.setTopSafeInset(topAndSide.top)
            globalSearchOverlayView.setTopSafeInset(topAndSide.top)
            sessionDrawerView.setSystemInsets(topAndSide.top, maxOf(navBottom, imeBottom))

            if (!isImeAnimating && !inImePrepare && activeImeAnimations.isEmpty()) {
                val settled = ImeInsetResolver.resolveSettledIme(
                    rootImeVisible = imeVisible,
                    rootImeBottomPx = imeBottom,
                    latestAppliedImeVisible = imeVisible,
                    latestAppliedImeBottomPx = imeBottom,
                    navBottomPx = navBottom,
                    minOpenThresholdPx = view.dp(60f),
                    prevUpperImeBottomPx = animUpperImeBottom,
                )
                animUpperImeBottom = settled.upperImeBottomPx
                applyBottomAndImeFrame(settled.imeBottomPx, navBottom, settled.upperImeBottomPx, settled.fraction)
                dispatchImeSettledToActiveHost(settled.imeOpen)
            }
            WindowInsetsCompat.CONSUMED
        }

        ViewCompat.setWindowInsetsAnimationCallback(
            overlayRoot,
            object : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_STOP) {
                override fun onPrepare(animation: WindowInsetsAnimationCompat) {
                    if ((animation.typeMask and WindowInsetsCompat.Type.ime()) != 0) {
                        inImePrepare = true
                        overlayRoot.removeCallbacks(imePrepareWatchdog)
                        overlayRoot.removeCallbacks(imePostSettleReconcile)
                        overlayRoot.postDelayed(imePrepareWatchdog, 80L)
                    }
                }

                override fun onStart(
                    animation: WindowInsetsAnimationCompat,
                    bounds: WindowInsetsAnimationCompat.BoundsCompat,
                ): WindowInsetsAnimationCompat.BoundsCompat {
                    if ((animation.typeMask and WindowInsetsCompat.Type.ime()) != 0) {
                        inImePrepare = false
                        overlayRoot.removeCallbacks(imePrepareWatchdog)
                        activeImeAnimations.add(animation)
                        isImeAnimating = true
                        animUpperImeBottom = bounds.upperBound.bottom
                            .coerceAtLeast(lastNavBottom + overlayRoot.dp(220f))
                    }
                    return bounds
                }

                override fun onProgress(
                    insets: WindowInsetsCompat,
                    runningAnimations: MutableList<WindowInsetsAnimationCompat>,
                ): WindowInsetsCompat {
                    val hasImeAnim = runningAnimations.any {
                        (it.typeMask and WindowInsetsCompat.Type.ime()) != 0
                    }
                    if (!hasImeAnim) {
                        return insets
                    }
                    inImePrepare = false
                    overlayRoot.removeCallbacks(imePrepareWatchdog)
                    isImeAnimating = true
                    val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                    val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom.let {
                        if (it > 0) it else lastNavBottom
                    }
                    val upper = animUpperImeBottom
                        .coerceAtLeast(imeBottom)
                        .coerceAtLeast(navBottom + overlayRoot.dp(220f))
                    val fraction = ((imeBottom - navBottom).coerceAtLeast(0).toFloat() /
                        (upper - navBottom).coerceAtLeast(1)).coerceIn(0f, 1f)
                    applyBottomAndImeFrame(imeBottom, navBottom, upper, fraction)
                    return insets
                }

                override fun onEnd(animation: WindowInsetsAnimationCompat) {
                    if ((animation.typeMask and WindowInsetsCompat.Type.ime()) != 0) {
                        activeImeAnimations.remove(animation)
                        inImePrepare = false
                        overlayRoot.removeCallbacks(imePrepareWatchdog)
                        if (activeImeAnimations.isNotEmpty()) {
                            return
                        }
                        isImeAnimating = false
                        reconcileImeWithRootInsets()
                        // Re-verify one frame later in case OEM WindowManager updates root insets after onEnd.
                        overlayRoot.removeCallbacks(imePostSettleReconcile)
                        overlayRoot.post(imePostSettleReconcile)
                    }
                }
            },
        )

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackStarted(backEvent: BackEventCompat) {
                    predictiveMode = PredictiveMode.NONE
                    if (AnchoredPopover.isAnyOpen() || AppStore.activeMiniProgram != null || globalSearchOverlayView.isOpen) {
                        return
                    }
                    if (AppStore.isBotPushedActive) {
                        if (AppStore.isBotChatForeground && botChatDetailView.isMultiSelectActive) {
                            return
                        }
                        val fgProf = foregroundBotProfileView()
                        if (fgProf != null && fgProf.isInSubSection) {
                            predictiveMode = PredictiveMode.BOT_PROFILE_SECTION_POP
                            predictiveProfileView = fgProf
                            fgProf.onPredictiveBackStarted()
                            return
                        }
                        if (AppStore.willBotPopExitPushedStack()) {
                            if (AppStore.markActiveForegroundTargetsReadIfNeeded(notify = false)) {
                                botTabDirtyWhileCovered = true
                            }
                            predictiveMode = PredictiveMode.BOT_OUTER_EXIT
                            botOuterSpring.stop()
                            ensureUnderLayerVisibleAndFreshForExit()
                            enableBotOuterLayers()
                            botChatDetailView.isFrozenForExit = true
                        } else if (AppStore.canPopInnerBotStack()) {
                            if (AppStore.markActiveForegroundTargetsReadIfNeeded(notify = false)) {
                                botTabDirtyWhileCovered = true
                            }
                            val overEntry = AppStore.topBotNavEntry()
                            val underEntry = AppStore.underBotNavEntry()
                            val overV = viewForBotNavEntry(overEntry)
                            val underV = viewForBotNavEntry(underEntry)
                            if (overV != null && underV != null && overV !== underV) {
                                predictiveMode = PredictiveMode.BOT_INNER_POP
                                botInnerSpring.stop()
                                bindViewForBotNavEntry(underEntry)
                                if (overV === botChatDetailView) {
                                    botChatDetailView.isFrozenForExit = true
                                }
                                hideUnusedBotStageViews(underV, overV)
                                botInnerUnderView = underV
                                botInnerOverView = overV
                                botPushedStage.bringChildToFront(underV)
                                botPushedStage.bringChildToFront(botInnerDimScrim)
                                botPushedStage.bringChildToFront(botInnerEdgeShadow)
                                botPushedStage.bringChildToFront(overV)
                                enableBotInnerLayers()
                            }
                        }
                        return
                    }
                    if (AppStore.isPushedWorkspaceDockActive()) {
                        if (!pushedWorkspaceView.isComposerExpanded) {
                            if (AppStore.willPopExitPushedStack()) {
                                predictiveMode = PredictiveMode.OUTER_EXIT
                                outerStackSpring.stop()
                                ensureUnderLayerVisibleAndFreshForExit()
                                enableOuterStackLayers()
                                pushedWorkspaceView.isFrozenForExit = true
                            } else if (AppStore.canPopWithinChatTab()) {
                                predictiveMode = PredictiveMode.INNER_WORKSPACE
                                pushedWorkspaceView.onPredictiveBackStarted()
                            }
                        }
                    } else if (AppStore.activeDockId == AppStore.CORE_PANEL_ID &&
                        AppStore.previewFeatureTile != null &&
                        !panelPreviewWorkspaceView.hasDismissibleEmbeddedSearch()
                    ) {
                        predictiveMode = PredictiveMode.PANEL_PREVIEW_EXIT
                        panelPreviewSpring.stop()
                        panelPreviewWorkspaceView.prepareForExit()
                        panelPreviewWorkspaceView.isFrozenForExit = true
                        ensureUnderLayerVisibleAndFreshForExit()
                        enablePanelPreviewLayers()
                    } else if (pushDrawerLayout.isOpen) {
                        predictiveMode = PredictiveMode.DRAWER_CLOSE
                        pushDrawerLayout.onPredictiveBackStarted()
                    }
                }

                override fun handleOnBackProgressed(backEvent: BackEventCompat) {
                    when (predictiveMode) {
                        PredictiveMode.INNER_WORKSPACE -> {
                            if (!AppStore.isPushedWorkspaceDockActive()) {
                                predictiveMode = PredictiveMode.NONE
                                outerStackSpring.stop()
                                releaseOuterStackLayers()
                                applyOuterStackProgress(0f)
                            } else {
                                pushedWorkspaceView.onPredictiveBackProgressed(backEvent.progress)
                            }
                        }
                        PredictiveMode.OUTER_EXIT -> {
                            if (!AppStore.isPushedWorkspaceDockActive()) {
                                predictiveMode = PredictiveMode.NONE
                                outerStackSpring.stop()
                                releaseOuterStackLayers()
                                applyOuterStackProgress(0f)
                            } else {
                                val targetP = (1f - backEvent.progress * 0.88f).coerceIn(0.05f, 1f)
                                applyOuterStackProgress(targetP)
                            }
                        }
                        PredictiveMode.PANEL_PREVIEW_EXIT -> {
                            if (AppStore.activeDockId != AppStore.CORE_PANEL_ID || AppStore.previewFeatureTile == null) {
                                predictiveMode = PredictiveMode.NONE
                                panelPreviewSpring.stop()
                                releasePanelPreviewLayers()
                                applyPanelPreviewProgress(0f)
                            } else {
                                val targetP = (1f - backEvent.progress * 0.88f).coerceIn(0.05f, 1f)
                                applyPanelPreviewProgress(targetP)
                            }
                        }
                        PredictiveMode.BOT_INNER_POP -> {
                            if (!AppStore.isBotPushedActive) {
                                predictiveMode = PredictiveMode.NONE
                                botInnerSpring.stop()
                                releaseBotInnerLayers()
                                botOuterSpring.stop()
                                releaseBotOuterLayers()
                                applyBotOuterProgress(0f)
                            } else {
                                val targetD = (1f - backEvent.progress * 0.88f).coerceIn(0.05f, 1f)
                                applyBotInnerProgress(targetD)
                            }
                        }
                        PredictiveMode.BOT_OUTER_EXIT -> {
                            if (!AppStore.isBotPushedActive) {
                                predictiveMode = PredictiveMode.NONE
                                botOuterSpring.stop()
                                releaseBotOuterLayers()
                                applyBotOuterProgress(0f)
                            } else {
                                val targetP = (1f - backEvent.progress * 0.88f).coerceIn(0.05f, 1f)
                                applyBotOuterProgress(targetP)
                            }
                        }
                        PredictiveMode.BOT_PROFILE_SECTION_POP -> {
                            if (!AppStore.isBotPushedActive) {
                                predictiveMode = PredictiveMode.NONE
                                predictiveProfileView = null
                            } else {
                                (predictiveProfileView ?: foregroundBotProfileView())?.onPredictiveBackProgressed(backEvent.progress)
                            }
                        }
                        PredictiveMode.DRAWER_CLOSE -> {
                            if (!pushDrawerLayout.isOpen) {
                                predictiveMode = PredictiveMode.NONE
                            } else {
                                pushDrawerLayout.onPredictiveBackProgressed(backEvent.progress)
                            }
                        }
                        PredictiveMode.NONE -> Unit
                    }
                }

                override fun handleOnBackCancelled() {
                    val mode = predictiveMode
                    val profV = predictiveProfileView
                    predictiveMode = PredictiveMode.NONE
                    predictiveProfileView = null
                    when (mode) {
                        PredictiveMode.INNER_WORKSPACE -> {
                            if (AppStore.isPushedWorkspaceDockActive()) {
                                pushedWorkspaceView.onPredictiveBackCancelled()
                            } else {
                                outerStackSpring.stop()
                                releaseOuterStackLayers()
                                applyOuterStackProgress(0f)
                            }
                        }
                        PredictiveMode.OUTER_EXIT -> {
                            pushedWorkspaceView.isFrozenForExit = false
                            if (AppStore.isPushedWorkspaceDockActive()) {
                                animateOrSnapSpring(outerStackSpring, outerStackProgress * 1000f, 1000f) {
                                    enableOuterStackLayers()
                                }
                            } else {
                                outerStackSpring.stop()
                                releaseOuterStackLayers()
                                applyOuterStackProgress(0f)
                            }
                        }
                        PredictiveMode.PANEL_PREVIEW_EXIT -> {
                            panelPreviewWorkspaceView.isFrozenForExit = false
                            if (AppStore.activeDockId == AppStore.CORE_PANEL_ID && AppStore.previewFeatureTile != null) {
                                animateOrSnapSpring(panelPreviewSpring, panelPreviewProgress * 1000f, 1000f) {
                                    enablePanelPreviewLayers()
                                }
                            } else {
                                panelPreviewSpring.stop()
                                releasePanelPreviewLayers()
                                applyPanelPreviewProgress(0f)
                            }
                        }
                        PredictiveMode.BOT_INNER_POP -> {
                            botChatDetailView.isFrozenForExit = false
                            if (AppStore.isBotPushedActive) {
                                animateOrSnapSpring(botInnerSpring, botInnerDepth * 1000f, 1000f) {
                                    enableBotInnerLayers()
                                }
                            } else {
                                botInnerSpring.stop()
                                releaseBotInnerLayers()
                                botOuterSpring.stop()
                                releaseBotOuterLayers()
                                applyBotOuterProgress(0f)
                            }
                        }
                        PredictiveMode.BOT_OUTER_EXIT -> {
                            botChatDetailView.isFrozenForExit = false
                            if (AppStore.isBotPushedActive) {
                                animateOrSnapSpring(botOuterSpring, botOuterProgress * 1000f, 1000f) {
                                    enableBotOuterLayers()
                                }
                            } else {
                                botOuterSpring.stop()
                                releaseBotOuterLayers()
                                applyBotOuterProgress(0f)
                            }
                        }
                        PredictiveMode.BOT_PROFILE_SECTION_POP -> {
                            if (AppStore.isBotPushedActive) {
                                (profV ?: foregroundBotProfileView())?.onPredictiveBackCancelled()
                            }
                        }
                        PredictiveMode.DRAWER_CLOSE -> pushDrawerLayout.onPredictiveBackCancelled()
                        PredictiveMode.NONE -> Unit
                    }
                }

                override fun handleOnBackPressed() {
                    val mode = predictiveMode
                    val profV = predictiveProfileView
                    predictiveMode = PredictiveMode.NONE
                    predictiveProfileView = null
                    lastCompletedPredictiveMode = mode
                    when {
                        AnchoredPopover.dismissTop() -> Unit
                        AppStore.activeMiniProgram != null -> {
                            AppStore.closeMiniProgram()
                        }
                        globalSearchOverlayView.isOpen -> {
                            globalSearchOverlayView.close(animate = true)
                        }
                        AppStore.isBotProfileForeground &&
                            (profV ?: foregroundBotProfileView())?.popSubSectionIfNeeded() == true -> Unit
                        AppStore.isBotPushedActive && AppStore.topBotNavEntry() is AppStore.BotNavEntry.Chat &&
                            botChatDetailView.exitMultiSelectIfActive() -> Unit
                        AppStore.isBotPushedActive -> {
                            AppStore.navigateBackInBotStack()
                        }
                        AppStore.isPushedWorkspaceDockActive() &&
                            mode == PredictiveMode.NONE && pushedWorkspaceView.collapseComposerIfExpanded() -> Unit
                        AppStore.isPushedWorkspaceDockActive() &&
                            AppStore.navigateBackWithinChatTab() -> Unit
                        AppStore.activeDockId == AppStore.CORE_PANEL_ID && AppStore.previewFeatureTile != null &&
                            mode == PredictiveMode.NONE && panelPreviewWorkspaceView.dismissEmbeddedSearchIfNeeded() -> Unit
                        AppStore.activeDockId == AppStore.CORE_PANEL_ID && AppStore.closePanelFeaturePreview() -> Unit
                        pushDrawerLayout.isOpen ->
                            pushDrawerLayout.closeDrawer(true)
                        AppStore.isDockedChiefTabActive &&
                            dockedChiefChatView.exitMultiSelectIfActive() -> Unit
                        AppStore.isDockedChiefTabActive &&
                            dockedChiefChatView.collapseIme() -> Unit
                        mode == PredictiveMode.NONE && AppStore.activeDockId == AppStore.CORE_CHAT_ID &&
                            rootChatTabView.collapseComposerIfExpanded() -> Unit
                        AppStore.activeDockId == AppStore.CORE_BOT_ID && botTabView.closePullShelfIfOpen() -> Unit
                        AppStore.activeDockId == AppStore.CORE_PANEL_ID && panelTabView.closePluginPullIfOpen() -> Unit
                        AppStore.activeDockId == AppStore.CORE_PANEL_ID && panelTabView.finishPinEditing() -> Unit
                        AppStore.activeDockId == "dock_feat_projects" &&
                            pinnedWorkspaceView.dismissEmbeddedSearchIfNeeded() -> Unit
                        AppStore.activeDockId != AppStore.CORE_CHAT_ID -> AppStore.selectDockItem(AppStore.CORE_CHAT_ID)
                        else -> finish()
                    }
                }
            },
        )

        unsubscribeStore = AppStore.subscribe { renderAll() }
        renderAll()
        handleNotificationIntent(intent)
        handlePairingDeepLinkIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationIntent(intent)
        handlePairingDeepLinkIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            syncSystemDarkFromConfiguration(resources.configuration)
        }
        if (hasFocus && ::overlayRoot.isInitialized) {
            DisplayRefreshRateHelper.applyPeakRefreshRate(this, overlayRoot)
            if (!isImeAnimating && !inImePrepare && activeImeAnimations.isEmpty()) {
                overlayRoot.removeCallbacks(imePostSettleReconcile)
                overlayRoot.post(imePostSettleReconcile)
            }
        }
    }

    private fun handlePairingDeepLinkIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == MiloStreamService.ACTION_OPEN_NOTIFICATION) return
        val data = intent.data
        if (data?.scheme.equals("milo", ignoreCase = true) && !data?.host.equals("pair", ignoreCase = true)) {
            return
        }
        val raw = intent.dataString?.trim().orEmpty()
        if (raw.isEmpty() || !MiloOfferCodec.isOfferInput(raw)) return
        // Consume once so config changes or Recents restoration never re-trigger stale pairing offers.
        intent.data = null
        this.intent?.data = null
        val offer = MiloOfferCodec.parsePairingOffer(raw, rejectExpired = false)
        if (offer == null) {
            MiloToast.show(this, L("无效的 Milo 配对链接", "Invalid Milo pairing link"))
            return
        }
        if (offer.isExpired) {
            MiloToast.show(this, L("连接链接已过期，请在电脑上刷新后重试", "Pairing link expired. Refresh on your computer and try again"))
            return
        }
        MonochromeDialog.showConfirmPairOffer(
            context = this,
            hostName = offer.name,
        ) {
            MiloToast.show(this, L("正在连接「${offer.name}」…", "Connecting to \"${offer.name}\"…"))
            AppStore.pairAndConnectOfferUri(
                offerUri = raw,
                onPendingApproval = { host ->
                    val h = host.ifBlank { offer.name }
                    MiloToast.show(this, L("请在电脑「$h」上点「允许」", "Click \"Allow\" on \"$h\""))
                },
            ) { res ->
                val msg = when {
                    res.ok -> L("已连接「${res.hostName}」", "Connected to \"${res.hostName}\"")
                    res.pendingApproval -> res.error.ifBlank { L("请在电脑上点「允许」", "Click \"Allow\" on your computer") }
                    else -> res.error.ifBlank { L("连接失败，请重试", "Connection failed, please retry") }
                }
                MiloToast.show(this, msg)
            }
        }
    }

    private fun dismissTransientOverlaysForNavigation() {
        if (::pushDrawerLayout.isInitialized && pushDrawerLayout.isOpen) {
            pushDrawerLayout.closeDrawer(false)
        }
        if (::globalSearchOverlayView.isInitialized && globalSearchOverlayView.isOpen) {
            globalSearchOverlayView.close(animate = false)
        }
        AnchoredPopover.dismissAllImmediate()
        MonochromeDialog.dismissAllImmediate()
    }

    private fun handleNotificationIntent(intent: Intent?) {
        val target = MiloStreamService.parseNotificationTarget(intent) ?: return
        MiloStreamService.clearNotificationExtras(intent)
        MiloStreamService.clearNotificationExtras(this.intent)
        dismissTransientOverlaysForNavigation()
        AppStore.openNotificationTarget(target)
    }

    private fun isPanelPreviewActiveOrAnimating(): Boolean =
        (AppStore.activeDockId == AppStore.CORE_PANEL_ID && AppStore.previewFeatureTile != null) ||
            predictiveMode == PredictiveMode.PANEL_PREVIEW_EXIT ||
            panelPreviewSpring.isRunning ||
            panelPreviewProgress > 0.001f

    private fun isOuterStackActiveOrAnimating(): Boolean =
        AppStore.isPushedWorkspaceDockActive() ||
            predictiveMode == PredictiveMode.OUTER_EXIT ||
            outerStackSpring.isRunning ||
            outerStackProgress > 0.001f

    private fun isBotOuterActiveOrAnimating(): Boolean =
        AppStore.isBotPushedActive ||
            predictiveMode == PredictiveMode.BOT_OUTER_EXIT ||
            botOuterSpring.isRunning ||
            botOuterProgress > 0.001f

    private var rootChatDirtyWhileCovered = false
    private var botTabDirtyWhileCovered = false
    private var panelTabDirtyWhileCovered = false

    private fun ensureUnderLayerVisibleAndFreshForExit() {
        if (pushDrawerLayout.visibility != View.VISIBLE) {
            pushDrawerLayout.visibility = View.VISIBLE
        }
        if (isPanelPreviewActiveOrAnimating() && panelPreviewWorkspaceView.visibility != View.VISIBLE) {
            panelPreviewWorkspaceView.visibility = View.VISIBLE
        }
        if (rootChatDirtyWhileCovered && AppStore.activeDockId == AppStore.CORE_CHAT_ID) {
            rootChatDirtyWhileCovered = false
            rootChatTabView.render()
        }
        if (botTabDirtyWhileCovered && AppStore.activeDockId == AppStore.CORE_BOT_ID) {
            botTabDirtyWhileCovered = false
            botTabView.render()
        }
        if (panelTabDirtyWhileCovered && AppStore.activeDockId == AppStore.CORE_PANEL_ID) {
            panelTabDirtyWhileCovered = false
            panelTabView.render()
        }
    }

    private fun syncOccludedBaseVisibility() {
        val anyLayerOrTransition = panelPreviewLayersActive ||
            outerLayersActive ||
            botOuterLayersActive ||
            panelPreviewSpring.isRunning ||
            outerStackSpring.isRunning ||
            botOuterSpring.isRunning ||
            predictiveMode == PredictiveMode.PANEL_PREVIEW_EXIT ||
            predictiveMode == PredictiveMode.OUTER_EXIT ||
            predictiveMode == PredictiveMode.BOT_OUTER_EXIT
        val panelPreviewSettledFull = !anyLayerOrTransition &&
            AppStore.activeDockId == AppStore.CORE_PANEL_ID &&
            AppStore.previewFeatureTile != null &&
            panelPreviewProgress >= 0.995f
        val outerSettledFull = !anyLayerOrTransition &&
            AppStore.isPushedWorkspaceDockActive() &&
            outerStackProgress >= 0.995f
        val botOuterSettledFull = !anyLayerOrTransition &&
            AppStore.isBotPushedActive &&
            botOuterProgress >= 0.995f
        val baseOccluded = panelPreviewSettledFull || outerSettledFull || botOuterSettledFull
        val targetBaseVis = if (baseOccluded) View.INVISIBLE else View.VISIBLE
        if (pushDrawerLayout.visibility != targetBaseVis) {
            pushDrawerLayout.visibility = targetBaseVis
        }
        if (panelPreviewSettledFull && outerSettledFull) {
            if (panelPreviewWorkspaceView.visibility != View.INVISIBLE) {
                panelPreviewWorkspaceView.visibility = View.INVISIBLE
            }
        } else if (isPanelPreviewActiveOrAnimating() && panelPreviewWorkspaceView.visibility != View.VISIBLE) {
            panelPreviewWorkspaceView.visibility = View.VISIBLE
        }
    }

    private fun enablePanelPreviewLayers() {
        if (pushDrawerLayout.visibility != View.VISIBLE) {
            pushDrawerLayout.visibility = View.VISIBLE
        }
        if (!panelPreviewLayersActive) {
            panelPreviewLayersActive = true
            pushDrawerLayout.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            panelPreviewWorkspaceView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
    }

    private fun releasePanelPreviewLayers() {
        if (panelPreviewLayersActive) {
            panelPreviewLayersActive = false
            pushDrawerLayout.setLayerType(View.LAYER_TYPE_NONE, null)
            panelPreviewWorkspaceView.setLayerType(View.LAYER_TYPE_NONE, null)
        }
        syncOccludedBaseVisibility()
    }

    private fun applyPanelPreviewProgress(progress: Float) {
        val p = progress.coerceIn(0f, 1f)
        panelPreviewProgress = p
        val w = overlayRoot.width.toFloat().let {
            if (it > 0f) it else resources.displayMetrics.widthPixels.toFloat()
        }
        val active = (AppStore.activeDockId == AppStore.CORE_PANEL_ID && AppStore.previewFeatureTile != null) ||
            predictiveMode == PredictiveMode.PANEL_PREVIEW_EXIT ||
            panelPreviewSpring.isRunning ||
            p > 0.001f
        if (active) {
            val settledFull = p >= 0.995f && !panelPreviewSpring.isRunning && predictiveMode != PredictiveMode.PANEL_PREVIEW_EXIT
            val effP = if (settledFull) 1f else p
            val packed = NativePhysicsEngine.computeParallaxStackPacked(effP, w, AppStore.palette.isDark)
            val overTx = if (settledFull) 0f else NativePhysicsEngine.unpackParallaxOverTx(packed)
            val underTx = NativePhysicsEngine.unpackParallaxUnderTx(packed, w)
            val scrimAlpha = NativePhysicsEngine.unpackParallaxScrimAlpha(packed)
            val shadowAlpha = NativePhysicsEngine.unpackParallaxShadowAlpha(packed)
            val coveredByOuter = isOuterStackActiveOrAnimating()
            pushDrawerLayout.translationX = underTx
            panelPreviewDimScrim.visibility = View.VISIBLE
            panelPreviewDimScrim.alpha = scrimAlpha
            if (::panelTabView.isInitialized && (predictiveMode == PredictiveMode.PANEL_PREVIEW_EXIT || AppStore.previewFeatureTile == null)) {
                panelTabView.setLatchedSelectionProgress(effP)
            }
            panelPreviewWorkspaceView.visibility = View.VISIBLE
            panelPreviewWorkspaceView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            if (!coveredByOuter) {
                panelPreviewWorkspaceView.translationX = overTx
            }
            if (settledFull || overTx <= 0.5f || coveredByOuter) {
                panelPreviewEdgeShadow.visibility = View.GONE
            } else {
                panelPreviewEdgeShadow.visibility = View.VISIBLE
                panelPreviewEdgeShadow.translationX = overTx - overlayRoot.dpF(16f)
                panelPreviewEdgeShadow.alpha = shadowAlpha
            }
        } else {
            if (!isOuterStackActiveOrAnimating() && !isBotOuterActiveOrAnimating()) {
                pushDrawerLayout.translationX = 0f
            }
            panelPreviewDimScrim.visibility = View.GONE
            panelPreviewDimScrim.alpha = 0f
            panelPreviewEdgeShadow.visibility = View.GONE
            panelPreviewWorkspaceView.isFrozenForExit = false
            panelPreviewWorkspaceView.visibility = View.INVISIBLE
            panelPreviewWorkspaceView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            panelPreviewWorkspaceView.translationX = w
        }
        syncOccludedBaseVisibility()
    }

    private fun enableOuterStackLayers() {
        val targetUnder: View = if (isPanelPreviewActiveOrAnimating()) panelPreviewWorkspaceView else pushDrawerLayout
        if (targetUnder.visibility != View.VISIBLE) {
            targetUnder.visibility = View.VISIBLE
        }
        if (outerLayersActive && outerUnderLayerView !== targetUnder) {
            outerUnderLayerView?.setLayerType(View.LAYER_TYPE_NONE, null)
            targetUnder.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            outerUnderLayerView = targetUnder
            return
        }
        if (!outerLayersActive) {
            outerLayersActive = true
            outerUnderLayerView = targetUnder
            targetUnder.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            pushedWorkspaceView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
    }

    private fun releaseOuterStackLayers() {
        if (outerLayersActive) {
            outerLayersActive = false
            outerUnderLayerView?.setLayerType(View.LAYER_TYPE_NONE, null)
            outerUnderLayerView = null
            pushedWorkspaceView.setLayerType(View.LAYER_TYPE_NONE, null)
        }
        syncOccludedBaseVisibility()
    }

    private fun applyOuterStackProgress(progress: Float) {
        val p = progress.coerceIn(0f, 1f)
        outerStackProgress = p
        val w = overlayRoot.width.toFloat().let {
            if (it > 0f) it else resources.displayMetrics.widthPixels.toFloat()
        }
        val active = AppStore.isPushedWorkspaceDockActive() ||
            predictiveMode == PredictiveMode.OUTER_EXIT ||
            outerStackSpring.isRunning ||
            p > 0.001f
        val panelPreviewActive = isPanelPreviewActiveOrAnimating()
        if (active) {
            val settledFull = p >= 0.995f && !outerStackSpring.isRunning && predictiveMode != PredictiveMode.OUTER_EXIT
            val effP = if (settledFull) 1f else p
            val packed = NativePhysicsEngine.computeParallaxStackPacked(effP, w, AppStore.palette.isDark)
            val overTx = if (settledFull) 0f else NativePhysicsEngine.unpackParallaxOverTx(packed)
            val underTx = NativePhysicsEngine.unpackParallaxUnderTx(packed, w)
            val scrimAlpha = NativePhysicsEngine.unpackParallaxScrimAlpha(packed)
            val shadowAlpha = NativePhysicsEngine.unpackParallaxShadowAlpha(packed)
            if (panelPreviewActive) {
                panelPreviewWorkspaceView.translationX = underTx
            } else {
                pushDrawerLayout.translationX = underTx
            }
            outerStackDimScrim.visibility = View.VISIBLE
            outerStackDimScrim.alpha = scrimAlpha
            if (predictiveMode == PredictiveMode.OUTER_EXIT || !AppStore.isPushedWorkspaceDockActive()) {
                if (::panelTabView.isInitialized) panelTabView.setLatchedSelectionProgress(effP)
                if (::botTabView.isInitialized) botTabView.setLatchedSelectionProgress(effP)
            }
            pushedWorkspaceView.visibility = View.VISIBLE
            pushedWorkspaceView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            pushedWorkspaceView.translationX = overTx
            if (settledFull || overTx <= 0.5f) {
                outerStackEdgeShadow.visibility = View.GONE
            } else {
                outerStackEdgeShadow.visibility = View.VISIBLE
                outerStackEdgeShadow.translationX = overTx - overlayRoot.dpF(16f)
                outerStackEdgeShadow.alpha = shadowAlpha
            }
        } else {
            val botActive = isBotOuterActiveOrAnimating()
            if (panelPreviewActive && !panelPreviewSpring.isRunning && predictiveMode != PredictiveMode.PANEL_PREVIEW_EXIT) {
                panelPreviewWorkspaceView.translationX = 0f
            }
            if (!botActive) {
                if (!panelPreviewActive) {
                    pushDrawerLayout.translationX = 0f
                }
                outerStackDimScrim.visibility = View.GONE
                outerStackDimScrim.alpha = 0f
                outerStackEdgeShadow.visibility = View.GONE
            }
            pushedWorkspaceView.isFrozenForExit = false
            pushedWorkspaceView.visibility = View.INVISIBLE
            pushedWorkspaceView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            pushedWorkspaceView.translationX = w
        }
        syncOccludedBaseVisibility()
    }

    private fun enableBotOuterLayers() {
        if (pushDrawerLayout.visibility != View.VISIBLE) {
            pushDrawerLayout.visibility = View.VISIBLE
        }
        if (!botOuterLayersActive) {
            botOuterLayersActive = true
            pushDrawerLayout.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            botPushedStage.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
    }

    private fun releaseBotOuterLayers() {
        if (botOuterLayersActive) {
            botOuterLayersActive = false
            pushDrawerLayout.setLayerType(View.LAYER_TYPE_NONE, null)
            botPushedStage.setLayerType(View.LAYER_TYPE_NONE, null)
        }
        syncOccludedBaseVisibility()
    }

    private fun applyBotOuterProgress(progress: Float) {
        val p = progress.coerceIn(0f, 1f)
        botOuterProgress = p
        val w = overlayRoot.width.toFloat().let {
            if (it > 0f) it else resources.displayMetrics.widthPixels.toFloat()
        }
        val active = AppStore.isBotPushedActive ||
            predictiveMode == PredictiveMode.BOT_OUTER_EXIT ||
            botOuterSpring.isRunning ||
            p > 0.001f
        if (active) {
            val settledFull = p >= 0.995f && !botOuterSpring.isRunning && predictiveMode != PredictiveMode.BOT_OUTER_EXIT
            val effP = if (settledFull) 1f else p
            val packed = NativePhysicsEngine.computeParallaxStackPacked(effP, w, AppStore.palette.isDark)
            val overTx = if (settledFull) 0f else NativePhysicsEngine.unpackParallaxOverTx(packed)
            val underTx = NativePhysicsEngine.unpackParallaxUnderTx(packed, w)
            val scrimAlpha = NativePhysicsEngine.unpackParallaxScrimAlpha(packed)
            val shadowAlpha = NativePhysicsEngine.unpackParallaxShadowAlpha(packed)
            pushDrawerLayout.translationX = underTx
            outerStackDimScrim.visibility = View.VISIBLE
            outerStackDimScrim.alpha = scrimAlpha
            botPushedStage.visibility = View.VISIBLE
            botPushedStage.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            botPushedStage.translationX = overTx
            if (::botTabView.isInitialized && (predictiveMode == PredictiveMode.BOT_OUTER_EXIT || !AppStore.isBotPushedActive)) {
                botTabView.setLatchedSelectionProgress(effP)
            }
            if (settledFull || overTx <= 0.5f) {
                outerStackEdgeShadow.visibility = View.GONE
            } else {
                outerStackEdgeShadow.visibility = View.VISIBLE
                outerStackEdgeShadow.translationX = overTx - overlayRoot.dpF(16f)
                outerStackEdgeShadow.alpha = shadowAlpha
            }
        } else {
            val chatActive = isOuterStackActiveOrAnimating()
            val panelPreviewActive = isPanelPreviewActiveOrAnimating()
            if (!chatActive) {
                if (!panelPreviewActive) {
                    pushDrawerLayout.translationX = 0f
                }
                outerStackDimScrim.visibility = View.GONE
                outerStackDimScrim.alpha = 0f
                outerStackEdgeShadow.visibility = View.GONE
            }
            botChatDetailView.isFrozenForExit = false
            botPushedStage.visibility = View.INVISIBLE
            botPushedStage.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            botPushedStage.translationX = w
            botProfileView.visibility = View.INVISIBLE
            botProfileView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            botGroupProfileView.visibility = View.INVISIBLE
            botGroupProfileView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            botChatDetailView.visibility = View.INVISIBLE
            botChatDetailView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        syncOccludedBaseVisibility()
    }

    private fun enableBotInnerLayers() {
        if (!botInnerLayersActive) {
            botInnerLayersActive = true
            botInnerUnderView?.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            botInnerOverView?.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
    }

    private fun releaseBotInnerLayers() {
        if (botInnerLayersActive) {
            botInnerLayersActive = false
            botInnerUnderView?.setLayerType(View.LAYER_TYPE_NONE, null)
            botInnerOverView?.setLayerType(View.LAYER_TYPE_NONE, null)
        }
    }

    private fun applyBotInnerProgress(depth: Float) {
        val d = depth.coerceIn(0f, 1f)
        botInnerDepth = d
        val w = botPushedStage.width.toFloat().let {
            if (it > 0f) it else resources.displayMetrics.widthPixels.toFloat()
        }
        val under = botInnerUnderView
        val over = botInnerOverView
        if (under == null || over == null) return
        val packed = NativePhysicsEngine.computeParallaxStackPacked(d, w, AppStore.palette.isDark)
        val overTx = NativePhysicsEngine.unpackParallaxOverTx(packed)
        val underTx = NativePhysicsEngine.unpackParallaxUnderTx(packed, w)
        val scrimAlpha = NativePhysicsEngine.unpackParallaxScrimAlpha(packed)
        val shadowAlpha = NativePhysicsEngine.unpackParallaxShadowAlpha(packed)
        under.visibility = View.VISIBLE
        under.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        under.translationX = underTx
        botInnerDimScrim.visibility = View.VISIBLE
        botInnerDimScrim.alpha = scrimAlpha
        over.visibility = View.VISIBLE
        over.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        over.translationX = overTx
        botInnerEdgeShadow.visibility = View.VISIBLE
        botInnerEdgeShadow.translationX = overTx - overlayRoot.dpF(16f)
        botInnerEdgeShadow.alpha = shadowAlpha
    }

    private fun hideUnusedBotStageViews(keepA: View?, keepB: View? = null) {
        listOf<View>(botProfileView, botGroupProfileView, botChatDetailView).forEach { v ->
            if (v !== keepA && v !== keepB) {
                v.visibility = View.INVISIBLE
                v.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
        }
    }

    private fun applyBotInnerSettled() {
        val w = botPushedStage.width.toFloat().let {
            if (it > 0f) it else resources.displayMetrics.widthPixels.toFloat()
        }
        botInnerDepth = 1f
        botInnerUnderView = null
        botInnerOverView = null
        botInnerDimScrim.visibility = View.GONE
        botInnerDimScrim.alpha = 0f
        botInnerEdgeShadow.visibility = View.GONE
        botChatDetailView.isFrozenForExit = false
        val activeView = viewForBotNavEntry(AppStore.topBotNavEntry())
        listOf<View>(botProfileView, botGroupProfileView, botChatDetailView).forEach { v ->
            val show = v === activeView
            v.visibility = if (show) View.VISIBLE else View.INVISIBLE
            v.importantForAccessibility = if (show) {
                View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            } else {
                View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            v.translationX = if (show) 0f else w
        }
        if (activeView != null) {
            botPushedStage.bringChildToFront(activeView)
        }
    }

    private fun syncPrimaryDockFrame() {
        val dockFade = (lastImeFraction / 0.55f).coerceIn(0f, 1f)
        val dockBaseOffset = BorderlessDockMath.computeDockBottomOffsetPx(lastNavBottom, resources.displayMetrics.density)
        primaryDockView.alpha = 1f - dockFade
        primaryDockView.translationY = -dockBaseOffset + overlayRoot.dpF(24f) * dockFade
        primaryDockView.visibility = if (dockFade >= 0.99f) View.INVISIBLE else View.VISIBLE

        val showDockScrim = AppStore.activeDockId != AppStore.CORE_CHAT_ID &&
            AppStore.activeDockId != AppStore.DOCK_CHIEF_ID &&
            AppStore.activeDockId != AppStore.CORE_PANEL_ID
        dockBottomScrimView.visibility = if (showDockScrim) View.VISIBLE else View.GONE
        val h = mainScaffold.height
        if (showDockScrim && h > 0) {
            val dockH = primaryDockView.height.takeIf { it > 0 } ?: overlayRoot.dp(BorderlessDockMath.DOCK_CONTAINER_HEIGHT_DP)
            val dockAnchor = h + primaryDockView.translationY - dockH + overlayRoot.dpF(8f)
            val navAnchor = h - lastNavBottom + overlayRoot.dpF(4f)
            dockBottomScrimView.featherHeightDp = 26f + 12f * (1f - dockFade)
            dockBottomScrimView.updateAnchorTop(dockAnchor + (navAnchor - dockAnchor) * dockFade)
        }
    }

    private fun reconcileImeWithRootInsets() {
        if (!::overlayRoot.isInitialized || isDestroyed || isFinishing) return
        val rootInsets = ViewCompat.getRootWindowInsets(overlayRoot)
        val finalNav = rootInsets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: lastNavBottom
        val rootImeVisible = rootInsets?.isVisible(WindowInsetsCompat.Type.ime())
        val rootImeBottom = rootInsets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom
        val settled = ImeInsetResolver.resolveSettledIme(
            rootImeVisible = rootImeVisible,
            rootImeBottomPx = rootImeBottom,
            latestAppliedImeVisible = latestAppliedImeVisible,
            latestAppliedImeBottomPx = latestAppliedImeBottom,
            navBottomPx = finalNav,
            minOpenThresholdPx = overlayRoot.dp(60f),
            prevUpperImeBottomPx = animUpperImeBottom,
        )
        lastNavBottom = finalNav
        animUpperImeBottom = settled.upperImeBottomPx
        applyBottomAndImeFrame(settled.imeBottomPx, finalNav, settled.upperImeBottomPx, settled.fraction)
        dispatchImeSettledToActiveHost(settled.imeOpen)
    }

    private fun dispatchImeSettledToActiveHost(imeOpen: Boolean) {
        val miniProgramOpen = miniProgramModal.visibility == View.VISIBLE
        val globalSearchOpen = ::globalSearchOverlayView.isInitialized && globalSearchOverlayView.isOpen
        val pushed = AppStore.isPushedWorkspaceDockActive()
        val pushedBotChatActive = AppStore.isBotPushedActive &&
            AppStore.topBotNavEntry() is AppStore.BotNavEntry.Chat && !miniProgramOpen && !globalSearchOpen
        val dockedChiefActive = AppStore.isDockedChiefTabActive && !pushed && !pushDrawerLayout.isOpen && !miniProgramOpen && !globalSearchOpen
        val rootChatActive = AppStore.activeDockId == AppStore.CORE_CHAT_ID &&
            !pushed && !pushDrawerLayout.isOpen && !AppStore.isBotPushedActive && !miniProgramOpen && !globalSearchOpen
        if (pushedBotChatActive) {
            rootChatTabView.onImeAnimationSettled(false)
            pushedWorkspaceView.onImeAnimationSettled(false)
            dockedChiefChatView.onImeAnimationSettled(false)
            botChatDetailView.onImeAnimationSettled(imeOpen)
        } else if (dockedChiefActive) {
            rootChatTabView.onImeAnimationSettled(false)
            pushedWorkspaceView.onImeAnimationSettled(false)
            botChatDetailView.onImeAnimationSettled(false)
            dockedChiefChatView.onImeAnimationSettled(imeOpen)
        } else if (pushed && !miniProgramOpen) {
            rootChatTabView.onImeAnimationSettled(false)
            pushedWorkspaceView.onImeAnimationSettled(imeOpen)
            botChatDetailView.onImeAnimationSettled(false)
            dockedChiefChatView.onImeAnimationSettled(false)
        } else if (rootChatActive) {
            pushedWorkspaceView.onImeAnimationSettled(false)
            rootChatTabView.onImeAnimationSettled(imeOpen)
            botChatDetailView.onImeAnimationSettled(false)
            dockedChiefChatView.onImeAnimationSettled(false)
        } else {
            pushedWorkspaceView.onImeAnimationSettled(false)
            rootChatTabView.onImeAnimationSettled(false)
            botChatDetailView.onImeAnimationSettled(false)
            dockedChiefChatView.onImeAnimationSettled(false)
        }
    }

    private fun applyBottomAndImeFrame(
        imeBottom: Int,
        navBottom: Int,
        upperImeBottom: Int,
        imeFraction: Float,
    ) {
        val pushed = AppStore.isPushedWorkspaceDockActive()
        val miniProgramOpen = miniProgramModal.visibility == View.VISIBLE
        val globalSearchOpen = ::globalSearchOverlayView.isInitialized && globalSearchOverlayView.isOpen
        lastImeBottom = imeBottom
        lastNavBottom = navBottom
        lastImeFraction = imeFraction
        syncPrimaryDockFrame()

        val animating = isImeAnimating
        if (!animating || pushDrawerLayout.isOpen) {
            sessionDrawerView.setSystemInsets(lastTopInset, maxOf(navBottom, imeBottom))
        }
        if (::globalSearchOverlayView.isInitialized && (!animating || globalSearchOpen)) {
            globalSearchOverlayView.onImeFrame(imeBottom, navBottom)
        }

        val pushedBotChatActive = AppStore.isBotPushedActive &&
            AppStore.topBotNavEntry() is AppStore.BotNavEntry.Chat && !miniProgramOpen && !globalSearchOpen
        val dockedChiefActive = AppStore.isDockedChiefTabActive && !pushed && !pushDrawerLayout.isOpen && !miniProgramOpen && !globalSearchOpen
        val rootChatActive = AppStore.activeDockId == AppStore.CORE_CHAT_ID &&
            !pushed && !pushDrawerLayout.isOpen && !AppStore.isBotPushedActive && !miniProgramOpen && !globalSearchOpen
        if (pushedBotChatActive) {
            if (!animating) {
                rootChatTabView.onImeFrame(0, navBottom, 0, 0f, false)
                pushedWorkspaceView.onImeFrame(0, navBottom, 0, 0f, false)
                dockedChiefChatView.onImeFrame(0, navBottom, 0, 0f, false)
            }
            botChatDetailView.onImeFrame(imeBottom, navBottom, upperImeBottom, imeFraction, isImeAnimating)
        } else if (dockedChiefActive) {
            if (!animating) {
                rootChatTabView.onImeFrame(0, navBottom, 0, 0f, false)
                pushedWorkspaceView.onImeFrame(0, navBottom, 0, 0f, false)
                botChatDetailView.onImeFrame(0, navBottom, 0, 0f, false)
            }
            dockedChiefChatView.onImeFrame(imeBottom, navBottom, upperImeBottom, imeFraction, isImeAnimating)
        } else if (pushed && !miniProgramOpen) {
            if (!animating) {
                rootChatTabView.onImeFrame(0, navBottom, 0, 0f, false)
                botChatDetailView.onImeFrame(0, navBottom, 0, 0f, false)
                dockedChiefChatView.onImeFrame(0, navBottom, 0, 0f, false)
            }
            pushedWorkspaceView.onImeFrame(imeBottom, navBottom, upperImeBottom, imeFraction, isImeAnimating)
        } else if (rootChatActive) {
            if (!animating) {
                pushedWorkspaceView.onImeFrame(0, navBottom, 0, 0f, false)
                botChatDetailView.onImeFrame(0, navBottom, 0, 0f, false)
                dockedChiefChatView.onImeFrame(0, navBottom, 0, 0f, false)
            }
            rootChatTabView.onImeFrame(imeBottom, navBottom, upperImeBottom, imeFraction, isImeAnimating)
        } else if (!animating) {
            pushedWorkspaceView.onImeFrame(0, navBottom, 0, 0f, false)
            rootChatTabView.onImeFrame(0, navBottom, 0, 0f, false)
            botChatDetailView.onImeFrame(0, navBottom, 0, 0f, false)
            dockedChiefChatView.onImeFrame(0, navBottom, 0, 0f, false)
        }

        val botProfileForeground = AppStore.isBotProfileForeground && !miniProgramOpen
        if (!animating || botProfileForeground) {
            val profileBottomPad = maxOf(navBottom, if (botProfileForeground) imeBottom else 0)
            botProfileView.updateBottomPadding(profileBottomPad)
            botGroupProfileView.updateBottomPadding(profileBottomPad)
        }

        val dockBaseOffset = BorderlessDockMath.computeDockBottomOffsetPx(navBottom, resources.displayMetrics.density).roundToInt()
        val baseNonChatPad = dockBaseOffset + overlayRoot.dp(BorderlessDockMath.DOCK_CONTAINER_HEIGHT_DP + 12f)
        val botTabOwner = AppStore.activeDockId == AppStore.CORE_BOT_ID &&
            !AppStore.isBotPushedActive &&
            !pushDrawerLayout.isOpen &&
            !miniProgramOpen
        val botPad = if (botTabOwner) maxOf(baseNonChatPad, imeBottom) else baseNonChatPad
        val pinnedTabActive = AppStore.dockItems.firstOrNull { it.id == AppStore.activeDockId }
            ?.let { !it.isCore && it.id != AppStore.DOCK_CHIEF_ID } == true
        val panelPreviewActive = AppStore.activeDockId == AppStore.CORE_PANEL_ID && AppStore.previewFeatureTile != null
        val pinnedImeOwner = pinnedTabActive && !miniProgramOpen && !pushed && !pushDrawerLayout.isOpen && !AppStore.isBotPushedActive
        val panelPreviewImeOwner = panelPreviewActive && !miniProgramOpen && !pushed && !AppStore.isBotPushedActive

        if (!animating || botTabOwner) {
            botTabView.updateBottomSafeInset(botPad)
        }
        if (!animating) {
            panelTabView.updateBottomSafeInset(baseNonChatPad, navBottom)
        }
        if (!animating || pinnedImeOwner) {
            pinnedWorkspaceView.updateBottomAndImeInsets(
                navDockBottomPx = baseNonChatPad,
                imeBottomPx = if (pinnedImeOwner) imeBottom else 0,
            )
        }
        if (!animating || panelPreviewImeOwner) {
            panelPreviewWorkspaceView.updateBottomAndImeInsets(
                navDockBottomPx = navBottom,
                imeBottomPx = if (panelPreviewImeOwner) imeBottom else 0,
            )
        }
        if (!animating || miniProgramOpen) {
            miniProgramModal.updateSystemInsets(lastTopInset, maxOf(imeBottom, navBottom))
        }
    }

    private fun resetDockTabViewTransform(view: View) {
        view.animate().cancel()
        if (view.alpha != 1f) view.alpha = 1f
        if (view.translationX != 0f) view.translationX = 0f
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (dragController.isDragging) {
            return dragController.handleDispatchTouch(ev)
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun computeDockRenderSig(activeDock: String, isDark: Boolean): Int {
        var hash = 31 * activeDock.hashCode() + if (isDark) 1 else 0
        hash = 31 * hash + AppStore.effectiveLanguage.ordinal
        hash = 31 * hash + AppStore.chiefUnreadCount()
        hash = 31 * hash + AppStore.chiefRunState().ordinal
        val (chiefStyle, chiefColor) = AppStore.chiefAvatarStyleAndColor()
        hash = 31 * hash + chiefStyle.ordinal
        hash = 31 * hash + chiefColor
        for (item in AppStore.dockItems) {
            hash = 31 * hash + item.id.hashCode()
            hash = 31 * hash + item.badgeCount
            hash = 31 * hash + item.title.hashCode()
            if (item.kind == DockItemKind.PINNED_PROJECT) {
                hash = 31 * hash + AppStore.projectActivityState(item.targetId).ordinal
            }
        }
        return hash
    }

    private fun syncSystemBarAppearance(force: Boolean = false) {
        val p = AppStore.palette
        val activeDock = AppStore.activeDockId
        val globalSearchOpen = ::globalSearchOverlayView.isInitialized && globalSearchOverlayView.isOpen
        val darkShelfOverStatusBar = if (globalSearchOpen) {
            false
        } else {
            when (activeDock) {
                AppStore.CORE_PANEL_ID -> ::panelTabView.isInitialized && AppStore.previewFeatureTile == null && !AppStore.isBotPushedActive && panelTabView.isDarkShelfOpen
                AppStore.CORE_BOT_ID -> ::botTabView.isInitialized && !AppStore.isBotPushedActive && botTabView.isDarkShelfOpen
                else -> false
            }
        }
        val lightStatusBars = !p.isDark && !darkShelfOverStatusBar
        val lightNavBars = !p.isDark
        if (force || lastAppliedLightStatusBars != lightStatusBars || lastAppliedLightNavBars != lightNavBars) {
            lastAppliedLightStatusBars = lightStatusBars
            lastAppliedLightNavBars = lightNavBars
            val insetsController = WindowCompat.getInsetsController(window, window.decorView)
            insetsController.isAppearanceLightStatusBars = lightStatusBars
            insetsController.isAppearanceLightNavigationBars = lightNavBars
        }
    }

    private fun renderAll() {
        AppStore.consumeLastToastMessage()?.let { msg ->
            if (!isDestroyed && !isFinishing) {
                MiloToast.show(this, msg)
            }
        }
        AppStore.consumePendingNotificationBanner()?.let { banner ->
            if (!isDestroyed && !isFinishing) {
                MiloToast.showNotificationBanner(
                    context = this,
                    title = banner.title,
                    body = banner.body,
                    avatarStyle = banner.avatarStyle,
                    avatarColor = banner.avatarColor,
                    fallbackGlyph = banner.fallbackGlyph,
                ) {
                    if (!isDestroyed && !isFinishing) {
                        dismissTransientOverlaysForNavigation()
                        AppStore.openNotificationTarget(banner.target)
                    }
                }
            }
        }
        val p = AppStore.palette
        val curLang = AppStore.effectiveLanguage
        val themeChanged = lastRenderedIsDark != p.isDark || lastRenderedLanguage != curLang
        val activeDock = AppStore.activeDockId
        val activeDockItem = AppStore.dockItems.firstOrNull { it.id == activeDock }
        val previewTile = if (activeDock == AppStore.CORE_PANEL_ID) AppStore.previewFeatureTile else null
        syncSystemBarAppearance(force = themeChanged)
        HostSwitchProgressOverlay.update(this, AppStore.hostSwitchProgress)

        val nowPushedActive = AppStore.isPushedWorkspaceDockActive()
        val nowBotPushedActive = AppStore.isBotPushedActive
        val nowBotChatFg = nowBotPushedActive && AppStore.topBotNavEntry() is AppStore.BotNavEntry.Chat
        val nowDockedChiefActive = activeDock == AppStore.DOCK_CHIEF_ID
        val customDockItem = activeDockItem?.takeIf { !it.isCore && it.id != AppStore.DOCK_CHIEF_ID }
        val nowPanelPreviewActive = previewTile != null
        val showPinnedWorkspace = customDockItem != null

        // Never allow a dropped or cross-gesture predictiveMode to hold an exited overlay half-open on screen.
        if (!nowBotPushedActive && (
                predictiveMode == PredictiveMode.BOT_OUTER_EXIT ||
                    predictiveMode == PredictiveMode.BOT_INNER_POP ||
                    predictiveMode == PredictiveMode.BOT_PROFILE_SECTION_POP
                )
        ) {
            predictiveMode = PredictiveMode.NONE
            predictiveProfileView = null
        }
        if (!nowPushedActive && (
                predictiveMode == PredictiveMode.OUTER_EXIT ||
                    predictiveMode == PredictiveMode.INNER_WORKSPACE
                )
        ) {
            predictiveMode = PredictiveMode.NONE
        }
        if (!nowPanelPreviewActive && predictiveMode == PredictiveMode.PANEL_PREVIEW_EXIT) {
            predictiveMode = PredictiveMode.NONE
        }

        if (AppStore.isDispatchingStreamingTick &&
            !themeChanged &&
            hasRenderedMainOnce &&
            activeDock == lastRenderedDockId &&
            nowPushedActive == wasPushedActive &&
            nowPanelPreviewActive == wasPanelPreviewActive &&
            nowBotPushedActive == wasBotPushedActive &&
            nowBotChatFg == wasBotChatForeground &&
            nowDockedChiefActive == wasDockedChiefActive
        ) {
            when {
                nowBotChatFg -> {
                    val entry = AppStore.topBotNavEntry()
                    if (entry is AppStore.BotNavEntry.Chat) {
                        botChatDetailView.bindConversation(entry.conversationId)
                    }
                }
                nowPushedActive -> pushedWorkspaceView.render()
                previewTile != null ->
                    panelPreviewWorkspaceView.bind("dock_${previewTile.targetId}", previewTile.targetId, previewTile.title, previewTile)
                activeDock == AppStore.CORE_CHAT_ID -> rootChatTabView.render()
                activeDock == AppStore.CORE_BOT_ID -> botTabView.render()
                activeDock == AppStore.CORE_PANEL_ID -> panelTabView.render()
                nowDockedChiefActive -> {
                    AppStore.currentChiefConversationId()?.let { chiefConvId ->
                        dockedChiefChatView.bindConversation(chiefConvId)
                    }
                }
                customDockItem != null ->
                    pinnedWorkspaceView.bind(customDockItem.id, customDockItem.targetId, customDockItem.title)
            }
            val dockSig = computeDockRenderSig(activeDock, p.isDark)
            if (dockSig != lastDockRenderSig) {
                lastDockRenderSig = dockSig
                primaryDockView.render()
            }
            if (pushDrawerLayout.isDrawerVisibleOrAnimating) {
                drawerDirtyWhileClosed = false
                sessionDrawerView.refresh()
            } else {
                drawerDirtyWhileClosed = true
            }
            return
        }

        lastRenderedIsDark = p.isDark
        lastRenderedLanguage = curLang
        val dockChanged = lastRenderedDockId != null && lastRenderedDockId != activeDock
        val customWorkspaceTargetId = customDockItem?.targetId
        val pageBg = when {
            activeDock == AppStore.CORE_CHAT_ID -> p.bgChat
            activeDock == AppStore.CORE_BOT_ID && AppStore.activeBotSubTab == BotSubTab.MESSAGES -> p.bgChat
            activeDock == AppStore.CORE_PANEL_ID -> p.bgChat
            activeDock == AppStore.DOCK_CHIEF_ID -> p.bgChat
            customWorkspaceTargetId == "feat_projects" ||
                customWorkspaceTargetId == "feat_scheduled_tasks" ||
                customDockItem?.kind == DockItemKind.PINNED_PROJECT -> p.bgChat
            else -> p.bgPrimary
        }
        if (lastWindowBgColor != pageBg) {
            lastWindowBgColor = pageBg
            window.setBackgroundDrawable(ColorDrawable(pageBg))
        }
        overlayRoot.setBackgroundColor(pageBg)
        mainScaffold.setBackgroundColor(pageBg)
        dockBottomScrimView.baseColor = pageBg
        primaryDockView.surfaceBackdropColor = pageBg
        syncPrimaryDockFrame()
        pushedWorkspaceView.setBackgroundColor(p.bgChat)
        panelPreviewEdgeShadow.isDark = p.isDark
        outerStackEdgeShadow.isDark = p.isDark
        pushDrawerLayout.applyTheme()

        rootChatTabView.visibility = if (activeDock == AppStore.CORE_CHAT_ID) View.VISIBLE else View.GONE
        botTabView.visibility = if (activeDock == AppStore.CORE_BOT_ID) View.VISIBLE else View.GONE
        panelTabView.visibility = if (activeDock == AppStore.CORE_PANEL_ID) View.VISIBLE else View.GONE
        if (activeDock != AppStore.CORE_PANEL_ID) panelTabView.finishPinEditing()
        dockedChiefChatView.visibility = if (nowDockedChiefActive) View.VISIBLE else View.GONE
        pinnedWorkspaceView.visibility = if (showPinnedWorkspace) View.VISIBLE else View.GONE

        val skipCoveredRootChat = !themeChanged &&
            wasPushedActive &&
            nowPushedActive &&
            !outerStackSpring.isRunning &&
            predictiveMode != PredictiveMode.OUTER_EXIT
        val skipCoveredBotTab = !themeChanged &&
            wasBotPushedActive &&
            nowBotPushedActive &&
            !botOuterSpring.isRunning &&
            predictiveMode != PredictiveMode.BOT_OUTER_EXIT
        val skipCoveredPanel = !themeChanged &&
            wasPanelPreviewActive &&
            nowPanelPreviewActive &&
            !panelPreviewSpring.isRunning &&
            predictiveMode != PredictiveMode.PANEL_PREVIEW_EXIT
        when {
            activeDock == AppStore.CORE_CHAT_ID -> {
                if (skipCoveredRootChat) {
                    rootChatDirtyWhileCovered = true
                } else {
                    rootChatDirtyWhileCovered = false
                    rootChatTabView.render()
                }
            }
            activeDock == AppStore.CORE_BOT_ID -> {
                if (skipCoveredBotTab) {
                    botTabDirtyWhileCovered = true
                } else {
                    botTabDirtyWhileCovered = false
                    botTabView.render()
                }
            }
            activeDock == AppStore.CORE_PANEL_ID -> {
                if (skipCoveredPanel) {
                    panelTabDirtyWhileCovered = true
                } else {
                    panelTabDirtyWhileCovered = false
                    panelTabView.render()
                }
            }
            nowDockedChiefActive -> {
                val chiefConvId = AppStore.currentChiefConversationId() ?: AppStore.resolveChiefConversation()?.id
                if (chiefConvId != null) {
                    dockedChiefChatView.isFrozenForExit = false
                    if (!wasDockedChiefActive && !dockedChiefChatView.isUserDetachedFromBottom) {
                        dockedChiefChatView.prepareForFreshEntry()
                    }
                    if (!nowBotPushedActive && !pushDrawerLayout.isOpen) {
                        dockedChiefChatView.onImeFrame(lastImeBottom, lastNavBottom, animUpperImeBottom, lastImeFraction, isImeAnimating)
                    } else {
                        dockedChiefChatView.onImeFrame(0, lastNavBottom, 0, 0f, false)
                    }
                    dockedChiefChatView.bindConversation(chiefConvId)
                }
            }
            customDockItem != null -> {
                pinnedWorkspaceView.isFrozenForExit = false
                pinnedWorkspaceView.bind(customDockItem.id, customDockItem.targetId, customDockItem.title)
            }
        }

        val anyOverlayJustExited = (wasPushedActive && !nowPushedActive) ||
            (wasBotPushedActive && !nowBotPushedActive) ||
            (wasPanelPreviewActive && !nowPanelPreviewActive)
        if (anyOverlayJustExited && activeDock == AppStore.CORE_CHAT_ID) {
            AppStore.bumpEmptyGreetingRefresh()
            rootChatTabView.refreshEmptyGreetingIfShowing(animate = true)
        }
        if (dockChanged) {
            listOf<View>(rootChatTabView, botTabView, panelTabView, dockedChiefChatView, pinnedWorkspaceView)
                .forEach(::resetDockTabViewTransform)
        }
        lastRenderedDockId = activeDock

        if (pushDrawerLayout.isDrawerVisibleOrAnimating || themeChanged) {
            drawerDirtyWhileClosed = false
            sessionDrawerView.refresh()
        } else {
            drawerDirtyWhileClosed = true
        }
        val dockSig = computeDockRenderSig(activeDock, p.isDark)
        if (!hasRenderedMainOnce || themeChanged || dockSig != lastDockRenderSig) {
            lastDockRenderSig = dockSig
            primaryDockView.render()
        }
        syncPrimaryDockFrame()

        when {
            !wasPanelPreviewActive && previewTile != null -> {
                val startP = if (panelPreviewSpring.isRunning) panelPreviewProgress else 0f
                panelPreviewWorkspaceView.isFrozenForExit = false
                panelPreviewWorkspaceView.bind("dock_${previewTile.targetId}", previewTile.targetId, previewTile.title, previewTile)
                panelPreviewWorkspaceView.updateBottomAndImeInsets(navDockBottomPx = lastNavBottom, imeBottomPx = 0)
                applyPanelPreviewProgress(startP)
                animateOrSnapSpring(panelPreviewSpring, startP * 1000f, 1000f) {
                    enablePanelPreviewLayers()
                }
            }
            wasPanelPreviewActive && previewTile != null -> {
                panelPreviewWorkspaceView.isFrozenForExit = false
                panelPreviewWorkspaceView.bind("dock_${previewTile.targetId}", previewTile.targetId, previewTile.title, previewTile)
                if (!panelPreviewSpring.isRunning && predictiveMode != PredictiveMode.PANEL_PREVIEW_EXIT) {
                    applyPanelPreviewProgress(1f)
                }
            }
            wasPanelPreviewActive && !nowPanelPreviewActive -> {
                panelPreviewWorkspaceView.prepareForExit()
                if (PanelNavigationTransitionMath.shouldAnimatePanelPreviewExit(
                        hasRenderedMainOnce = hasRenderedMainOnce,
                        viewportWidthPx = overlayRoot.width,
                        exitWasBack = AppStore.lastPanelPreviewExitWasBack,
                    )
                ) {
                    panelPreviewWorkspaceView.isFrozenForExit = true
                    val wasPredictive = lastCompletedPredictiveMode == PredictiveMode.PANEL_PREVIEW_EXIT
                    val startP = if (wasPredictive || panelPreviewSpring.isRunning) {
                        panelPreviewProgress.coerceIn(0.02f, 1f)
                    } else {
                        1f
                    }
                    applyPanelPreviewProgress(startP)
                    animateOrSnapSpring(panelPreviewSpring, startP * 1000f, 0f) {
                        enablePanelPreviewLayers()
                    }
                } else {
                    panelPreviewSpring.stop()
                    releasePanelPreviewLayers()
                    applyPanelPreviewProgress(0f)
                    if (::panelTabView.isInitialized) panelTabView.clearLatchedSelection()
                }
            }
            else -> {
                if (dockChanged && panelPreviewSpring.isRunning) {
                    panelPreviewSpring.stop()
                }
                if (!panelPreviewSpring.isRunning && predictiveMode != PredictiveMode.PANEL_PREVIEW_EXIT) {
                    releasePanelPreviewLayers()
                    applyPanelPreviewProgress(0f)
                }
            }
        }
        wasPanelPreviewActive = nowPanelPreviewActive

        when {
            !wasPushedActive && nowPushedActive -> {
                val startP = if (outerStackSpring.isRunning) outerStackProgress else 0f
                pushedWorkspaceView.isFrozenForExit = false
                if (AppStore.chatSubPage == ChatSubPage.CHAT) {
                    pushedWorkspaceView.prepareForFreshEntry()
                }
                pushedWorkspaceView.render()
                applyOuterStackProgress(startP)
                animateOrSnapSpring(outerStackSpring, startP * 1000f, 1000f) {
                    enableOuterStackLayers()
                }
            }
            wasPushedActive && nowPushedActive -> {
                pushedWorkspaceView.isFrozenForExit = false
                pushedWorkspaceView.render()
                if (!outerStackSpring.isRunning && predictiveMode != PredictiveMode.OUTER_EXIT) {
                    applyOuterStackProgress(1f)
                }
            }
            wasPushedActive && !nowPushedActive -> {
                if (!AppStore.lastExitWasBack && pushDrawerLayout.isOpen) {
                    pushDrawerLayout.closeDrawer(animate = false)
                }
                if (hasRenderedMainOnce && overlayRoot.width > 0) {
                    pushedWorkspaceView.isFrozenForExit = true
                    val wasPredictive = lastCompletedPredictiveMode == PredictiveMode.OUTER_EXIT
                    val startP = if (wasPredictive || outerStackSpring.isRunning) {
                        outerStackProgress.coerceIn(0.02f, 1f)
                    } else {
                        1f
                    }
                    applyOuterStackProgress(startP)
                    animateOrSnapSpring(outerStackSpring, startP * 1000f, 0f) {
                        enableOuterStackLayers()
                    }
                } else {
                    outerStackSpring.stop()
                    releaseOuterStackLayers()
                    applyOuterStackProgress(0f)
                    if (::panelTabView.isInitialized) panelTabView.clearLatchedSelection()
                    if (::botTabView.isInitialized) botTabView.clearLatchedSelection()
                }
            }
            else -> {
                if (dockChanged && outerStackSpring.isRunning) {
                    outerStackSpring.stop()
                }
                if (!outerStackSpring.isRunning && predictiveMode != PredictiveMode.OUTER_EXIT) {
                    releaseOuterStackLayers()
                    applyOuterStackProgress(0f)
                }
            }
        }
        wasPushedActive = nowPushedActive

        val nowBotProfileFg = nowBotPushedActive && AppStore.isBotProfileForeground
        val curTopEntry = if (nowBotPushedActive) AppStore.topBotNavEntry() else null
        val curStackDepth = if (nowBotPushedActive) AppStore.botNavStackDepth() else 0
        botInnerEdgeShadow.isDark = p.isDark

        if (nowBotPushedActive) {
            if (curTopEntry != prevTopBotNavEntry && !AppStore.lastBotExitWasBack) {
                when (curTopEntry) {
                    is AppStore.BotNavEntry.GroupProfile -> botGroupProfileView.resetToOverview()
                    is AppStore.BotNavEntry.BotProfile, is AppStore.BotNavEntry.Form -> botProfileView.resetToOverview()
                    else -> Unit
                }
            }
            val enteringBotChatFresh = curTopEntry is AppStore.BotNavEntry.Chat && (
                !wasBotPushedActive ||
                    (curTopEntry != prevTopBotNavEntry && !AppStore.lastBotExitWasBack)
                )
            if (enteringBotChatFresh) {
                botChatDetailView.prepareForFreshEntry()
            }
            bindViewForBotNavEntry(curTopEntry)
        }

        when {
            !wasBotPushedActive && nowBotPushedActive -> {
                val startP = if (botOuterSpring.isRunning) botOuterProgress else 0f
                botInnerSpring.stop()
                releaseBotInnerLayers()
                applyBotInnerSettled()
                applyBotOuterProgress(startP)
                animateOrSnapSpring(botOuterSpring, startP * 1000f, 1000f) {
                    enableBotOuterLayers()
                }
            }
            wasBotPushedActive && nowBotPushedActive -> {
                if (!botOuterSpring.isRunning && predictiveMode != PredictiveMode.BOT_OUTER_EXIT) {
                    applyBotOuterProgress(1f)
                }
                val isPush = curStackDepth > prevBotStackDepth && !AppStore.lastBotExitWasBack
                val isPop = curStackDepth < prevBotStackDepth && AppStore.lastBotExitWasBack
                val pushUnderEntry = if (isPush) AppStore.underBotNavEntry() else null
                val underV = if (isPush) viewForBotNavEntry(pushUnderEntry) else if (isPop) viewForBotNavEntry(curTopEntry) else null
                val overV = if (isPush) viewForBotNavEntry(curTopEntry) else if (isPop) viewForBotNavEntry(prevTopBotNavEntry) else null
                when {
                    isPush && underV != null && overV != null && underV !== overV -> {
                        bindViewForBotNavEntry(pushUnderEntry)
                        hideUnusedBotStageViews(underV, overV)
                        botInnerUnderView = underV
                        botInnerOverView = overV
                        botPushedStage.bringChildToFront(underV)
                        botPushedStage.bringChildToFront(botInnerDimScrim)
                        botPushedStage.bringChildToFront(botInnerEdgeShadow)
                        botPushedStage.bringChildToFront(overV)
                        val startD = if (botInnerSpring.isRunning) botInnerDepth else 0f
                        applyBotInnerProgress(startD)
                        animateOrSnapSpring(botInnerSpring, startD * 1000f, 1000f) {
                            enableBotInnerLayers()
                        }
                    }
                    isPop && underV != null && overV != null && underV !== overV -> {
                        if (overV === botChatDetailView) {
                            botChatDetailView.isFrozenForExit = true
                        }
                        hideUnusedBotStageViews(underV, overV)
                        botInnerUnderView = underV
                        botInnerOverView = overV
                        botPushedStage.bringChildToFront(underV)
                        botPushedStage.bringChildToFront(botInnerDimScrim)
                        botPushedStage.bringChildToFront(botInnerEdgeShadow)
                        botPushedStage.bringChildToFront(overV)
                        val startD = if (lastCompletedPredictiveMode == PredictiveMode.BOT_INNER_POP || botInnerSpring.isRunning) {
                            botInnerDepth.coerceIn(0.02f, 1f)
                        } else {
                            1f
                        }
                        applyBotInnerProgress(startD)
                        animateOrSnapSpring(botInnerSpring, startD * 1000f, 0f) {
                            enableBotInnerLayers()
                        }
                    }
                    else -> {
                        if (!botInnerSpring.isRunning && predictiveMode != PredictiveMode.BOT_INNER_POP) {
                            applyBotInnerSettled()
                        }
                    }
                }
            }
            wasBotPushedActive && !nowBotPushedActive -> {
                botChatDetailView.collapseIme()
                botInnerSpring.stop()
                releaseBotInnerLayers()
                botInnerDimScrim.visibility = View.GONE
                botInnerEdgeShadow.visibility = View.GONE
                val exitingView = viewForBotNavEntry(prevTopBotNavEntry)
                listOf<View>(botProfileView, botGroupProfileView, botChatDetailView).forEach { v ->
                    v.translationX = 0f
                    v.visibility = if (v === exitingView) View.VISIBLE else View.INVISIBLE
                }
                if (hasRenderedMainOnce && overlayRoot.width > 0 && AppStore.lastBotExitWasBack) {
                    if (exitingView === botChatDetailView) {
                        botChatDetailView.isFrozenForExit = true
                    }
                    val wasPredictive = lastCompletedPredictiveMode == PredictiveMode.BOT_OUTER_EXIT
                    val startP = if (wasPredictive || botOuterSpring.isRunning) {
                        botOuterProgress.coerceIn(0.02f, 1f)
                    } else {
                        1f
                    }
                    applyBotOuterProgress(startP)
                    animateOrSnapSpring(botOuterSpring, startP * 1000f, 0f) {
                        enableBotOuterLayers()
                    }
                } else {
                    botOuterSpring.stop()
                    releaseBotOuterLayers()
                    applyBotOuterProgress(0f)
                    if (::botTabView.isInitialized) botTabView.clearLatchedSelection()
                }
            }
            else -> {
                if (dockChanged && botOuterSpring.isRunning) {
                    botOuterSpring.stop()
                }
                if (!botOuterSpring.isRunning && predictiveMode != PredictiveMode.BOT_OUTER_EXIT) {
                    releaseBotOuterLayers()
                    applyBotOuterProgress(0f)
                }
            }
        }
        wasBotPushedActive = nowBotPushedActive
        wasBotChatForeground = nowBotChatFg
        wasBotProfileForeground = nowBotProfileFg
        wasDockedChiefActive = nowDockedChiefActive
        prevTopBotNavEntry = curTopEntry
        prevBotStackDepth = curStackDepth
        lastCompletedPredictiveMode = PredictiveMode.NONE
        hasRenderedMainOnce = true

        val activeMP = AppStore.activeMiniProgram
        if (activeMP != null) {
            miniProgramModal.visibility = View.VISIBLE
            miniProgramModal.show(activeMP)
        } else {
            miniProgramModal.dismissAnimated()
        }

        if (::globalSearchOverlayView.isInitialized && globalSearchOverlayView.isOpen) {
            globalSearchOverlayView.refresh()
        }

        syncDrawerSwipeEnabled()
    }

    private fun openGlobalSearch() {
        AnchoredPopover.dismissAll()
        panelTabView.closePluginPullIfOpen()
        botTabView.closePullShelfIfOpen()
        globalSearchOverlayView.setTopSafeInset(lastTopInset)
        globalSearchOverlayView.onImeFrame(lastImeBottom, lastNavBottom)
        globalSearchOverlayView.open()
        syncDrawerSwipeEnabled()
        syncSystemBarAppearance(force = true)
    }

    private fun syncDrawerSwipeEnabled() {
        if (!::pushDrawerLayout.isInitialized) return
        if (::globalSearchOverlayView.isInitialized && globalSearchOverlayView.isOpen) {
            pushDrawerLayout.isSwipeEnabled = false
            return
        }
        val activeDock = AppStore.activeDockId
        val panelPreviewActive = activeDock == AppStore.CORE_PANEL_ID && AppStore.previewFeatureTile != null
        pushDrawerLayout.isSwipeEnabled = BottomDockDrawerPolicy.canSwipeOpenDrawer(
            activeDockId = activeDock,
            isPushedWorkspaceActive = AppStore.isPushedWorkspaceDockActive(),
            isBotPushedActive = AppStore.isBotPushedActive,
            isPanelPreviewActive = panelPreviewActive,
            hasActiveMiniProgram = AppStore.activeMiniProgram != null,
            isBotDarkShelfOpen = ::botTabView.isInitialized && botTabView.isDarkShelfOpen,
            isBotSearchExpanded = ::botTabView.isInitialized && botTabView.isSearchBarExpanded,
            isPanelDarkShelfOpen = ::panelTabView.isInitialized && panelTabView.isDarkShelfOpen,
            isDockedChiefMultiSelectActive = ::dockedChiefChatView.isInitialized && dockedChiefChatView.isMultiSelectActive,
        )
    }

    private fun viewForBotNavEntry(entry: AppStore.BotNavEntry?): View? = when (entry) {
        is AppStore.BotNavEntry.Chat -> botChatDetailView
        is AppStore.BotNavEntry.GroupProfile -> botGroupProfileView
        is AppStore.BotNavEntry.BotProfile, is AppStore.BotNavEntry.Form -> botProfileView
        null -> null
    }

    private fun foregroundBotProfileView(): BotProfileView? = when (AppStore.topBotNavEntry()) {
        is AppStore.BotNavEntry.GroupProfile -> botGroupProfileView
        is AppStore.BotNavEntry.BotProfile, is AppStore.BotNavEntry.Form -> botProfileView
        else -> null
    }

    private fun bindViewForBotNavEntry(entry: AppStore.BotNavEntry?) {
        when (entry) {
            is AppStore.BotNavEntry.Chat -> {
                botChatDetailView.isFrozenForExit = false
                botChatDetailView.onImeFrame(lastImeBottom, lastNavBottom, animUpperImeBottom, lastImeFraction, isImeAnimating)
                botChatDetailView.bindConversation(entry.conversationId)
            }
            is AppStore.BotNavEntry.GroupProfile -> botGroupProfileView.bindGroup(entry.conversationId)
            is AppStore.BotNavEntry.BotProfile -> botProfileView.bind(entry.botId)
            is AppStore.BotNavEntry.Form -> when (entry.form) {
                BotOverlayForm.CREATE_BOT -> botProfileView.bindCreateBot()
                BotOverlayForm.CREATE_GROUP -> botProfileView.bindCreateGroup()
            }
            null -> Unit
        }
    }

    private fun launchComposerMedia(
        action: ComposerMediaAction,
        onPicked: (List<ComposerAttachment>) -> Unit,
    ) {
        pendingMediaCallback = onPicked
        try {
            when (action) {
                ComposerMediaAction.PICK_IMAGE -> pickImagesLauncher.launch("image/*")
                ComposerMediaAction.PICK_FILE -> pickFilesLauncher.launch(arrayOf("*/*"))
                ComposerMediaAction.PICK_VIDEO -> pickVideosLauncher.launch("video/*")
                ComposerMediaAction.TAKE_PHOTO -> {
                    val dir = File(filesDir, "attachments").apply { mkdirs() }
                    val photoFile = File(dir, "cam_${System.currentTimeMillis()}.jpg")
                    pendingCameraPhotoFile = photoFile
                    val contentUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", photoFile)
                    takePhotoLauncher.launch(contentUri)
                }
            }
        } catch (_: ActivityNotFoundException) {
            pendingMediaCallback = null
            MiloToast.show(this, L("当前设备未安装可用的系统应用", "No compatible system app installed"))
            onPicked(emptyList())
        } catch (_: SecurityException) {
            pendingMediaCallback = null
            MiloToast.show(this, L("无法调起系统相机或选择器", "Unable to open camera or file picker"))
            onPicked(emptyList())
        }
    }

    private fun queryDisplayName(uri: Uri, fallback: String): String {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val col = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (col >= 0 && cursor.moveToFirst()) {
                    cursor.getString(col)?.takeIf { it.isNotBlank() }
                } else {
                    null
                }
            } ?: fallback
        } catch (_: Throwable) {
            fallback
        }
    }

    private fun syncSystemDarkFromConfiguration(config: Configuration) {
        AppStore.syncSystemDarkMode(AppStore.isNightModeConfig(config.uiMode))
        val sysLocale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !config.locales.isEmpty) {
            config.locales.get(0)
        } else {
            Locale.getDefault()
        }
        AppStore.syncSystemLanguage(sysLocale)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        syncSystemDarkFromConfiguration(newConfig)
    }

    override fun onStart() {
        super.onStart()
        syncSystemDarkFromConfiguration(resources.configuration)
        com.nexusai.app.state.AppStore.setAppForeground(true)
        if (wasStoppedInBackground) {
            wasStoppedInBackground = false
            AppStore.bumpEmptyGreetingRefresh()
            if (::rootChatTabView.isInitialized) {
                rootChatTabView.refreshEmptyGreetingIfShowing(animate = false)
            }
            if (::pushedWorkspaceView.isInitialized) {
                pushedWorkspaceView.refreshEmptyGreetingIfShowing(animate = false)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        syncSystemDarkFromConfiguration(resources.configuration)
        AppStore.markActiveForegroundTargetsReadIfNeeded()
        if (::overlayRoot.isInitialized) {
            DisplayRefreshRateHelper.applyPeakRefreshRate(this, overlayRoot)
        }
        HostSwitchProgressOverlay.update(this, AppStore.hostSwitchProgress)
        if (::overlayRoot.isInitialized && !isImeAnimating && !inImePrepare && activeImeAnimations.isEmpty()) {
            overlayRoot.removeCallbacks(imePostSettleReconcile)
            overlayRoot.post(imePostSettleReconcile)
        }
    }

    override fun onStop() {
        wasStoppedInBackground = true
        com.nexusai.app.state.AppStore.setAppForeground(false)
        com.nexusai.app.state.AppStore.flushPendingStreamingPersistence()
        com.nexusai.app.state.ChatPersistence.flushNow()
        com.nexusai.app.state.BotPersistence.flushNow()
        super.onStop()
    }

    override fun onDestroy() {
        ManagedDialogRegistry.dismissAllForActivity(this)
        AnchoredPopover.dismissAllImmediate()
        MonochromeDialog.dismissAllImmediate()
        HostSwitchProgressOverlay.dismissImmediately()
        MiloToast.dismissImmediately()
        if (::overlayRoot.isInitialized) {
            overlayRoot.removeCallbacks(imePrepareWatchdog)
            overlayRoot.removeCallbacks(imePostSettleReconcile)
        }
        activeImeAnimations.clear()
        inImePrepare = false
        isImeAnimating = false
        panelPreviewSpring.stop()
        releasePanelPreviewLayers()
        outerStackSpring.stop()
        releaseOuterStackLayers()
        botOuterSpring.stop()
        releaseBotOuterLayers()
        botInnerSpring.stop()
        releaseBotInnerLayers()
        if (::rootChatTabView.isInitialized) {
            listOf<View>(rootChatTabView, botTabView, panelTabView, dockedChiefChatView, pinnedWorkspaceView)
                .forEach(::resetDockTabViewTransform)
        }
        unsubscribeStore?.invoke()
        mediaCopyExecutor.shutdownNow()
        if (!com.nexusai.app.state.AppStore.keepBackgroundStreamAlive) {
            com.nexusai.app.runtime.MiloRemoteClient.disconnect()
        }
        super.onDestroy()
    }
}
