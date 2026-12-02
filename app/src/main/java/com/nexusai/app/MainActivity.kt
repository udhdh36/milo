package com.nexusai.app

import android.Manifest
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
import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.BotOverlayForm
import com.nexusai.app.model.BotSubTab
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.model.ComposerMediaAction
import com.nexusai.app.model.PinnableKind
import com.nexusai.app.runtime.MiloOfferCodec
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.bot.BotChatDetailView
import com.nexusai.app.ui.bot.BotProfileView
import com.nexusai.app.ui.bot.BotTabView
import com.nexusai.app.ui.chat.BottomFadeScrimView
import com.nexusai.app.ui.chat.LeftEdgeShadowView
import com.nexusai.app.ui.chat.SessionDrawerView
import com.nexusai.app.ui.chat.SessionTabView
import com.nexusai.app.ui.components.AnchoredPopover
import com.nexusai.app.ui.components.FullScreenPushDrawerLayout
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

class MainActivity : AppCompatActivity() {

    private enum class PredictiveMode { NONE, INNER_WORKSPACE, OUTER_EXIT, BOT_INNER_POP, BOT_OUTER_EXIT, BOT_PROFILE_SECTION_POP, DRAWER_CLOSE }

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
    private lateinit var pinnedWorkspaceView: PinnedFeatureWorkspaceView
    private lateinit var dockBottomScrimView: BottomFadeScrimView
    private lateinit var primaryDockView: PrimaryBottomDockView

    private lateinit var botPushedStage: FrameLayout
    private lateinit var botProfileView: BotProfileView
    private lateinit var botGroupProfileView: BotProfileView
    private lateinit var botInnerDimScrim: View
    private lateinit var botInnerEdgeShadow: LeftEdgeShadowView
    private lateinit var botChatDetailView: BotChatDetailView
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
    private var animUpperImeBottom = 0

    private var hasRenderedMainOnce = false
    private var lastRenderedIsDark: Boolean? = null
    private var lastWindowBgColor: Int? = null
    private var lastAppliedLightStatusBars: Boolean? = null
    private var lastAppliedLightNavBars: Boolean? = null
    private var drawerDirtyWhileClosed = false
    private var lastDockRenderSig = 0
    private var wasPushedActive = false
    private var outerStackProgress = 0f
    private var outerLayersActive = false
    private var predictiveMode = PredictiveMode.NONE
    private var lastCompletedPredictiveMode = PredictiveMode.NONE

    private val outerStackSpring = ChoreographerSpringAnimator(
        stiffness = 460f,
        dampingRatio = 0.98f,
        onUpdate = { pos -> applyOuterStackProgress((pos / 1000f).coerceIn(0f, 1f)) },
        onSettle = {
            releaseOuterStackLayers()
            val snapped = if (outerStackProgress >= 0.5f) 1f else 0f
            applyOuterStackProgress(snapped)
        },
    )

    // Bot 120Hz C++20 multi-level parallax stack state
    private var wasBotPushedActive = false
    private var wasBotChatForeground = false
    private var wasBotProfileForeground = false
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
            val snapped = if (botOuterProgress >= 0.5f) 1f else 0f
            applyBotOuterProgress(snapped)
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
                AnchoredPopover.dismissAll()
                if (AppStore.activeMiniProgram != null) {
                    miniProgramModal.resetClosedState()
                    AppStore.closeMiniProgram()
                }
                if (pushDrawerLayout.isOpen) {
                    pushDrawerLayout.closeDrawer(animate = true)
                }
                botTabView.closePullShelfIfOpen()
                panelTabView.closePluginPullIfOpen()
                AppStore.selectDockItem(item.id)
            },
            onPinnedItemLongPress = { item ->
                if (AppStore.unpinDockItem(item.id)) {
                    MiloToast.show(this, "已从底栏移除「${item.title}」")
                }
            },
        )

        dragController = TiboDragController(
            overlayRoot = overlayRoot,
            dockView = primaryDockView,
            onPinnedSuccess = { tile, slot ->
                MiloToast.show(this, "已将「${tile.title}」固定到底栏第 ${slot + 1} 格")
            },
            onDockFull = {
                MiloToast.show(this, "底栏最多固定 ${AppStore.MAX_DOCK_ITEMS} 项，可长按已固定项移除")
            },
        )

        sessionDrawerView = SessionDrawerView(
            context = this,
            onSessionPicked = { session ->
                AppStore.selectSession(session.id)
            },
            onCloseRequested = {
                pushDrawerLayout.closeDrawer(animate = true)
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
                }
            }
            tabsView.onDarkShelfVisibilityChanged = { syncSystemBarAppearance(force = true) }
        }
        panelTabView = PanelTabView(
            context = this,
            onStartTileDrag = { tile, view, rawX, rawY ->
                dragController.startDrag(tile, view, rawX, rawY)
            },
            onTileClick = { tile ->
                when {
                    tile.kind == PinnableKind.PROJECT -> {
                        AppStore.openProjectOverview(tile.targetId, fromProjectsHub = false)
                    }
                    tile.targetId == "feat_chief" -> {
                        if (!AppStore.openChiefConversation(preserveActiveDock = true)) {
                            MiloToast.show(this, "未找到幕僚长会话，请先在 Bot 页面创建")
                        }
                    }
                    AppStore.isTilePinned(tile) -> {
                        AppStore.selectDockItem("dock_${tile.targetId}")
                    }
                    else -> {
                        AppStore.openPanelFeaturePreview(tile)
                    }
                }
            },
        ).also { panel ->
            panel.onDarkShelfVisibilityChanged = { syncSystemBarAppearance(force = true) }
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
            onBackFromPreview = {
                AppStore.closePanelFeaturePreview()
            },
            onPinFromPreview = { tile ->
                val pinned = AppStore.pinTileToDock(tile, AppStore.dockItems.size)
                if (pinned) {
                    MiloToast.show(this, "已固定「${tile.title}」到底栏")
                    AppStore.selectDockItem("dock_${tile.targetId}")
                } else {
                    MiloToast.show(this, "底栏已满（最多 ${AppStore.MAX_DOCK_ITEMS} 项），可长按已固定项移除")
                }
            },
        )

        screenHost.addView(rootChatTabView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        screenHost.addView(botTabView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        screenHost.addView(panelTabView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        screenHost.addView(pinnedWorkspaceView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        dockBottomScrimView = BottomFadeScrimView(this).apply {
            isClickable = false
            isFocusable = false
            featherHeightDp = 34f
            maxAlpha = 0.92f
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
            drawerDirtyWhileClosed = false
            sessionDrawerView.refresh()
        }
        pushDrawerLayout.onOpenStateChanged = { open ->
            if (!open) {
                sessionDrawerView.exitSearchMode()
            }
            syncPrimaryDockFrame()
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
        overlayRoot.addView(outerStackDimScrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        overlayRoot.addView(outerStackEdgeShadow, FrameLayout.LayoutParams(overlayRoot.dp(16f), FrameLayout.LayoutParams.MATCH_PARENT))
        overlayRoot.addView(pushedWorkspaceView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        overlayRoot.addView(botPushedStage, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        overlayRoot.addView(miniProgramModal, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        setContentView(overlayRoot)
        DisplayRefreshRateHelper.applyPeakRefreshRate(this, overlayRoot)

        // Keep pushDrawerLayout edge-to-edge behind status bar while safely insetting contents
        ViewCompat.setOnApplyWindowInsetsListener(overlayRoot) { view, windowInsets ->
            val topAndSide = windowInsets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())
            val navBottom = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val imeBottom = windowInsets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            lastTopInset = topAndSide.top
            lastNavBottom = navBottom

            view.setPadding(topAndSide.left, 0, topAndSide.right, 0)
            rootChatTabView.setTopSafeInset(topAndSide.top)
            pushedWorkspaceView.setTopSafeInset(topAndSide.top)
            botTabView.setTopSafeInset(topAndSide.top)
            panelTabView.setTopSafeInset(topAndSide.top)
            pinnedWorkspaceView.setTopSafeInset(topAndSide.top)
            botProfileView.setTopSafeInset(topAndSide.top)
            botGroupProfileView.setTopSafeInset(topAndSide.top)
            botChatDetailView.setTopSafeInset(topAndSide.top)
            sessionDrawerView.setSystemInsets(topAndSide.top, maxOf(navBottom, imeBottom))

            if (!isImeAnimating) {
                val imeOpen = imeBottom > navBottom + view.dp(60f)
                val settledUpper = if (imeOpen) imeBottom else animUpperImeBottom
                val settledFraction = if (imeOpen) 1f else 0f
                applyBottomAndImeFrame(imeBottom, navBottom, settledUpper, settledFraction)
                dispatchImeSettledToActiveHost(imeOpen)
            }
            WindowInsetsCompat.CONSUMED
        }

        ViewCompat.setWindowInsetsAnimationCallback(
            overlayRoot,
            object : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_STOP) {
                override fun onPrepare(animation: WindowInsetsAnimationCompat) {
                    if ((animation.typeMask and WindowInsetsCompat.Type.ime()) != 0) {
                        isImeAnimating = true
                    }
                }

                override fun onStart(
                    animation: WindowInsetsAnimationCompat,
                    bounds: WindowInsetsAnimationCompat.BoundsCompat,
                ): WindowInsetsAnimationCompat.BoundsCompat {
                    if ((animation.typeMask and WindowInsetsCompat.Type.ime()) != 0) {
                        animUpperImeBottom = bounds.upperBound.bottom
                            .coerceAtLeast(lastNavBottom + overlayRoot.dp(220f))
                    }
                    return bounds
                }

                override fun onProgress(
                    insets: WindowInsetsCompat,
                    runningAnimations: MutableList<WindowInsetsAnimationCompat>,
                ): WindowInsetsCompat {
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
                        isImeAnimating = false
                        val rootInsets = ViewCompat.getRootWindowInsets(overlayRoot)
                        val finalNav = rootInsets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: lastNavBottom
                        val rawIme = rootInsets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: lastImeBottom
                        val finalIme = when {
                            rawIme == 0 &&
                                animUpperImeBottom > finalNav + overlayRoot.dp(60f) &&
                                lastImeBottom >= animUpperImeBottom - overlayRoot.dp(24f) -> lastImeBottom
                            rawIme > finalNav + overlayRoot.dp(60f) &&
                                lastImeBottom <= finalNav + overlayRoot.dp(16f) -> 0
                            else -> rawIme
                        }
                        lastNavBottom = finalNav
                        val imeOpen = finalIme > finalNav + overlayRoot.dp(60f)
                        val upper = if (imeOpen) finalIme else animUpperImeBottom
                        val fraction = if (imeOpen) 1f else 0f
                        applyBottomAndImeFrame(finalIme, finalNav, upper, fraction)
                        dispatchImeSettledToActiveHost(imeOpen)
                    }
                }
            },
        )

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackStarted(backEvent: BackEventCompat) {
                    predictiveMode = PredictiveMode.NONE
                    if (AnchoredPopover.isAnyOpen() || AppStore.activeMiniProgram != null) {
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
                            predictiveMode = PredictiveMode.BOT_OUTER_EXIT
                            botOuterSpring.stop()
                            enableBotOuterLayers()
                            botChatDetailView.isFrozenForExit = true
                        } else if (AppStore.canPopInnerBotStack()) {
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
                                enableOuterStackLayers()
                                pushedWorkspaceView.isFrozenForExit = true
                            } else if (AppStore.canPopWithinChatTab()) {
                                predictiveMode = PredictiveMode.INNER_WORKSPACE
                                pushedWorkspaceView.onPredictiveBackStarted()
                            }
                        }
                    } else if (AppStore.activeDockId == AppStore.CORE_CHAT_ID &&
                        pushDrawerLayout.isOpen &&
                        !sessionDrawerView.isSearchModeActive
                    ) {
                        predictiveMode = PredictiveMode.DRAWER_CLOSE
                        pushDrawerLayout.onPredictiveBackStarted()
                    }
                }

                override fun handleOnBackProgressed(backEvent: BackEventCompat) {
                    when (predictiveMode) {
                        PredictiveMode.INNER_WORKSPACE -> pushedWorkspaceView.onPredictiveBackProgressed(backEvent.progress)
                        PredictiveMode.OUTER_EXIT -> {
                            val targetP = (1f - backEvent.progress * 0.88f).coerceIn(0.05f, 1f)
                            applyOuterStackProgress(targetP)
                        }
                        PredictiveMode.BOT_INNER_POP -> {
                            val targetD = (1f - backEvent.progress * 0.88f).coerceIn(0.05f, 1f)
                            applyBotInnerProgress(targetD)
                        }
                        PredictiveMode.BOT_OUTER_EXIT -> {
                            val targetP = (1f - backEvent.progress * 0.88f).coerceIn(0.05f, 1f)
                            applyBotOuterProgress(targetP)
                        }
                        PredictiveMode.BOT_PROFILE_SECTION_POP -> (predictiveProfileView ?: foregroundBotProfileView())?.onPredictiveBackProgressed(backEvent.progress)
                        PredictiveMode.DRAWER_CLOSE -> pushDrawerLayout.onPredictiveBackProgressed(backEvent.progress)
                        PredictiveMode.NONE -> Unit
                    }
                }

                override fun handleOnBackCancelled() {
                    val mode = predictiveMode
                    val profV = predictiveProfileView
                    predictiveMode = PredictiveMode.NONE
                    predictiveProfileView = null
                    when (mode) {
                        PredictiveMode.INNER_WORKSPACE -> pushedWorkspaceView.onPredictiveBackCancelled()
                        PredictiveMode.OUTER_EXIT -> {
                            pushedWorkspaceView.isFrozenForExit = false
                            enableOuterStackLayers()
                            outerStackSpring.animateTo(outerStackProgress * 1000f, 1000f)
                        }
                        PredictiveMode.BOT_INNER_POP -> {
                            botChatDetailView.isFrozenForExit = false
                            enableBotInnerLayers()
                            botInnerSpring.animateTo(botInnerDepth * 1000f, 1000f)
                        }
                        PredictiveMode.BOT_OUTER_EXIT -> {
                            botChatDetailView.isFrozenForExit = false
                            enableBotOuterLayers()
                            botOuterSpring.animateTo(botOuterProgress * 1000f, 1000f)
                        }
                        PredictiveMode.BOT_PROFILE_SECTION_POP -> (profV ?: foregroundBotProfileView())?.onPredictiveBackCancelled()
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
                            miniProgramModal.resetClosedState()
                            AppStore.closeMiniProgram()
                        }
                        AppStore.isBotProfileForeground &&
                            (profV ?: foregroundBotProfileView())?.popSubSectionIfNeeded() == true -> Unit
                        AppStore.isBotChatForeground &&
                            botChatDetailView.exitMultiSelectIfActive() -> Unit
                        AppStore.isBotPushedActive -> {
                            AppStore.navigateBackInBotStack()
                        }
                        AppStore.isPushedWorkspaceDockActive() &&
                            mode == PredictiveMode.NONE && pushedWorkspaceView.collapseComposerIfExpanded() -> Unit
                        AppStore.isPushedWorkspaceDockActive() &&
                            AppStore.navigateBackWithinChatTab() -> Unit
                        AppStore.activeDockId == AppStore.CORE_CHAT_ID && pushDrawerLayout.isOpen &&
                            mode == PredictiveMode.NONE && sessionDrawerView.exitSearchMode() -> Unit
                        AppStore.activeDockId == AppStore.CORE_CHAT_ID && pushDrawerLayout.isOpen ->
                            pushDrawerLayout.closeDrawer(true)
                        mode == PredictiveMode.NONE && AppStore.activeDockId == AppStore.CORE_CHAT_ID &&
                            rootChatTabView.collapseComposerIfExpanded() -> Unit
                        AppStore.activeDockId == AppStore.CORE_BOT_ID && botTabView.closePullShelfIfOpen() -> Unit
                        AppStore.activeDockId == AppStore.CORE_PANEL_ID && AppStore.previewFeatureTile != null &&
                            pinnedWorkspaceView.dismissEmbeddedSearchIfNeeded() -> Unit
                        AppStore.activeDockId == AppStore.CORE_PANEL_ID && AppStore.closePanelFeaturePreview() -> Unit
                        AppStore.activeDockId == AppStore.CORE_PANEL_ID && panelTabView.closePluginPullIfOpen() -> Unit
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
        handlePairingDeepLinkIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePairingDeepLinkIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::overlayRoot.isInitialized) {
            DisplayRefreshRateHelper.applyPeakRefreshRate(this, overlayRoot)
        }
    }

    private fun handlePairingDeepLinkIntent(intent: Intent?) {
        val raw = intent?.dataString?.trim().orEmpty()
        if (raw.isEmpty() || !MiloOfferCodec.isOfferInput(raw)) return
        // Consume once so config changes or Recents restoration never re-trigger stale pairing offers.
        intent?.data = null
        this.intent?.data = null
        val offer = MiloOfferCodec.parsePairingOffer(raw, rejectExpired = false)
        if (offer == null) {
            MiloToast.show(this, "无效的 Milo 配对链接")
            return
        }
        if (offer.isExpired) {
            MiloToast.show(this, "连接链接已过期，请在电脑上刷新后重试")
            return
        }
        MonochromeDialog.showConfirmPairOffer(
            context = this,
            hostName = offer.name,
        ) {
            MiloToast.show(this, "正在连接「${offer.name}」…")
            AppStore.pairAndConnectOfferUri(
                offerUri = raw,
                onPendingApproval = { host ->
                    MiloToast.show(this, "请在电脑「${host.ifBlank { offer.name }}」上点「允许」")
                },
            ) { res ->
                val msg = when {
                    res.ok -> "已连接「${res.hostName}」"
                    res.pendingApproval -> res.error.ifBlank { "请在电脑上点「允许」" }
                    else -> res.error.ifBlank { "连接失败，请重试" }
                }
                MiloToast.show(this, msg)
            }
        }
    }

    private fun enableOuterStackLayers() {
        if (!outerLayersActive) {
            outerLayersActive = true
            pushDrawerLayout.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            pushedWorkspaceView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
    }

    private fun releaseOuterStackLayers() {
        if (outerLayersActive) {
            outerLayersActive = false
            pushDrawerLayout.setLayerType(View.LAYER_TYPE_NONE, null)
            pushedWorkspaceView.setLayerType(View.LAYER_TYPE_NONE, null)
        }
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
        if (active) {
            val settledFull = p >= 0.995f && !outerStackSpring.isRunning && predictiveMode != PredictiveMode.OUTER_EXIT
            val effP = if (settledFull) 1f else p
            val packed = NativePhysicsEngine.computeParallaxStackPacked(effP, w, AppStore.palette.isDark)
            val overTx = if (settledFull) 0f else NativePhysicsEngine.unpackParallaxOverTx(packed)
            val underTx = NativePhysicsEngine.unpackParallaxUnderTx(packed, w)
            val scrimAlpha = NativePhysicsEngine.unpackParallaxScrimAlpha(packed)
            val shadowAlpha = NativePhysicsEngine.unpackParallaxShadowAlpha(packed)
            pushDrawerLayout.translationX = underTx
            outerStackDimScrim.visibility = View.VISIBLE
            outerStackDimScrim.alpha = scrimAlpha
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
            val botActive = AppStore.isBotPushedActive ||
                predictiveMode == PredictiveMode.BOT_OUTER_EXIT ||
                botOuterSpring.isRunning ||
                botOuterProgress > 0.001f
            if (!botActive) {
                pushDrawerLayout.translationX = 0f
                outerStackDimScrim.visibility = View.GONE
                outerStackDimScrim.alpha = 0f
                outerStackEdgeShadow.visibility = View.GONE
            }
            pushedWorkspaceView.isFrozenForExit = false
            pushedWorkspaceView.visibility = View.INVISIBLE
            pushedWorkspaceView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            pushedWorkspaceView.translationX = w
        }
    }

    private fun enableBotOuterLayers() {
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
            if (settledFull || overTx <= 0.5f) {
                outerStackEdgeShadow.visibility = View.GONE
            } else {
                outerStackEdgeShadow.visibility = View.VISIBLE
                outerStackEdgeShadow.translationX = overTx - overlayRoot.dpF(16f)
                outerStackEdgeShadow.alpha = shadowAlpha
            }
        } else {
            val chatActive = AppStore.isPushedWorkspaceDockActive() ||
                predictiveMode == PredictiveMode.OUTER_EXIT ||
                outerStackSpring.isRunning ||
                outerStackProgress > 0.001f
            if (!chatActive) {
                pushDrawerLayout.translationX = 0f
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
        primaryDockView.alpha = 1f - dockFade
        primaryDockView.translationY = -lastNavBottom.toFloat() + overlayRoot.dpF(24f) * dockFade
        primaryDockView.visibility = if (dockFade >= 0.99f) View.INVISIBLE else View.VISIBLE

        val showDockScrim = AppStore.activeDockId != AppStore.CORE_CHAT_ID
        dockBottomScrimView.visibility = if (showDockScrim) View.VISIBLE else View.GONE
        val h = mainScaffold.height
        if (showDockScrim && h > 0) {
            val dockH = primaryDockView.height.takeIf { it > 0 } ?: overlayRoot.dp(56f)
            val dockAnchor = h + primaryDockView.translationY - dockH + overlayRoot.dpF(18f)
            val navAnchor = h - lastNavBottom + overlayRoot.dpF(4f)
            dockBottomScrimView.featherHeightDp = 24f + 12f * (1f - dockFade)
            dockBottomScrimView.updateAnchorTop(dockAnchor + (navAnchor - dockAnchor) * dockFade)
        }
    }

    private fun dispatchImeSettledToActiveHost(imeOpen: Boolean) {
        val miniProgramOpen = miniProgramModal.visibility == View.VISIBLE
        val pushed = AppStore.isPushedWorkspaceDockActive()
        val rootChatActive = AppStore.activeDockId == AppStore.CORE_CHAT_ID &&
            !pushed && !pushDrawerLayout.isOpen && !AppStore.isBotChatForeground && !miniProgramOpen
        if (AppStore.isBotChatForeground && !miniProgramOpen) {
            rootChatTabView.onImeAnimationSettled(false)
            pushedWorkspaceView.onImeAnimationSettled(false)
            botChatDetailView.onImeAnimationSettled(imeOpen)
        } else if (pushed && !miniProgramOpen) {
            rootChatTabView.onImeAnimationSettled(false)
            pushedWorkspaceView.onImeAnimationSettled(imeOpen)
            botChatDetailView.onImeAnimationSettled(false)
        } else if (rootChatActive) {
            pushedWorkspaceView.onImeAnimationSettled(false)
            rootChatTabView.onImeAnimationSettled(imeOpen)
            botChatDetailView.onImeAnimationSettled(false)
        } else {
            pushedWorkspaceView.onImeAnimationSettled(false)
            rootChatTabView.onImeAnimationSettled(false)
            botChatDetailView.onImeAnimationSettled(false)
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
        lastImeBottom = imeBottom
        lastNavBottom = navBottom
        lastImeFraction = imeFraction
        syncPrimaryDockFrame()

        sessionDrawerView.setSystemInsets(lastTopInset, maxOf(navBottom, imeBottom))

        val rootChatActive = AppStore.activeDockId == AppStore.CORE_CHAT_ID &&
            !pushed && !pushDrawerLayout.isOpen && !AppStore.isBotChatForeground && !miniProgramOpen
        if (AppStore.isBotChatForeground && !miniProgramOpen) {
            rootChatTabView.onImeFrame(0, navBottom, 0, 0f, false)
            pushedWorkspaceView.onImeFrame(0, navBottom, 0, 0f, false)
            botChatDetailView.onImeFrame(imeBottom, navBottom, upperImeBottom, imeFraction, isImeAnimating)
        } else if (pushed && !miniProgramOpen) {
            rootChatTabView.onImeFrame(0, navBottom, 0, 0f, false)
            pushedWorkspaceView.onImeFrame(imeBottom, navBottom, upperImeBottom, imeFraction, isImeAnimating)
            botChatDetailView.onImeFrame(0, navBottom, 0, 0f, false)
        } else if (rootChatActive) {
            pushedWorkspaceView.onImeFrame(0, navBottom, 0, 0f, false)
            rootChatTabView.onImeFrame(imeBottom, navBottom, upperImeBottom, imeFraction, isImeAnimating)
            botChatDetailView.onImeFrame(0, navBottom, 0, 0f, false)
        } else {
            pushedWorkspaceView.onImeFrame(0, navBottom, 0, 0f, false)
            rootChatTabView.onImeFrame(0, navBottom, 0, 0f, false)
            botChatDetailView.onImeFrame(0, navBottom, 0, 0f, false)
        }

        val profileBottomPad = maxOf(navBottom, if (AppStore.isBotProfileForeground && !miniProgramOpen) imeBottom else 0)
        botProfileView.updateBottomPadding(profileBottomPad)
        botGroupProfileView.updateBottomPadding(profileBottomPad)

        val baseNonChatPad = navBottom + overlayRoot.dp(70f)
        val botPad = if (AppStore.activeDockId == AppStore.CORE_BOT_ID &&
            !AppStore.isBotChatForeground &&
            !AppStore.isBotProfileForeground &&
            !miniProgramOpen
        ) {
            maxOf(baseNonChatPad, imeBottom)
        } else {
            baseNonChatPad
        }
        val pinnedActive = (AppStore.dockItems.firstOrNull { it.id == AppStore.activeDockId }?.isCore == false) ||
            (AppStore.activeDockId == AppStore.CORE_PANEL_ID && AppStore.previewFeatureTile != null)
        botTabView.updateBottomSafeInset(botPad)
        panelTabView.updateBottomSafeInset(baseNonChatPad)
        pinnedWorkspaceView.updateBottomAndImeInsets(
            navDockBottomPx = baseNonChatPad,
            imeBottomPx = if (pinnedActive && !miniProgramOpen && !pushed && !AppStore.isBotPushedActive) imeBottom else 0,
        )

        miniProgramModal.updateSystemInsets(lastTopInset, maxOf(imeBottom, navBottom))
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (dragController.isDragging) {
            return dragController.handleDispatchTouch(ev)
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun computeDockRenderSig(activeDock: String, isDark: Boolean): Int {
        var hash = 31 * activeDock.hashCode() + if (isDark) 1 else 0
        hash = 31 * hash + AppStore.chiefUnreadCount()
        hash = 31 * hash + AppStore.chiefRunState().ordinal
        for (item in AppStore.dockItems) {
            hash = 31 * hash + item.id.hashCode()
            hash = 31 * hash + item.badgeCount
            hash = 31 * hash + item.title.hashCode()
        }
        return hash
    }

    private fun syncSystemBarAppearance(force: Boolean = false) {
        val p = AppStore.palette
        val activeDock = AppStore.activeDockId
        val darkShelfOverStatusBar = when (activeDock) {
            AppStore.CORE_PANEL_ID -> ::panelTabView.isInitialized && AppStore.previewFeatureTile == null && !AppStore.isBotPushedActive && panelTabView.isDarkShelfOpen
            AppStore.CORE_BOT_ID -> ::botTabView.isInitialized && !AppStore.isBotPushedActive && botTabView.isDarkShelfOpen
            else -> false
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
        val p = AppStore.palette
        val themeChanged = lastRenderedIsDark != p.isDark
        val activeDock = AppStore.activeDockId
        val activeDockItem = AppStore.dockItems.firstOrNull { it.id == activeDock }
        val previewTile = if (activeDock == AppStore.CORE_PANEL_ID) AppStore.previewFeatureTile else null
        syncSystemBarAppearance(force = themeChanged)
        HostSwitchProgressOverlay.update(this, AppStore.hostSwitchProgress)

        val nowPushedActive = AppStore.isPushedWorkspaceDockActive()
        val nowBotPushedActive = AppStore.isBotPushedActive
        val nowBotChatFg = nowBotPushedActive && AppStore.isBotChatForeground
        val customDockItem = activeDockItem?.takeIf { !it.isCore }
        val showPinnedWorkspace = customDockItem != null || previewTile != null

        if (AppStore.isDispatchingStreamingTick &&
            !themeChanged &&
            hasRenderedMainOnce &&
            nowPushedActive == wasPushedActive &&
            nowBotPushedActive == wasBotPushedActive &&
            nowBotChatFg == wasBotChatForeground
        ) {
            when {
                nowBotChatFg -> {
                    val entry = AppStore.topBotNavEntry()
                    if (entry is AppStore.BotNavEntry.Chat) {
                        botChatDetailView.bindConversation(entry.conversationId)
                    }
                }
                nowPushedActive -> pushedWorkspaceView.render()
                activeDock == AppStore.CORE_CHAT_ID -> rootChatTabView.render()
                activeDock == AppStore.CORE_BOT_ID -> botTabView.render()
                activeDock == AppStore.CORE_PANEL_ID && previewTile == null -> panelTabView.render()
                previewTile != null ->
                    pinnedWorkspaceView.bind("dock_${previewTile.targetId}", previewTile.targetId, previewTile.title, previewTile)
                customDockItem != null ->
                    pinnedWorkspaceView.bind(customDockItem.id, customDockItem.targetId, customDockItem.title)
            }
            val dockSig = computeDockRenderSig(activeDock, p.isDark)
            if (dockSig != lastDockRenderSig) {
                lastDockRenderSig = dockSig
                primaryDockView.render()
            }
            if (pushDrawerLayout.isOpen) {
                drawerDirtyWhileClosed = false
                sessionDrawerView.refresh()
            } else {
                drawerDirtyWhileClosed = true
            }
            return
        }

        lastRenderedIsDark = p.isDark
        val activeWorkspaceTargetId = previewTile?.targetId ?: customDockItem?.targetId
        val pageBg = when {
            activeDock == AppStore.CORE_CHAT_ID -> p.bgChat
            activeDock == AppStore.CORE_BOT_ID && AppStore.activeBotSubTab == BotSubTab.MESSAGES -> p.bgSurface
            activeWorkspaceTargetId == "feat_projects" || activeWorkspaceTargetId == "feat_scheduled_tasks" -> p.bgChat
            else -> p.bgPrimary
        }
        if (lastWindowBgColor != pageBg) {
            lastWindowBgColor = pageBg
            window.setBackgroundDrawable(ColorDrawable(pageBg))
        }
        overlayRoot.setBackgroundColor(pageBg)
        mainScaffold.setBackgroundColor(pageBg)
        dockBottomScrimView.baseColor = pageBg
        syncPrimaryDockFrame()
        pushedWorkspaceView.setBackgroundColor(p.bgChat)
        outerStackEdgeShadow.isDark = p.isDark
        pushDrawerLayout.applyTheme()

        rootChatTabView.visibility = if (activeDock == AppStore.CORE_CHAT_ID) View.VISIBLE else View.GONE
        botTabView.visibility = if (activeDock == AppStore.CORE_BOT_ID) View.VISIBLE else View.GONE
        panelTabView.visibility = if (activeDock == AppStore.CORE_PANEL_ID && previewTile == null) View.VISIBLE else View.GONE
        pinnedWorkspaceView.visibility = if (showPinnedWorkspace) View.VISIBLE else View.GONE

        val skipCoveredRootChat = !themeChanged &&
            wasPushedActive &&
            nowPushedActive &&
            !outerStackSpring.isRunning &&
            predictiveMode != PredictiveMode.OUTER_EXIT
        when {
            activeDock == AppStore.CORE_CHAT_ID -> if (!skipCoveredRootChat) rootChatTabView.render()
            activeDock == AppStore.CORE_BOT_ID -> botTabView.render()
            activeDock == AppStore.CORE_PANEL_ID && previewTile == null -> panelTabView.render()
            previewTile != null -> {
                pinnedWorkspaceView.bind("dock_${previewTile.targetId}", previewTile.targetId, previewTile.title, previewTile)
            }
            customDockItem != null -> {
                pinnedWorkspaceView.bind(customDockItem.id, customDockItem.targetId, customDockItem.title)
            }
        }

        drawerDirtyWhileClosed = false
        sessionDrawerView.refresh()
        lastDockRenderSig = computeDockRenderSig(activeDock, p.isDark)
        primaryDockView.render()
        syncPrimaryDockFrame()
        when {
            !wasPushedActive && nowPushedActive -> {
                val startP = if (outerStackSpring.isRunning) outerStackProgress else 0f
                pushedWorkspaceView.isFrozenForExit = false
                pushedWorkspaceView.render()
                enableOuterStackLayers()
                outerStackSpring.animateTo(startP * 1000f, 1000f)
                applyOuterStackProgress(startP)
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
                    val startP = if (lastCompletedPredictiveMode == PredictiveMode.OUTER_EXIT || outerStackSpring.isRunning) {
                        outerStackProgress.coerceIn(0.02f, 1f)
                    } else {
                        1f
                    }
                    enableOuterStackLayers()
                    outerStackSpring.animateTo(startP * 1000f, 0f)
                    applyOuterStackProgress(startP)
                } else {
                    outerStackSpring.stop()
                    releaseOuterStackLayers()
                    applyOuterStackProgress(0f)
                }
            }
            else -> {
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
            bindViewForBotNavEntry(curTopEntry)
        }

        when {
            !wasBotPushedActive && nowBotPushedActive -> {
                val startP = if (botOuterSpring.isRunning) botOuterProgress else 0f
                botInnerSpring.stop()
                releaseBotInnerLayers()
                applyBotInnerSettled()
                applyBotOuterProgress(startP)
                enableBotOuterLayers()
                botOuterSpring.animateTo(startP * 1000f, 1000f)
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
                        enableBotInnerLayers()
                        botInnerSpring.animateTo(startD * 1000f, 1000f)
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
                        enableBotInnerLayers()
                        botInnerSpring.animateTo(startD * 1000f, 0f)
                    }
                    else -> {
                        if (!botInnerSpring.isRunning && predictiveMode != PredictiveMode.BOT_INNER_POP) {
                            applyBotInnerSettled()
                        }
                    }
                }
            }
            wasBotPushedActive && !nowBotPushedActive -> {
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
                    val startP = if (lastCompletedPredictiveMode == PredictiveMode.BOT_OUTER_EXIT || botOuterSpring.isRunning) {
                        botOuterProgress.coerceIn(0.02f, 1f)
                    } else {
                        1f
                    }
                    applyBotOuterProgress(startP)
                    enableBotOuterLayers()
                    botOuterSpring.animateTo(startP * 1000f, 0f)
                } else {
                    botOuterSpring.stop()
                    releaseBotOuterLayers()
                    applyBotOuterProgress(0f)
                }
            }
            else -> {
                if (!botOuterSpring.isRunning && predictiveMode != PredictiveMode.BOT_OUTER_EXIT) {
                    releaseBotOuterLayers()
                    applyBotOuterProgress(0f)
                }
            }
        }
        wasBotPushedActive = nowBotPushedActive
        wasBotChatForeground = nowBotChatFg
        wasBotProfileForeground = nowBotProfileFg
        prevTopBotNavEntry = curTopEntry
        prevBotStackDepth = curStackDepth
        lastCompletedPredictiveMode = PredictiveMode.NONE
        hasRenderedMainOnce = true

        val activeMP = AppStore.activeMiniProgram
        if (activeMP != null) {
            miniProgramModal.visibility = View.VISIBLE
            miniProgramModal.show(activeMP)
        } else {
            miniProgramModal.resetClosedState()
            miniProgramModal.visibility = View.GONE
        }

        pushDrawerLayout.isSwipeEnabled =
            (!nowPushedActive && activeDock == AppStore.CORE_CHAT_ID && !nowBotPushedActive && activeMP == null)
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
            MiloToast.show(this, "当前设备未安装可用的系统应用")
            onPicked(emptyList())
        } catch (_: SecurityException) {
            pendingMediaCallback = null
            MiloToast.show(this, "无法调起系统相机或选择器")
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
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        syncSystemDarkFromConfiguration(newConfig)
    }

    override fun onStart() {
        super.onStart()
        syncSystemDarkFromConfiguration(resources.configuration)
        com.nexusai.app.state.AppStore.setAppForeground(true)
    }

    override fun onResume() {
        super.onResume()
        syncSystemDarkFromConfiguration(resources.configuration)
    }

    override fun onStop() {
        com.nexusai.app.state.AppStore.setAppForeground(false)
        super.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        outerStackSpring.stop()
        releaseOuterStackLayers()
        botOuterSpring.stop()
        releaseBotOuterLayers()
        botInnerSpring.stop()
        releaseBotInnerLayers()
        AnchoredPopover.dismissAllImmediate()
        MonochromeDialog.dismissAllImmediate()
        HostSwitchProgressOverlay.dismissImmediately()
        unsubscribeStore?.invoke()
        mediaCopyExecutor.shutdownNow()
        if (!com.nexusai.app.state.AppStore.keepBackgroundStreamAlive) {
            com.nexusai.app.runtime.MiloRemoteClient.disconnect()
        }
    }
}
