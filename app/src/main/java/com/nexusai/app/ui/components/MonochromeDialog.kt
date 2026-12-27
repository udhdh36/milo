package com.nexusai.app.ui.components

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.nexusai.app.runtime.MiloOfferCodec
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.applyPressFeedback
import com.nexusai.app.core.ChoreographerSpringAnimator
import com.nexusai.app.core.DisplayRefreshRateHelper
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.setMiloLongClickListener
import com.nexusai.app.core.HostOsLogoDrawable
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.MiloRadius
import com.nexusai.app.core.MiloTypography
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.GitStatusSummary
import com.nexusai.app.model.HostOsKind
import com.nexusai.app.model.ProjectItem
import com.nexusai.app.model.ScheduledTaskItem
import com.nexusai.app.model.TaskRepeatCadence
import com.nexusai.app.model.WorkspaceScript
import com.nexusai.app.model.bubbleNeedsContrastOutline
import com.nexusai.app.model.computeContrastingBubbleTextColor
import com.nexusai.app.model.formatBubbleHexColor
import com.nexusai.app.model.parseBubbleHexColor
import com.nexusai.app.runtime.MiloHostDiscovery
import com.nexusai.app.runtime.MiloRemoteClient
import com.nexusai.app.state.AppStore
import kotlin.math.min

/**
 * Quiet Luxury Monochrome modal dialog replacing raw Android AlertDialogs with
 * pill-filled inputs, hairline borders, 120Hz C++20 spring entrance, and safe window lifecycle.
 */
object MonochromeDialog {

    private const val NEW_SESSION_KEY = "__new__"
    private val activeDialogs = java.util.Collections.newSetFromMap(
        java.util.WeakHashMap<AnimatedModalDialog, Boolean>(),
    )

    fun dismissAllImmediate() {
        val snapshot = activeDialogs.toList()
        activeDialogs.clear()
        snapshot.forEach { it.dismissImmediate() }
    }

    fun showEditProject(context: Context, project: ProjectItem) {
        showModalCard(
            context = context,
            hasTextInput = true,
            title = L("编辑项目", "Edit Project"),
        ) { ctx, dialog, card ->
            val (nameWrap, nameInput) = buildInputField(
                context = ctx,
                label = L("重命名", "Rename"),
                initialText = project.name,
                hintText = L("输入项目名称", "Enter project name"),
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_NEXT,
            )
            val (descWrap, descInput) = buildInputField(
                context = ctx,
                label = L("项目说明", "Project Description"),
                initialText = project.subtitle,
                hintText = L("添加项目说明（选填）", "Add description (optional)"),
                multiLine = true,
                imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI,
            )
            card.addView(
                nameWrap,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = ctx.dp(14f)
                },
            )
            card.addView(
                descWrap,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )

            val submitAction = {
                AppStore.updateProjectDetails(
                    projectId = project.id,
                    name = nameInput.text?.toString().orEmpty(),
                    subtitle = descInput.text?.toString().orEmpty(),
                )
                MiloToast.show(ctx, L("已保存项目信息", "Project info saved"))
                dialog.dismiss()
            }

            nameInput.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_NEXT) {
                    descInput.requestFocus()
                    true
                } else {
                    false
                }
            }

            card.addView(
                buildActionRow(
                    context = ctx,
                    cancelLabel = L("取消", "Cancel"),
                    confirmLabel = L("保存", "Save"),
                    isDestructive = false,
                    onCancel = {
                        dialog.dismiss()
                    },
                    onConfirm = submitAction,
                ),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = ctx.dp(20f)
                },
            )
            nameInput
        }
    }

    fun showCreateProject(
        context: Context,
        title: String = L("新建项目", "New Project"),
        confirmLabel: String = L("创建", "Create"),
        showDescription: Boolean = true,
        onConfirm: (name: String, description: String) -> Unit,
    ) {
        showModalCard(
            context = context,
            hasTextInput = true,
            title = title,
        ) { ctx, dialog, card ->
            val (nameWrap, nameInput) = buildInputField(
                context = ctx,
                label = L("项目名称", "Project Name"),
                initialText = "",
                hintText = L("例如：mobile-agent", "e.g. mobile-agent"),
                multiLine = false,
                imeOptions = if (showDescription) EditorInfo.IME_ACTION_NEXT else EditorInfo.IME_ACTION_DONE,
            )
            card.addView(
                nameWrap,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )

            val p = AppStore.palette
            card.addView(
                TextView(ctx).apply {
                    text = L(
                        "默认保存路径：${AppStore.defaultProjectsRootPath}/<项目名>",
                        "Default path: ${AppStore.defaultProjectsRootPath}/<project-name>",
                    )
                    textSize = 11.5f
                    typeface = fontRegular
                    setTextColor(p.textMuted)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = ctx.dp(6f)
                },
            )

            var descInputRef: EditText? = null
            if (showDescription) {
                val (descWrap, descInput) = buildInputField(
                    context = ctx,
                    label = L("项目说明", "Project Description"),
                    initialText = "",
                    hintText = L("添加项目说明（选填）", "Add description (optional)"),
                    multiLine = true,
                    imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI,
                )
                descInputRef = descInput
                card.addView(
                    descWrap,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        topMargin = ctx.dp(14f)
                    },
                )
            }

            val submitAction = {
                dialog.dismiss()
                onConfirm(
                    nameInput.text?.toString().orEmpty(),
                    descInputRef?.text?.toString().orEmpty(),
                )
            }

            nameInput.setOnEditorActionListener { _, actionId, event ->
                val isDoneKey = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
                if (actionId == EditorInfo.IME_ACTION_NEXT && descInputRef != null) {
                    descInputRef.requestFocus()
                    true
                } else if (actionId == EditorInfo.IME_ACTION_DONE || isDoneKey) {
                    submitAction()
                    true
                } else {
                    false
                }
            }

            card.addView(
                buildActionRow(
                    context = ctx,
                    cancelLabel = L("取消", "Cancel"),
                    confirmLabel = confirmLabel,
                    isDestructive = false,
                    onCancel = {
                        dialog.dismiss()
                    },
                    onConfirm = submitAction,
                ),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = ctx.dp(20f)
                },
            )
            nameInput
        }
    }

    fun showRenameSession(context: Context, session: ChatSession) {
        showModalCard(
            context = context,
            hasTextInput = true,
            title = L("重命名会话", "Rename Chat"),
        ) { ctx, dialog, card ->
            val (titleWrap, titleInput) = buildInputField(
                context = ctx,
                label = L("重命名", "Rename"),
                initialText = session.title,
                hintText = L("输入会话名称", "Enter chat name"),
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_DONE,
            )
            titleInput.selectAll()
            card.addView(
                titleWrap,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )

            val submitAction = {
                val clean = titleInput.text?.toString().orEmpty()
                if (AppStore.renameSession(session.id, clean)) {
                    MiloToast.show(ctx, L("已重命名为「${clean.trim()}」", "Renamed to \"${clean.trim()}\""))
                }
                dialog.dismiss()
            }

            titleInput.setOnEditorActionListener { _, actionId, event ->
                val isDoneKey = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
                if (actionId == EditorInfo.IME_ACTION_DONE || isDoneKey) {
                    submitAction()
                    true
                } else {
                    false
                }
            }

            card.addView(
                buildActionRow(
                    context = ctx,
                    cancelLabel = L("取消", "Cancel"),
                    confirmLabel = L("保存", "Save"),
                    isDestructive = false,
                    onCancel = {
                        dialog.dismiss()
                    },
                    onConfirm = submitAction,
                ),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = ctx.dp(20f)
                },
            )
            titleInput
        }
    }

    fun showTextInput(
        context: Context,
        title: String,
        fieldLabel: String,
        initialText: String = "",
        hintText: String = "",
        confirmLabel: String = L("保存", "Save"),
        onConfirm: (String) -> Unit,
    ) {
        showModalCard(
            context = context,
            hasTextInput = true,
            title = title,
        ) { ctx, dialog, card ->
            val (wrap, input) = buildInputField(
                context = ctx,
                label = fieldLabel,
                initialText = initialText,
                hintText = hintText,
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_DONE,
            )
            if (initialText.isNotEmpty()) {
                input.selectAll()
            }
            card.addView(
                wrap,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )

            val submitAction = {
                val clean = input.text?.toString()?.trim().orEmpty()
                if (clean.isEmpty()) {
                    MiloToast.show(ctx, L("名称不能为空", "Name cannot be empty"))
                } else {
                    dialog.dismiss()
                    onConfirm(clean)
                }
            }

            input.setOnEditorActionListener { _, actionId, event ->
                val isDoneKey = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
                if (actionId == EditorInfo.IME_ACTION_DONE || isDoneKey) {
                    submitAction()
                    true
                } else {
                    false
                }
            }

            card.addView(
                buildActionRow(
                    context = ctx,
                    cancelLabel = L("取消", "Cancel"),
                    confirmLabel = confirmLabel,
                    isDestructive = false,
                    onCancel = {
                        dialog.dismiss()
                    },
                    onConfirm = submitAction,
                ),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = ctx.dp(20f)
                },
            )
            input
        }
    }

    fun showConfirmAction(
        context: Context,
        title: String,
        message: String,
        confirmLabel: String,
        onConfirm: () -> Unit,
    ) {
        val p = AppStore.palette
        showModalCard(
            context = context,
            hasTextInput = false,
            title = title,
        ) { ctx, dialog, card ->
            card.addView(
                TextView(ctx).apply {
                    text = message
                    textSize = 14f
                    typeface = fontRegular
                    setLineSpacing(ctx.dpF(3f), 1f)
                    setTextColor(p.textSecondary)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            card.addView(
                buildActionRow(
                    context = ctx,
                    cancelLabel = L("取消", "Cancel"),
                    confirmLabel = confirmLabel,
                    isDestructive = false,
                    onCancel = { dialog.dismiss() },
                    onConfirm = {
                        onConfirm()
                        dialog.dismiss()
                    },
                ),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = ctx.dp(18f)
                },
            )
            null
        }
    }

    fun showConfirmDestructive(
        context: Context,
        title: String,
        message: String,
        confirmLabel: String,
        onConfirm: () -> Unit,
    ) {
        val p = AppStore.palette
        showModalCard(
            context = context,
            hasTextInput = false,
            title = title,
        ) { ctx, dialog, card ->
            card.addView(
                TextView(ctx).apply {
                    text = message
                    textSize = 13.5f
                    typeface = fontRegular
                    setTextColor(p.textSecondary)
                    setLineSpacing(ctx.dpF(4f), 1f)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            card.addView(
                buildActionRow(
                    context = ctx,
                    cancelLabel = L("取消", "Cancel"),
                    confirmLabel = confirmLabel,
                    isDestructive = true,
                    onCancel = {
                        dialog.dismiss()
                    },
                    onConfirm = {
                        dialog.dismiss()
                        onConfirm()
                    },
                ),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = ctx.dp(20f)
                },
            )
            null
        }
    }

    fun showConfirmPairOffer(
        context: Context,
        hostName: String,
        onConfirm: () -> Unit,
    ) {
        val p = AppStore.palette
        showModalCard(
            context = context,
            hasTextInput = false,
            title = L("连接电脑", "Connect Computer"),
        ) { ctx, dialog, card ->
            card.addView(
                TextView(ctx).apply {
                    val displayHost = hostName.ifBlank { L("这台电脑", "this computer") }
                    text = L("确认连接到「$displayHost」？", "Connect to \"$displayHost\"?")
                    textSize = 14.5f
                    typeface = fontRegular
                    setTextColor(p.textSecondary)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            card.addView(
                buildActionRow(
                    context = ctx,
                    cancelLabel = L("取消", "Cancel"),
                    confirmLabel = L("连接", "Connect"),
                    isDestructive = false,
                    onCancel = {
                        dialog.dismiss()
                    },
                    onConfirm = {
                        dialog.dismiss()
                        onConfirm()
                    },
                ),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = ctx.dp(20f)
                },
            )
            null
        }
    }

    fun showManualAddressDialog(
        context: Context,
        initialEndpoint: String = "",
        onConfirm: (endpoint: String) -> Unit,
    ) {
        val p = AppStore.palette
        showModalCard(
            context = context,
            hasTextInput = true,
            title = L("手动输入地址", "Enter Address Manually"),
        ) { ctx, dialog, card ->
            // Address / Tailscale / link input (zero pairing codes — auto-connects or asks Mac to click Allow)
            val (endpointWrap, endpointInput) = buildInputField(
                context = ctx,
                label = L("电脑地址（IP / Tailscale / 连接链接）", "Host Address (IP / Tailscale / Pairing Link)"),
                initialText = initialEndpoint.trim(),
                hintText = L("100.64.x.x 或 192.168.1.10:8787", "100.64.x.x or 192.168.1.10:8787"),
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_DONE,
            )

            // Optional nearby Wi-Fi quick-fill chips
            val discoveredRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val discoveredScroll = HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                visibility = View.GONE
                addView(discoveredRow)
            }

            if (initialEndpoint.isBlank()) {
                Thread {
                    val found = runCatching { MiloHostDiscovery.scanNearbyHosts(timeoutMs = 700) }
                        .getOrDefault(emptyList())
                    endpointInput.post {
                        if (found.isEmpty()) return@post
                        discoveredRow.removeAllViews()
                        found.take(3).forEachIndexed { idx, host ->
                            val chip = TextView(ctx).apply {
                                text = host.name
                                textSize = 12.5f
                                typeface = fontMedium
                                setTextColor(p.accent)
                                setPadding(ctx.dp(11f), ctx.dp(6f), ctx.dp(11f), ctx.dp(6f))
                                background = roundedBg(p.bgElevated, ctx.dpF(10f), ctx.dp(0.5f).coerceAtLeast(1), p.border)
                                setOnClickListener {
                                    endpointInput.setText(host.wsUrl)
                                    endpointInput.setSelection(host.wsUrl.length)
                                }
                            }
                            discoveredRow.addView(
                                chip,
                                LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.WRAP_CONTENT,
                                    LinearLayout.LayoutParams.WRAP_CONTENT,
                                ).apply {
                                    if (idx > 0) marginStart = ctx.dp(6f)
                                },
                            )
                        }
                        discoveredScroll.visibility = View.VISIBLE
                    }
                }.start()
            }

            card.addView(
                discoveredScroll,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = ctx.dp(10f)
                },
            )
            card.addView(
                endpointWrap,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )

            val submitAction = {
                val ep = endpointInput.text?.toString().orEmpty().trim()
                if (ep.isEmpty()) {
                    MiloToast.show(ctx, L("请填写电脑地址或粘贴连接链接", "Please enter a host address or paste a pairing link"))
                } else {
                    dialog.dismiss()
                    onConfirm(ep)
                }
            }

            endpointInput.setOnEditorActionListener { _, actionId, event ->
                val isDoneKey = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
                if (actionId == EditorInfo.IME_ACTION_DONE || isDoneKey) {
                    submitAction()
                    true
                } else {
                    false
                }
            }

            card.addView(
                buildActionRow(
                    context = ctx,
                    cancelLabel = L("取消", "Cancel"),
                    confirmLabel = L("连接", "Connect"),
                    isDestructive = false,
                    onCancel = {
                        dialog.dismiss()
                    },
                    onConfirm = submitAction,
                ),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = ctx.dp(16f)
                },
            )
            endpointInput
        }
    }

    fun showSshTunnelDialog(
        context: Context,
        onStateChanged: () -> Unit = {},
    ) {
        val p = AppStore.palette
        val saved = com.nexusai.app.runtime.MiloSshTunnelManager.loadSavedConfig()
        showModalCard(
            context = context,
            hasTextInput = true,
            title = L("SSH 隧道连接", "SSH Tunnel"),
        ) { ctx, dialog, card ->
            val sshMgr = com.nexusai.app.runtime.MiloSshTunnelManager
            if (sshMgr.isConnected) {
                val activeRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundedBg(p.bgElevated, ctx.dpF(12f), ctx.dp(0.5f).coerceAtLeast(1), p.border)
                    setPadding(ctx.dp(12f), ctx.dp(9f), ctx.dp(10f), ctx.dp(9f))
                }
                activeRow.addView(
                    View(ctx).apply { background = roundedBg(p.success, ctx.dpF(4f)) },
                    LinearLayout.LayoutParams(ctx.dp(7f), ctx.dp(7f)).apply { marginEnd = ctx.dp(8f) },
                )
                activeRow.addView(
                    TextView(ctx).apply {
                        text = L("已连接 ${sshMgr.activeTargetLabel}", "Connected to ${sshMgr.activeTargetLabel}")
                        textSize = 13f
                        typeface = fontMedium
                        setTextColor(p.textPrimary)
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                activeRow.addView(
                    TextView(ctx).apply {
                        text = L("断开", "Disconnect")
                        textSize = 12f
                        typeface = fontSemibold
                        setTextColor(p.danger)
                        setPadding(ctx.dp(10f), ctx.dp(5f), ctx.dp(10f), ctx.dp(5f))
                        applyPressFeedback(p, cornerRadiusDp = 8f)
                        setOnClickListener {
                            HapticsEngine.destructiveWarning(it)
                            AppStore.disconnectSshTunnel()
                            MiloToast.show(ctx, L("已断开 SSH 隧道", "SSH tunnel disconnected"))
                            dialog.dismiss()
                            onStateChanged()
                        }
                    },
                )
                card.addView(
                    activeRow,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        bottomMargin = ctx.dp(12f)
                    },
                )
            }

            val (targetWrap, targetInput) = buildInputField(
                context = ctx,
                label = L("SSH 地址", "SSH Target"),
                initialText = saved?.target.orEmpty(),
                hintText = L("user@1.2.3.4 或 ssh user@host -p 2222", "user@1.2.3.4 or ssh user@host -p 2222"),
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_NEXT,
            )
            card.addView(
                targetWrap,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = ctx.dp(12f)
                },
            )

            var authKind = saved?.authKind ?: com.nexusai.app.runtime.SshAuthKind.PASSWORD
            val authTrack = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(ctx.dp(3f), ctx.dp(3f), ctx.dp(3f), ctx.dp(3f))
                background = roundedBg(p.segmentedTrackBg, ctx.dpF(MiloRadius.SEGMENTED_TRACK))
            }
            val authPills = mutableListOf<Pair<com.nexusai.app.runtime.SshAuthKind, TextView>>()

            val (passWrap, passInput) = buildInputField(
                context = ctx,
                label = L("登录密码", "Password"),
                initialText = saved?.password.orEmpty(),
                hintText = L("输入 SSH 密码", "Enter SSH password"),
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_NEXT,
            )
            passInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD

            val (keyWrap, keyInput) = buildInputField(
                context = ctx,
                label = L("SSH 私钥", "SSH Private Key"),
                initialText = saved?.privateKey.orEmpty(),
                hintText = "-----BEGIN OPENSSH PRIVATE KEY-----",
                multiLine = true,
                imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI,
            )
            keyInput.maxLines = 4

            val (passphraseWrap, passphraseInput) = buildInputField(
                context = ctx,
                label = L("私钥口令（无口令可留空）", "Key Passphrase (optional)"),
                initialText = saved?.passphrase.orEmpty(),
                hintText = L("选填", "Optional"),
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_NEXT,
            )
            passphraseInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD

            fun refreshAuthMode() {
                authPills.forEach { (kind, pill) ->
                    val active = kind == authKind
                    pill.typeface = if (active) fontSemibold else fontRegular
                    pill.setTextColor(if (active) p.textPrimary else p.textMuted)
                    pill.background = if (active) roundedBg(p.segmentedActiveBg, ctx.dpF(MiloRadius.SM)) else null
                }
                val isPass = authKind == com.nexusai.app.runtime.SshAuthKind.PASSWORD
                passWrap.visibility = if (isPass) View.VISIBLE else View.GONE
                keyWrap.visibility = if (isPass) View.GONE else View.VISIBLE
                passphraseWrap.visibility = if (isPass) View.GONE else View.VISIBLE
            }

            com.nexusai.app.runtime.SshAuthKind.entries.forEach { kind ->
                val pill = TextView(ctx).apply {
                    text = when (kind) {
                        com.nexusai.app.runtime.SshAuthKind.PASSWORD -> L("密码", "Password")
                        com.nexusai.app.runtime.SshAuthKind.PRIVATE_KEY -> L("私钥", "Private Key")
                    }
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setPadding(ctx.dp(6f), ctx.dp(7.5f), ctx.dp(6f), ctx.dp(7.5f))
                    applyPressFeedback(p, cornerRadiusDp = MiloRadius.SM)
                    setOnClickListener {
                        authKind = kind
                        refreshAuthMode()
                    }
                }
                authPills.add(kind to pill)
                authTrack.addView(pill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            card.addView(
                authTrack,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = ctx.dp(12f)
                },
            )
            card.addView(
                passWrap,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = ctx.dp(12f)
                },
            )
            card.addView(
                keyWrap,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = ctx.dp(10f)
                },
            )
            card.addView(
                passphraseWrap,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = ctx.dp(12f)
                },
            )
            refreshAuthMode()

            val (remotePortWrap, remotePortInput) = buildInputField(
                context = ctx,
                label = L("远端 Milo 端口", "Remote Milo Port"),
                initialText = (saved?.remotePort ?: 8787).toString(),
                hintText = "8787",
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_DONE,
            )
            remotePortInput.inputType = InputType.TYPE_CLASS_NUMBER
            card.addView(
                remotePortWrap,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )

            val resetFpLink = TextView(ctx).apply {
                text = L("清除已保存的 SSH 指纹", "Clear saved SSH host keys")
                textSize = 12f
                typeface = fontMedium
                setTextColor(p.textMuted)
                gravity = Gravity.END
                setPadding(ctx.dp(4f), ctx.dp(8f), ctx.dp(4f), ctx.dp(2f))
                applyPressFeedback(p, cornerRadiusDp = 8f)
                setOnClickListener {
                    val t = targetInput.text?.toString().orEmpty()
                    if (t.isNotBlank()) sshMgr.clearPinnedHostKey(t) else sshMgr.clearAllPinnedHostKeys()
                    MiloToast.show(ctx, L("已清除主机指纹，可重新连接", "Host fingerprint cleared. You can reconnect now"))
                }
            }
            card.addView(
                resetFpLink,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )

            val submitAction = {
                val targetRaw = targetInput.text?.toString().orEmpty().trim()
                val portNum = remotePortInput.text?.toString().orEmpty().trim().toIntOrNull() ?: 8787
                val cfg = com.nexusai.app.runtime.SshTunnelConfig(
                    target = targetRaw,
                    authKind = authKind,
                    password = passInput.text?.toString().orEmpty(),
                    privateKey = keyInput.text?.toString().orEmpty(),
                    passphrase = passphraseInput.text?.toString().orEmpty(),
                    remotePort = portNum.coerceIn(1, 65535),
                )
                if (sshMgr.parseSshTarget(targetRaw) == null) {
                    MiloToast.show(ctx, L("请填写有效 SSH 地址，如 user@1.2.3.4", "Enter a valid SSH target, e.g. user@1.2.3.4"))
                } else if (authKind == com.nexusai.app.runtime.SshAuthKind.PASSWORD && cfg.password.isEmpty()) {
                    MiloToast.show(ctx, L("请输入 SSH 登录密码", "Enter SSH password"))
                } else if (authKind == com.nexusai.app.runtime.SshAuthKind.PRIVATE_KEY && cfg.privateKey.isBlank()) {
                    MiloToast.show(ctx, L("请粘贴 SSH 私钥内容", "Paste your SSH private key"))
                } else {
                    dialog.dismiss()
                    MiloToast.show(ctx, L("正在通过 SSH 连接…", "Connecting via SSH…"))
                    AppStore.connectViaSshTunnel(
                        config = cfg,
                        onPendingApproval = { host ->
                            MiloToast.show(ctx, L("请在电脑「$host」上点「允许」", "Click \"Allow\" on \"$host\""))
                        },
                    ) { _, msg, _ ->
                        MiloToast.show(ctx, MiloL10n.localize(msg))
                        onStateChanged()
                    }
                }
            }

            card.addView(
                buildActionRow(
                    context = ctx,
                    cancelLabel = L("取消", "Cancel"),
                    confirmLabel = L("连接", "Connect"),
                    isDestructive = false,
                    onCancel = {
                        dialog.dismiss()
                    },
                    onConfirm = submitAction,
                ),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = ctx.dp(14f)
                },
            )
            targetInput
        }
    }

    fun showBuiltInTailscaleDialog(
        context: Context,
        onConnectEndpoint: (String) -> Unit = {},
        onStateChanged: () -> Unit = {},
    ) {
        val p = AppStore.palette
        val tsMgr = com.nexusai.app.runtime.MiloTailscaleManager
        val saved = tsMgr.loadSavedConfig()
        showModalCard(
            context = context,
            hasTextInput = true,
            title = L("内置 Tailscale", "Built-in Tailscale"),
        ) { ctx, dialog, card ->
            fun openBrowserUrl(url: String) {
                val clean = url.trim()
                if (clean.isEmpty()) return
                val safeUri = com.nexusai.app.core.parseSafeExternalHttpUri(clean)
                if (safeUri == null) {
                    MiloToast.show(ctx, L("登录链接协议不受信任，已拦截", "Blocked untrusted login URL scheme"))
                    return
                }
                val launched = runCatching {
                    ctx.startActivity(
                        Intent(Intent.ACTION_VIEW, safeUri).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        },
                    )
                    true
                }.getOrDefault(false)
                if (!launched) {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Tailscale Login", clean))
                    MiloToast.show(ctx, L("已复制登录链接，请在浏览器打开", "Login link copied — open it in your browser"))
                }
            }

            val statusContainer = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
            }
            card.addView(
                statusContainer,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = ctx.dp(12f)
                },
            )

            val peersContainer = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
            }
            card.addView(
                peersContainer,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = ctx.dp(12f)
                },
            )

            var showAdvanced = saved.controlUrl.isNotBlank() || saved.authKey.isNotBlank()
            val advToggleRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = ctx.dp(40f)
                setPadding(ctx.dp(2f), ctx.dp(4f), ctx.dp(2f), ctx.dp(4f))
            }
            val advToggleLabel = TextView(ctx).apply {
                text = L("Auth Key / Headscale（选填）", "Auth Key / Headscale (Optional)")
                textSize = 13f
                typeface = fontMedium
                setTextColor(p.textSecondary)
            }
            val advChevron = ImageView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(ctx.dp(14f), ctx.dp(14f))
            }
            advToggleRow.addView(advToggleLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            advToggleRow.addView(advChevron)
            card.addView(advToggleRow)

            val advFieldsCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                visibility = if (showAdvanced) View.VISIBLE else View.GONE
            }
            val (authKeyWrap, authKeyInput) = buildInputField(
                context = ctx,
                label = L("Auth Key（留空则用浏览器登录）", "Auth Key (leave empty for browser sign-in)"),
                initialText = saved.authKey,
                hintText = "tskey-auth-...",
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_NEXT,
            )
            authKeyInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD

            val (controlWrap, controlInput) = buildInputField(
                context = ctx,
                label = L("控制服务器（Headscale 选填）", "Control Server (Headscale optional)"),
                initialText = saved.controlUrl,
                hintText = L("默认官方 Tailscale", "Default official Tailscale"),
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_NEXT,
            )

            val (hostWrap, hostInput) = buildInputField(
                context = ctx,
                label = L("本机节点名（选填）", "Device Hostname (optional)"),
                initialText = saved.hostname,
                hintText = tsMgr.defaultHostname(),
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_DONE,
            )

            advFieldsCol.addView(
                authKeyWrap,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = ctx.dp(8f)
                    bottomMargin = ctx.dp(10f)
                },
            )
            advFieldsCol.addView(
                controlWrap,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = ctx.dp(10f)
                },
            )
            advFieldsCol.addView(
                hostWrap,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
            card.addView(advFieldsCol)

            fun updateAdvChevron() {
                advChevron.setImageDrawable(
                    AppIconDrawable(
                        if (showAdvanced) AppIcon.CHEVRON_DOWN else AppIcon.CHEVRON_RIGHT,
                        p.textMuted,
                        ctx.dpF(1.8f),
                    ),
                )
                advFieldsCol.visibility = if (showAdvanced) View.VISIBLE else View.GONE
            }
            updateAdvChevron()
            advToggleRow.setOnClickListener {
                showAdvanced = !showAdvanced
                updateAdvChevron()
            }

            fun renderLiveStatus(st: com.nexusai.app.runtime.BuiltInTailscaleStatus) {
                statusContainer.removeAllViews()
                val box = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    background = roundedBg(p.bgElevated, ctx.dpF(12f), ctx.dp(0.5f).coerceAtLeast(1), p.border)
                    setPadding(ctx.dp(12f), ctx.dp(10f), ctx.dp(12f), ctx.dp(10f))
                }
                val topRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val dotColor = when {
                    st.running -> p.success
                    st.enabled -> p.warning
                    else -> p.textMuted
                }
                topRow.addView(
                    View(ctx).apply { background = roundedBg(dotColor, ctx.dpF(4f)) },
                    LinearLayout.LayoutParams(ctx.dp(7f), ctx.dp(7f)).apply { marginEnd = ctx.dp(8f) },
                )
                val statusTitle = when {
                    st.running -> L("已就绪 · ${st.selfIp}", "Connected · ${st.selfIp}")
                    st.authUrl.isNotBlank() -> L("待浏览器登录授权", "Waiting for browser sign-in")
                    st.enabled -> L("正在连接组网…", "Connecting to tailnet…")
                    else -> L("未开启 · 免系统 VPN 与代理配置", "Off · Zero VPN or proxy changes")
                }
                topRow.addView(
                    TextView(ctx).apply {
                        text = statusTitle
                        textSize = 13.5f
                        typeface = fontSemibold
                        setTextColor(p.textPrimary)
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                if (st.running || st.enabled) {
                    topRow.addView(
                        TextView(ctx).apply {
                            text = if (st.running) L("退出账号", "Sign Out") else L("停止", "Stop")
                            textSize = 12f
                            typeface = fontSemibold
                            setTextColor(p.danger)
                            setPadding(ctx.dp(8f), ctx.dp(4f), ctx.dp(4f), ctx.dp(4f))
                            setOnClickListener {
                                HapticsEngine.destructiveWarning(it)
                                if (st.running) {
                                    tsMgr.logoutAsync(ctx) {
                                        statusContainer.post {
                                            renderLiveStatus(tsMgr.currentStatus)
                                            onStateChanged()
                                        }
                                    }
                                    MiloToast.show(ctx, L("已退出内置 Tailscale 账号", "Signed out of Tailscale"))
                                } else {
                                    tsMgr.stopAsync {
                                        statusContainer.post {
                                            renderLiveStatus(tsMgr.currentStatus)
                                            onStateChanged()
                                        }
                                    }
                                }
                            }
                        },
                    )
                }
                box.addView(topRow)

                val subLine = when {
                    st.running && (st.loginName.isNotBlank() || st.dnsName.isNotBlank()) ->
                        listOf(st.loginName, st.dnsName).filter { it.isNotBlank() }.joinToString(" · ")
                    st.error.isNotBlank() && !st.running -> st.error
                    else -> ""
                }
                if (subLine.isNotBlank()) {
                    box.addView(
                        TextView(ctx).apply {
                            text = subLine
                            textSize = 12f
                            typeface = fontRegular
                            setTextColor(if (st.error.isNotBlank() && !st.running) p.danger else p.textMuted)
                            maxLines = 2
                            ellipsize = android.text.TextUtils.TruncateAt.END
                        },
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = ctx.dp(4f)
                        },
                    )
                }

                if (!st.running && st.authUrl.isNotBlank()) {
                    val authBtns = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    authBtns.addView(
                        TextView(ctx).apply {
                            text = L("打开浏览器授权", "Authorize in Browser")
                            textSize = 12.5f
                            typeface = fontSemibold
                            setTextColor(p.onAccent)
                            background = roundedBg(p.accent, ctx.dpF(9f))
                            setPadding(ctx.dp(12f), ctx.dp(7f), ctx.dp(12f), ctx.dp(7f))
                            setOnClickListener { openBrowserUrl(st.authUrl) }
                        },
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            marginEnd = ctx.dp(8f)
                        },
                    )
                    authBtns.addView(
                        TextView(ctx).apply {
                            text = L("复制链接", "Copy Link")
                            textSize = 12.5f
                            typeface = fontMedium
                            setTextColor(p.textPrimary)
                            background = roundedBg(p.bgSurface, ctx.dpF(9f), ctx.dp(0.5f).coerceAtLeast(1), p.border)
                            setPadding(ctx.dp(11f), ctx.dp(7f), ctx.dp(11f), ctx.dp(7f))
                            setOnClickListener {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("Tailscale Login", st.authUrl))
                                MiloToast.show(ctx, L("已复制授权链接", "Authorization link copied"))
                            }
                        },
                    )
                    box.addView(
                        authBtns,
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = ctx.dp(9f)
                        },
                    )
                }
                statusContainer.addView(box)

                // Render online Tailnet peers for 1-tap direct connection
                peersContainer.removeAllViews()
                val onlinePeers = st.peers.filter { it.online && it.primaryIp.isNotBlank() }.take(6)
                if (st.running && onlinePeers.isNotEmpty()) {
                    peersContainer.visibility = View.VISIBLE
                    peersContainer.addView(
                        TextView(ctx).apply {
                            text = L("同组网在线设备", "Online Tailnet Devices")
                            textSize = 12f
                            typeface = fontSemibold
                            setTextColor(p.textMuted)
                            setPadding(ctx.dp(2f), 0, ctx.dp(2f), ctx.dp(6f))
                        },
                    )
                    val listBox = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        background = roundedBg(p.bgElevated, ctx.dpF(12f), ctx.dp(0.5f).coerceAtLeast(1), p.border)
                    }
                    onlinePeers.forEachIndexed { idx, peer ->
                        if (idx > 0) {
                            listBox.addView(
                                View(ctx).apply { setBackgroundColor(p.border) },
                                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ctx.dp(0.5f).coerceAtLeast(1)).apply {
                                    marginStart = ctx.dp(12f)
                                },
                            )
                        }
                        val pRow = LinearLayout(ctx).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            minimumHeight = ctx.dp(44f)
                            setPadding(ctx.dp(12f), ctx.dp(8f), ctx.dp(10f), ctx.dp(8f))
                            setOnClickListener {
                                val ip = peer.primaryIp
                                val fmt = if (ip.contains(':') && !ip.startsWith("[")) "[$ip]" else ip
                                dialog.dismiss()
                                onConnectEndpoint("ws://$fmt:8787/ws")
                            }
                        }
                        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                        col.addView(
                            TextView(ctx).apply {
                                text = peer.hostName.ifBlank { peer.primaryIp }
                                textSize = 13.5f
                                typeface = fontMedium
                                setTextColor(p.textPrimary)
                                maxLines = 1
                                ellipsize = android.text.TextUtils.TruncateAt.END
                            },
                        )
                        col.addView(
                            TextView(ctx).apply {
                                text = peer.primaryIp
                                textSize = 11.5f
                                typeface = fontRegular
                                setTextColor(p.textMuted)
                            },
                        )
                        pRow.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                        pRow.addView(
                            TextView(ctx).apply {
                                text = L("连接", "Connect")
                                textSize = 12f
                                typeface = fontSemibold
                                setTextColor(p.textPrimary)
                                background = roundedBg(p.bgSurface, ctx.dpF(8f), ctx.dp(0.5f).coerceAtLeast(1), p.border)
                                setPadding(ctx.dp(10f), ctx.dp(5f), ctx.dp(10f), ctx.dp(5f))
                            },
                        )
                        listBox.addView(pRow)
                    }
                    peersContainer.addView(listBox)
                } else {
                    peersContainer.visibility = View.GONE
                }
            }

            renderLiveStatus(tsMgr.currentStatus)

            val listener: (com.nexusai.app.runtime.BuiltInTailscaleStatus) -> Unit = { next ->
                statusContainer.post {
                    if (dialog.isShowing) {
                        renderLiveStatus(next)
                        onStateChanged()
                    }
                }
            }
            tsMgr.addListener(listener)

            var pollAlive = true
            val pollRunnable = object : Runnable {
                override fun run() {
                    if (!pollAlive || !dialog.isShowing) return
                    if (tsMgr.isEnabled) {
                        tsMgr.refreshStatusAsync()
                    }
                    statusContainer.postDelayed(this, 1800L)
                }
            }
            statusContainer.postDelayed(pollRunnable, 1200L)
            dialog.setOnDismissListener {
                pollAlive = false
                statusContainer.removeCallbacks(pollRunnable)
                tsMgr.removeListener(listener)
            }

            val submitAction = {
                val cfg = com.nexusai.app.runtime.BuiltInTailscaleConfig(
                    enabled = true,
                    controlUrl = controlInput.text?.toString().orEmpty().trim(),
                    authKey = authKeyInput.text?.toString().orEmpty().trim(),
                    hostname = hostInput.text?.toString().orEmpty().trim(),
                )
                MiloToast.show(ctx, L("正在启动内置 Tailscale…", "Starting built-in Tailscale…"))
                tsMgr.startAsync(
                    context = ctx,
                    config = cfg,
                    interactiveLogin = cfg.authKey.isEmpty(),
                ) { ok, st, err ->
                    statusContainer.post {
                        onStateChanged()
                        if (dialog.isShowing) {
                            renderLiveStatus(st)
                        }
                        when {
                            st.running -> MiloToast.show(ctx, L("内置 Tailscale 已连接 (${st.selfIp})", "Tailscale connected (${st.selfIp})"))
                            st.authUrl.isNotBlank() -> openBrowserUrl(st.authUrl)
                            !ok && err.isNotBlank() -> MiloToast.show(ctx, err)
                        }
                    }
                }
            }

            val primaryLabel = if (tsMgr.currentStatus.running) L("应用并刷新", "Apply & Refresh") else L("启动并登录", "Start & Sign In")
            card.addView(
                buildActionRow(
                    context = ctx,
                    cancelLabel = L("关闭", "Close"),
                    confirmLabel = primaryLabel,
                    isDestructive = false,
                    onCancel = {
                        dialog.dismiss()
                    },
                    onConfirm = submitAction,
                ),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = ctx.dp(14f)
                },
            )
            null
        }
    }

    fun showProviderConfigDialog(
        context: Context,
        provider: String,
    ) {
        val existing = AppStore.providerConfigs[provider]
        showModalCard(
            context = context,
            hasTextInput = true,
            title = L("配置 $provider 通道", "Configure $provider"),
        ) { ctx, dialog, card ->
            val p = AppStore.palette
            val initialLocalKey = com.nexusai.app.runtime.MobileDirectApiClient.getKey(ctx, provider)
            var explicitClearKey = false
            val (keyWrap, keyInput) = buildInputField(
                context = ctx,
                label = L("API Key（本地加密存储并可同步宿主机）", "API Key (encrypted locally & synced to host)"),
                initialText = initialLocalKey,
                hintText = if (existing?.hasApiKey == true) {
                    L("已保存（留空保留，点下方按钮可清除）", "Saved (leave blank to keep, or tap Clear below)")
                } else {
                    "sk-... / AIza..."
                },
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_NEXT,
            )
            keyInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            keyInput.addTextChangedListener(
                object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(s: android.text.Editable?) {
                        if (!s.isNullOrBlank()) {
                            explicitClearKey = false
                        }
                    }
                },
            )
            val (baseWrap, baseInput) = buildInputField(
                context = ctx,
                label = L("Base URL（选填，支持代理或 Ollama 地址）", "Base URL (optional, proxy or Ollama endpoint)"),
                initialText = existing?.baseUrl.orEmpty(),
                hintText = if (provider == "Ollama") "http://192.168.1.10:11434" else L("留空使用官方默认地址", "Leave blank for official default"),
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_NEXT,
            )
            baseInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            val (modelWrap, modelInput) = buildInputField(
                context = ctx,
                label = L("默认模型 / 自定义模型（逗号分隔）", "Default / Custom Models (comma-separated)"),
                initialText = existing?.customModels?.joinToString(", ").orEmpty(),
                hintText = L("例如：qwen2.5-coder:32b, llama3.3", "e.g. qwen2.5-coder:32b, llama3.3"),
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_DONE,
            )
            modelInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS

            card.addView(
                TextView(ctx).apply {
                    text = L("同时支持直连手机推理与同步至已配对电脑宿主机。", "Supports direct mobile inference and syncing to paired host computers.")
                    textSize = 12f
                    typeface = fontRegular
                    setTextColor(p.textMuted)
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = ctx.dp(10f)
                },
            )
            card.addView(keyWrap, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(6f) })
            if (existing?.hasApiKey == true || initialLocalKey.isNotBlank()) {
                val clearKeyBtn = TextView(ctx).apply {
                    text = L("清除已保存的 API Key", "Clear saved API Key")
                    textSize = 11.5f
                    typeface = fontMedium
                    setTextColor(p.danger)
                    setPadding(ctx.dp(2f), ctx.dp(2f), ctx.dp(4f), ctx.dp(6f))
                    setOnClickListener {
                        explicitClearKey = true
                        keyInput.setText("")
                        keyInput.hint = L("已标记清除（点击保存生效）", "Marked for removal (tap Save to apply)")
                        MiloToast.show(ctx, L("已清空输入框，点击保存以清除 API Key", "Field cleared. Tap Save to remove the API Key"))
                    }
                }
                card.addView(clearKeyBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(4f) })
            }
            card.addView(baseWrap, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(10f) })
            card.addView(modelWrap, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

            val saveAction = {
                val enteredKey = keyInput.text?.toString().orEmpty().trim()
                val shouldClear = explicitClearKey || (initialLocalKey.isNotBlank() && enteredKey.isEmpty())
                val models = modelInput.text?.toString().orEmpty()
                    .split(",", "，")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                val enteredBase = baseInput.text?.toString().orEmpty().trim()
                val enableNow = if (!shouldClear && (enteredKey.isNotEmpty() || enteredBase.isNotEmpty())) true else null
                AppStore.configureProvider(
                    provider = provider,
                    apiKey = if (shouldClear) "" else enteredKey,
                    baseUrl = enteredBase,
                    defaultModel = models.firstOrNull().orEmpty(),
                    customModels = models,
                    clearApiKey = shouldClear,
                    enabled = enableNow,
                ) { ok ->
                    MiloToast.show(ctx, if (ok) L("已保存 $provider 配置", "Saved $provider configuration") else L("保存失败", "Save failed"))
                }
                dialog.dismiss()
            }
            keyInput.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_NEXT) {
                    baseInput.requestFocus()
                    true
                } else false
            }
            baseInput.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_NEXT) {
                    modelInput.requestFocus()
                    true
                } else false
            }
            modelInput.setOnEditorActionListener { _, actionId, event ->
                val isDoneKey = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
                if (actionId == EditorInfo.IME_ACTION_DONE || isDoneKey) {
                    saveAction()
                    true
                } else false
            }

            card.addView(
                buildActionRow(
                    context = ctx,
                    cancelLabel = L("取消", "Cancel"),
                    confirmLabel = L("保存配置", "Save"),
                    isDestructive = false,
                    onCancel = { dialog.dismiss() },
                    onConfirm = saveAction,
                ),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = ctx.dp(16f)
                },
            )
            keyInput
        }
    }

    fun showOpenCodeModelConfigDialog(context: Context) {
        showModalCard(
            context = context,
            hasTextInput = true,
            title = L("OpenCode 模型配置", "OpenCode Model Config"),
        ) { ctx, dialog, card ->
            val p = AppStore.palette
            val statusTv = TextView(ctx).apply {
                text = L("正在读取宿主机 OpenCode 配置…", "Loading OpenCode config from host…")
                textSize = 12.5f
                typeface = fontRegular
                setTextColor(p.textMuted)
            }
            card.addView(
                statusTv,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = ctx.dp(10f)
                },
            )

            val (modelWrap, modelInput) = buildInputField(
                context = ctx,
                label = L("主模型 (model)", "Primary Model (model)"),
                initialText = "",
                hintText = "opencode/mimo-v2.5-free",
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_NEXT,
            )
            modelInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS

            val (smallWrap, smallInput) = buildInputField(
                context = ctx,
                label = L("轻量模型 (small_model)", "Small Model (small_model)"),
                initialText = "",
                hintText = L("可选，留空跟随默认", "Optional, blank uses default"),
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_DONE,
            )
            smallInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS

            val chipsContainer = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
            }

            card.addView(modelWrap, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(10f) })
            card.addView(smallWrap, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(10f) })
            card.addView(chipsContainer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(6f) })

            AppStore.fetchOpenCodeConfigAsync { cfg ->
                if (!dialog.isShowing) return@fetchOpenCodeConfigAsync
                if (cfg != null) {
                    if (cfg.model.isNotBlank()) modelInput.setText(cfg.model)
                    if (cfg.smallModel.isNotBlank()) smallInput.setText(cfg.smallModel)
                    statusTv.text = if (cfg.configPath.isNotBlank()) {
                        L("配置文件已同步，点击下方模型可快速填入", "Config synced. Tap a model below to select.")
                    } else {
                        L("点击下方模型快速填入主模型或轻量模型", "Tap a model below to populate.")
                    }
                    if (cfg.availableModels.isNotEmpty()) {
                        chipsContainer.removeAllViews()
                        chipsContainer.visibility = View.VISIBLE
                        val label = TextView(ctx).apply {
                            text = L("可用模型（点选设为主模型，长按设为轻量模型）", "Available models (tap: primary, long-press: small)")
                            textSize = 11.5f
                            typeface = fontRegular
                            setTextColor(p.textMuted)
                        }
                        chipsContainer.addView(
                            label,
                            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                                bottomMargin = ctx.dp(6f)
                            },
                        )
                        val scrollList = ScrollView(ctx).apply {
                            isVerticalScrollBarEnabled = false
                        }
                        val listCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                        cfg.availableModels.take(12).forEach { slug ->
                            val row = TextView(ctx).apply {
                                text = slug
                                textSize = 12.5f
                                typeface = fontMedium
                                setTextColor(p.textPrimary)
                                setPadding(ctx.dp(10f), ctx.dp(8f), ctx.dp(10f), ctx.dp(8f))
                                background = roundedBg(p.bgElevated, ctx.dpF(8f), ctx.dp(0.5f).coerceAtLeast(1), p.border)
                                setOnClickListener {
                                    modelInput.setText(slug)
                                    MiloToast.show(ctx, L("已选为主模型：$slug", "Primary: $slug"))
                                }
                                setMiloLongClickListener {
                                    HapticsEngine.longPressActivate(it)
                                    smallInput.setText(slug)
                                    MiloToast.show(ctx, L("已选为轻量模型：$slug", "Small model: $slug"))
                                    true
                                }
                            }
                            listCol.addView(
                                row,
                                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                                    bottomMargin = ctx.dp(5f)
                                },
                            )
                        }
                        scrollList.addView(listCol)
                        chipsContainer.addView(
                            scrollList,
                            LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                ctx.dp((cfg.availableModels.size.coerceAtMost(4) * 40f).coerceAtLeast(44f)),
                            ),
                        )
                    }
                } else {
                    statusTv.text = L("暂无法读取宿主机配置，可手动填入模型 ID", "Could not read host config; enter model IDs manually")
                }
            }

            val saveAction = {
                val m = modelInput.text?.toString().orEmpty().trim()
                val sm = smallInput.text?.toString().orEmpty().trim()
                AppStore.saveOpenCodeConfigAsync(m, sm) { ok, err ->
                    MiloToast.show(ctx, if (ok) L("已更新 OpenCode 模型配置", "Updated OpenCode model config") else (err ?: L("保存失败", "Save failed")))
                }
                dialog.dismiss()
            }

            card.addView(
                buildActionRow(
                    context = ctx,
                    cancelLabel = L("取消", "Cancel"),
                    confirmLabel = L("保存", "Save"),
                    isDestructive = false,
                    onCancel = { dialog.dismiss() },
                    onConfirm = saveAction,
                ),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = ctx.dp(12f)
                },
            )
            modelInput
        }
    }

    fun showProjectGitDialog(context: Context, project: ProjectItem) {
        showModalCard(
            context = context,
            hasTextInput = true,
            title = "Git · ${project.name}",
        ) { ctx, dialog, card ->
            val p = AppStore.palette
            val statusBox = TextView(ctx).apply {
                text = L("正在读取宿主机 Git 状态…", "Loading host Git status…")
                textSize = 12.5f
                typeface = android.graphics.Typeface.MONOSPACE
                setTextColor(p.textSecondary)
                setPadding(ctx.dp(12f), ctx.dp(10f), ctx.dp(12f), ctx.dp(10f))
                background = roundedBg(p.bgElevated, ctx.dpF(12f))
            }
            val (msgWrap, msgInput) = buildInputField(
                context = ctx,
                label = L("提交说明 / 分支名称", "Commit Message / Branch Name"),
                initialText = "",
                hintText = L("输入 commit message 或新分支名", "Enter commit message or new branch"),
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_DONE,
            )

            fun reloadGit() {
                AppStore.fetchGitStatusAsync(project.id) { gs ->
                    if (gs == null) {
                        statusBox.text = L(
                            "未能读取 Git 状态（请确认宿主机已连接且目录为 Git 仓库）",
                            "Failed to read Git status (check host connection & Git repository)",
                        )
                        return@fetchGitStatusAsync
                    }
                    statusBox.text = buildString {
                        appendLine(L("分支：${gs.branch} (↑${gs.ahead} / ↓${gs.behind})", "Branch: ${gs.branch} (↑${gs.ahead} / ↓${gs.behind})"))
                        appendLine(
                            L(
                                "工作区：${if (gs.dirtyCount == 0) "干净" else "${gs.dirtyCount} 处本地未提交变更"}",
                                "Working tree: ${if (gs.dirtyCount == 0) "clean" else "${gs.dirtyCount} uncommitted changes"}",
                            ),
                        )
                        if (gs.branches.isNotEmpty()) {
                            appendLine(L("分支列表：${gs.branches.take(6).joinToString(" · ")}", "Branches: ${gs.branches.take(6).joinToString(" · ")}"))
                        }
                    }.trim()
                }
            }
            reloadGit()

            val opRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            opRow.addView(
                TextView(ctx).apply {
                    text = L("切换/建分支", "Branch")
                    textSize = 12.5f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                    gravity = Gravity.CENTER
                    setPadding(ctx.dp(10f), ctx.dp(10f), ctx.dp(10f), ctx.dp(10f))
                    background = roundedBg(p.bgElevated, ctx.dpF(11f))
                    setOnClickListener {
                        val b = msgInput.text?.toString()?.trim().orEmpty()
                        if (b.isBlank()) {
                            MiloToast.show(ctx, L("请先在输入框填写分支名", "Enter a branch name first"))
                            return@setOnClickListener
                        }
                        AppStore.checkoutGitBranchAsync(project.id, b, true) { ok, info ->
                            MiloToast.show(ctx, if (ok) L("已切换至 $b", "Switched to $b") else MiloL10n.localize(info))
                            reloadGit()
                        }
                    }
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = ctx.dp(6f) },
            )
            opRow.addView(
                TextView(ctx).apply {
                    text = "Commit"
                    textSize = 12.5f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                    gravity = Gravity.CENTER
                    setPadding(ctx.dp(10f), ctx.dp(10f), ctx.dp(10f), ctx.dp(10f))
                    background = roundedBg(p.bgElevated, ctx.dpF(11f))
                    setOnClickListener {
                        val m = msgInput.text?.toString()?.trim().ifNullOrBlank { "chore: sync workspace changes" }
                        AppStore.commitGitChangesAsync(project.id, m, false) { ok, info ->
                            MiloToast.show(ctx, if (ok) L("已提交变更", "Changes committed") else MiloL10n.localize(info))
                            reloadGit()
                        }
                    }
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = ctx.dp(6f) },
            )
            opRow.addView(
                TextView(ctx).apply {
                    text = L("提交并推送", "Commit & Push")
                    textSize = 12.5f
                    typeface = fontMedium
                    setTextColor(p.bgSurface)
                    gravity = Gravity.CENTER
                    setPadding(ctx.dp(10f), ctx.dp(10f), ctx.dp(10f), ctx.dp(10f))
                    background = roundedBg(p.textPrimary, ctx.dpF(11f))
                    setOnClickListener {
                        val m = msgInput.text?.toString()?.trim().ifNullOrBlank { "feat: sync mobile updates" }
                        AppStore.commitGitChangesAsync(project.id, m, true) { ok, info ->
                            MiloToast.show(ctx, if (ok) L("已提交并推送远端", "Committed and pushed") else MiloL10n.localize(info))
                            reloadGit()
                        }
                    }
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f),
            )

            card.addView(statusBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(12f) })
            card.addView(msgWrap, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(12f) })
            card.addView(opRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(12f) })
            card.addView(
                TextView(ctx).apply {
                    text = L("关闭", "Close")
                    textSize = 13.5f
                    typeface = fontMedium
                    setTextColor(p.textSecondary)
                    gravity = Gravity.CENTER
                    setPadding(ctx.dp(12f), ctx.dp(10f), ctx.dp(12f), ctx.dp(10f))
                    background = roundedBg(p.bgElevated, ctx.dpF(12f))
                    setOnClickListener { dialog.dismiss() }
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
            msgInput
        }
    }

    private inline fun String?.ifNullOrBlank(defaultValue: () -> String): String =
        if (this == null || this.isBlank()) defaultValue() else this

    fun showProjectScriptsDialog(context: Context, project: ProjectItem) {
        showModalCard(
            context = context,
            hasTextInput = false,
            title = L("工作区脚本 · ${project.name}", "Workspace Scripts · ${project.name}"),
        ) { ctx, dialog, card ->
            val p = AppStore.palette
            val listCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            val loadingView = TextView(ctx).apply {
                text = L("正在扫描宿主机项目脚本…", "Scanning project scripts on host…")
                textSize = 13f
                typeface = fontRegular
                setTextColor(p.textMuted)
            }
            listCol.addView(loadingView)

            fun reload() {
                AppStore.listWorkspaceScriptsAsync(project.id) { scripts ->
                    listCol.removeAllViews()
                    if (scripts.isEmpty()) {
                        listCol.addView(
                            TextView(ctx).apply {
                                text = L(
                                    "未发现可用脚本（请检查 package.json / Makefile / go.mod）",
                                    "No scripts found (check package.json / Makefile / go.mod)",
                                )
                                textSize = 13f
                                typeface = fontRegular
                                setTextColor(p.textMuted)
                            },
                        )
                        return@listWorkspaceScriptsAsync
                    }
                    scripts.forEach { sc ->
                        val row = LinearLayout(ctx).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(ctx.dp(12f), ctx.dp(10f), ctx.dp(12f), ctx.dp(10f))
                            background = roundedBg(p.bgElevated, ctx.dpF(12f))
                        }
                        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                        col.addView(
                            TextView(ctx).apply {
                                text = sc.name
                                textSize = 13.5f
                                typeface = fontMedium
                                setTextColor(p.textPrimary)
                            },
                        )
                        col.addView(
                            TextView(ctx).apply {
                                text = "${sc.command} · ${if (sc.isRunning) L("运行中 (PID ${sc.pid})", "Running (PID ${sc.pid})") else L("已停止", "Stopped")}"
                                textSize = 11.5f
                                typeface = fontRegular
                                setTextColor(p.textMuted)
                            },
                        )
                        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = ctx.dp(8f) })
                        row.addView(
                            TextView(ctx).apply {
                                val running = sc.isRunning
                                text = if (running) L("停止", "Stop") else L("启动", "Start")
                                textSize = 12f
                                typeface = fontMedium
                                setTextColor(if (running) p.danger else p.bgSurface)
                                setPadding(ctx.dp(12f), ctx.dp(6f), ctx.dp(12f), ctx.dp(6f))
                                background = roundedBg(if (running) p.bgSurface else p.textPrimary, ctx.dpF(10f))
                                setOnClickListener {
                                    if (running) {
                                        AppStore.stopWorkspaceScriptAsync(project.id, sc.id) { reload() }
                                    } else {
                                        AppStore.startWorkspaceScriptAsync(project.id, sc.id) { _, msg ->
                                            MiloToast.show(ctx, msg.ifBlank { L("已启动 ${sc.name}", "Started ${sc.name}") }.let { MiloL10n.localize(it) })
                                            reload()
                                        }
                                    }
                                }
                            },
                        )
                        listCol.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(8f) })
                    }
                }
            }
            reload()

            card.addView(listCol, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(12f) })
            card.addView(
                TextView(ctx).apply {
                    text = L("关闭", "Close")
                    textSize = 13.5f
                    typeface = fontMedium
                    setTextColor(p.textSecondary)
                    gravity = Gravity.CENTER
                    setPadding(ctx.dp(12f), ctx.dp(10f), ctx.dp(12f), ctx.dp(10f))
                    background = roundedBg(p.bgElevated, ctx.dpF(12f))
                    setOnClickListener { dialog.dismiss() }
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
            null
        }
    }

    fun showProjectTerminalDialog(context: Context, project: ProjectItem) {
        showModalCard(
            context = context,
            hasTextInput = true,
            title = L("宿主机终端 · ${project.name}", "Host Terminal · ${project.name}"),
        ) { ctx, dialog, card ->
            val p = AppStore.palette
            val (cmdWrap, cmdInput) = buildInputField(
                context = ctx,
                label = L("在电脑工作目录执行的 Shell 命令", "Shell command to run in project directory"),
                initialText = "git status -s && ls -la",
                hintText = L("例如：go test ./... 或 swift test", "e.g. go test ./... or swift test"),
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_DONE,
            )
            val outCard = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(ctx.dp(12f), ctx.dp(10f), ctx.dp(12f), ctx.dp(10f))
                background = roundedBg(p.bgElevated, ctx.dpF(12f))
            }
            val elapsedTv = TextView(ctx).apply {
                textSize = 11.5f
                typeface = android.graphics.Typeface.MONOSPACE
                setTextColor(p.textMuted)
            }
            val elapsedRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                visibility = View.GONE
                addView(
                    ImageView(ctx).apply {
                        setImageDrawable(AppIconDrawable(AppIcon.CLOCK, p.textMuted, ctx.dpF(1.7f)))
                    },
                    LinearLayout.LayoutParams(ctx.dp(12f), ctx.dp(12f)).apply { marginEnd = ctx.dp(5f) },
                )
                addView(elapsedTv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            val outView = TextView(ctx).apply {
                text = L("命令输出将在此显示", "Command output will appear here")
                textSize = 12f
                typeface = android.graphics.Typeface.MONOSPACE
                setTextColor(p.textSecondary)
                setTextIsSelectable(true)
            }
            outCard.addView(elapsedRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(4f) })
            outCard.addView(outView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            var isRunningCmd = false
            val runCmdAction = {
                val cmd = cmdInput.text?.toString()?.trim().orEmpty()
                if (!isRunningCmd && cmd.isNotBlank()) {
                    isRunningCmd = true
                    elapsedRow.visibility = View.GONE
                    outView.text = L("正在宿主机执行…", "Running on host…")
                    outView.setTextColor(p.textSecondary)
                    AppStore.execHostTerminalAsync(project.id, cmd) { res ->
                        isRunningCmd = false
                        if (res == null) {
                            elapsedRow.visibility = View.GONE
                            outView.text = L("执行失败或宿主机未连接", "Execution failed or host disconnected")
                            outView.setTextColor(p.danger)
                        } else {
                            elapsedTv.text = "${res.second}ms"
                            elapsedRow.visibility = View.VISIBLE
                            outView.text = res.first.ifBlank { "(exit clean / empty output)" }
                            outView.setTextColor(p.textPrimary)
                        }
                    }
                }
            }
            cmdInput.setOnEditorActionListener { _, actionId, event ->
                val isDoneKey = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
                if (actionId == EditorInfo.IME_ACTION_DONE || isDoneKey) {
                    runCmdAction()
                    true
                } else false
            }
            card.addView(cmdWrap, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(10f) })
            card.addView(outCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(12f) })
            card.addView(
                buildActionRow(
                    context = ctx,
                    cancelLabel = L("关闭", "Close"),
                    confirmLabel = L("执行命令", "Run Command"),
                    isDestructive = false,
                    onCancel = { dialog.dismiss() },
                    onConfirm = runCmdAction,
                ),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
            cmdInput
        }
    }

    fun showTextValueEditorDialog(
        context: Context,
        title: String,
        fieldLabel: String,
        initialValue: String,
        hintText: String,
        presets: List<String> = emptyList(),
        confirmLabel: String = L("保存", "Save"),
        multiLine: Boolean = false,
        onConfirm: (String) -> Unit,
    ) {
        val p = AppStore.palette
        showModalCard(
            context = context,
            hasTextInput = true,
            title = title,
        ) { ctx, dialog, card ->
            val (inputWrap, inputEdit) = buildInputField(
                context = ctx,
                label = fieldLabel,
                initialText = initialValue,
                hintText = hintText,
                multiLine = multiLine,
                imeOptions = if (multiLine) EditorInfo.IME_FLAG_NO_EXTRACT_UI else EditorInfo.IME_ACTION_DONE,
            )
            inputEdit.setSelection(inputEdit.text?.length ?: 0)
            card.addView(
                inputWrap,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )

            if (presets.isNotEmpty()) {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                presets.forEachIndexed { idx, preset ->
                    val pill = TextView(ctx).apply {
                        text = preset
                        textSize = 11.5f
                        typeface = fontMedium
                        setTextColor(p.textSecondary)
                        background = roundedBg(
                            fillColor = p.bgElevated,
                            radiusPx = ctx.dpF(10f),
                            strokeWidthPx = ctx.dp(0.5f).coerceAtLeast(1),
                            strokeColor = p.border,
                        )
                        setPadding(ctx.dp(10f), ctx.dp(5.5f), ctx.dp(10f), ctx.dp(5.5f))
                        setOnClickListener {
                            inputEdit.setText(preset)
                            inputEdit.setSelection(preset.length)
                        }
                    }
                    row.addView(
                        pill,
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply {
                            if (idx > 0) marginStart = ctx.dp(6f)
                        },
                    )
                }
                val scroller = HorizontalScrollView(ctx).apply {
                    isHorizontalScrollBarEnabled = false
                    addView(row)
                }
                card.addView(
                    scroller,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        topMargin = ctx.dp(10f)
                    },
                )
            }

            val submitAction = {
                val value = inputEdit.text?.toString().orEmpty()
                dialog.dismiss()
                onConfirm(value)
            }
            inputEdit.setOnEditorActionListener { _, actionId, event ->
                val isDoneKey = !multiLine && event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
                if ((!multiLine && actionId == EditorInfo.IME_ACTION_DONE) || isDoneKey) {
                    submitAction()
                    true
                } else {
                    false
                }
            }

            card.addView(
                buildActionRow(
                    context = ctx,
                    cancelLabel = L("取消", "Cancel"),
                    confirmLabel = confirmLabel,
                    isDestructive = false,
                    onCancel = {
                        dialog.dismiss()
                    },
                    onConfirm = submitAction,
                ),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = ctx.dp(20f)
                },
            )
            inputEdit
        }
    }

    fun showScheduledTaskEditor(
        context: Context,
        existing: ScheduledTaskItem? = null,
        preselectedSessionId: String? = null,
        onSave: (title: String, prompt: String, cadence: TaskRepeatCadence, timeLabel: String, targetSessionId: String?) -> Unit,
    ) {
        val p = AppStore.palette
        showModalCard(
            context = context,
            hasTextInput = true,
            title = if (existing == null) L("新建定时任务", "New Scheduled Task") else L("编辑定时任务", "Edit Scheduled Task"),
        ) { ctx, dialog, card ->
            val (titleWrap, titleInput) = buildInputField(
                context = ctx,
                label = L("任务名称", "Task Name"),
                initialText = existing?.title.orEmpty(),
                hintText = L("例如：早间科技简报", "e.g. Morning Tech Brief"),
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_NEXT,
            )
            val (promptWrap, promptInput) = buildInputField(
                context = ctx,
                label = L("执行指令", "Prompt"),
                initialText = existing?.prompt.orEmpty(),
                hintText = L("到点后自动执行的指令内容…", "Prompt to run automatically on schedule…"),
                multiLine = true,
                imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI,
            )

            // Bound conversation selector (exclude child subagents & empty dedicated task placeholders)
            val preferredId = preselectedSessionId ?: existing?.sessionId ?: AppStore.activeSession().id
            val activeSessions = AppStore.sessions.filter { sess ->
                !sess.isArchived &&
                    sess.parentSessionId == null &&
                    (sess.messages.isNotEmpty() || sess.id == preferredId || AppStore.scheduledTasks.none { t -> t.sessionId == sess.id })
            }
            val orderedSessions = activeSessions.sortedBy { if (it.id == preferredId) 0 else 1 }
            var selectedSessionKey: String = if (orderedSessions.any { it.id == preferredId }) {
                preferredId
            } else {
                NEW_SESSION_KEY
            }

            val sessionRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val sessionPillViews = mutableListOf<Pair<String, TextView>>()
            fun refreshSessionPills() {
                sessionPillViews.forEach { (key, tv) ->
                    val active = key == selectedSessionKey
                    tv.background = roundedBg(
                        fillColor = if (active) p.textPrimary else p.bgElevated,
                        radiusPx = ctx.dpF(12f),
                        strokeWidthPx = if (active) 0 else ctx.dp(0.5f).coerceAtLeast(1),
                        strokeColor = p.border,
                    )
                    tv.setTextColor(if (active) p.bgSurface else p.textSecondary)
                }
            }

            val sessionChoices = buildList<Pair<String, String>> {
                orderedSessions.forEach { sess ->
                    val proj = sess.projectId?.let { pid -> AppStore.projects.firstOrNull { it.id == pid } }
                    val prefix = proj?.let { "${it.name} · " } ?: ""
                    val rawName = "${prefix}${sess.title}"
                    val display = if (rawName.length > 16) rawName.take(16) + "…" else rawName
                    add(sess.id to display)
                }
                add(NEW_SESSION_KEY to L("+ 新建独立对话", "+ New Standalone Chat"))
            }
            sessionChoices.forEachIndexed { idx, (key, label) ->
                val tv = TextView(ctx).apply {
                    text = label
                    textSize = 12f
                    typeface = fontMedium
                    setPadding(ctx.dp(10.5f), ctx.dp(6.5f), ctx.dp(10.5f), ctx.dp(6.5f))
                    setOnClickListener {
                        selectedSessionKey = key
                        refreshSessionPills()
                    }
                }
                sessionPillViews.add(key to tv)
                sessionRow.addView(
                    tv,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (idx > 0) marginStart = ctx.dp(7f)
                    },
                )
            }
            refreshSessionPills()

            val sessionLabel = TextView(ctx).apply {
                text = L("所属对话", "Target Chat")
                textSize = 12.5f
                typeface = fontMedium
                setTextColor(p.textSecondary)
            }
            val sessionScroller = HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                addView(sessionRow)
            }

            val (timeWrap, timeInput) = buildInputField(
                context = ctx,
                label = L("执行时间", "Run Time"),
                initialText = existing?.timeLabel ?: "08:30",
                hintText = L("例如 08:30", "e.g. 08:30"),
                multiLine = false,
                imeOptions = EditorInfo.IME_ACTION_DONE,
            )

            // Cadence selector
            var selectedCadence = existing?.cadence ?: TaskRepeatCadence.DAILY
            val pillRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val pillViews = mutableListOf<Pair<TaskRepeatCadence, TextView>>()
            fun refreshCadencePills() {
                pillViews.forEach { (cad, tv) ->
                    val active = cad == selectedCadence
                    tv.background = roundedBg(
                        fillColor = if (active) p.textPrimary else p.bgElevated,
                        radiusPx = ctx.dpF(12f),
                        strokeWidthPx = if (active) 0 else ctx.dp(0.5f).coerceAtLeast(1),
                        strokeColor = p.border,
                    )
                    tv.setTextColor(if (active) p.bgSurface else p.textSecondary)
                }
                timeWrap.visibility = if (selectedCadence == TaskRepeatCadence.FOUR_HOURS) View.GONE else View.VISIBLE
            }
            TaskRepeatCadence.entries.forEachIndexed { idx, cadence ->
                val tv = TextView(ctx).apply {
                    text = cadence.label
                    textSize = 12.5f
                    typeface = fontMedium
                    setPadding(ctx.dp(11f), ctx.dp(6.5f), ctx.dp(11f), ctx.dp(6.5f))
                    setOnClickListener {
                        selectedCadence = cadence
                        refreshCadencePills()
                    }
                }
                pillViews.add(cadence to tv)
                pillRow.addView(
                    tv,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (idx > 0) marginStart = ctx.dp(7f)
                    },
                )
            }
            refreshCadencePills()

            val cadenceLabel = TextView(ctx).apply {
                text = L("重复周期", "Repeat")
                textSize = 12.5f
                typeface = fontMedium
                setTextColor(p.textSecondary)
            }
            val cadenceScroller = HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                addView(pillRow)
            }

            card.addView(
                titleWrap,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = ctx.dp(12f)
                },
            )
            card.addView(
                promptWrap,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = ctx.dp(12f)
                },
            )
            card.addView(
                sessionLabel,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = ctx.dp(6f)
                },
            )
            card.addView(
                sessionScroller,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = ctx.dp(12f)
                },
            )
            card.addView(
                cadenceLabel,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = ctx.dp(6f)
                },
            )
            card.addView(
                cadenceScroller,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = ctx.dp(12f)
                },
            )
            card.addView(timeWrap)

            val submitAction = {
                val cleanPrompt = promptInput.text?.toString()?.trim().orEmpty()
                val rawTime = timeInput.text?.toString()?.trim()?.replace('：', ':')?.ifEmpty { "08:30" } ?: "08:30"
                val parsedTime = if (selectedCadence == TaskRepeatCadence.FOUR_HOURS) {
                    "08:30"
                } else {
                    val parts = rawTime.split(':')
                    val hour = parts.getOrNull(0)?.toIntOrNull()
                    val minute = parts.getOrNull(1)?.toIntOrNull()
                    if (parts.size == 2 && hour != null && minute != null && hour in 0..23 && minute in 0..59) {
                        "%02d:%02d".format(hour, minute)
                    } else {
                        null
                    }
                }
                if (cleanPrompt.isEmpty()) {
                    HapticsEngine.destructiveWarning(card)
                    MiloToast.show(ctx, L("请输入定时执行指令", "Please enter a prompt for the scheduled task"))
                } else if (parsedTime == null) {
                    HapticsEngine.destructiveWarning(card)
                    MiloToast.show(ctx, L("请输入有效时间（格式如 08:30）", "Enter a valid time (e.g. 08:30)"))
                } else {
                    val cleanTitle = titleInput.text?.toString()?.trim().orEmpty()
                    val resolvedTargetId = if (selectedSessionKey == NEW_SESSION_KEY) null else selectedSessionKey
                    dialog.dismiss()
                    onSave(cleanTitle, cleanPrompt, selectedCadence, parsedTime, resolvedTargetId)
                }
            }

            titleInput.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_NEXT) {
                    promptInput.requestFocus()
                    true
                } else {
                    false
                }
            }
            timeInput.setOnEditorActionListener { _, actionId, event ->
                val isDoneKey = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
                if (actionId == EditorInfo.IME_ACTION_DONE || isDoneKey) {
                    submitAction()
                    true
                } else {
                    false
                }
            }

            card.addView(
                buildActionRow(
                    context = ctx,
                    cancelLabel = L("取消", "Cancel"),
                    confirmLabel = if (existing == null) L("创建", "Create") else L("保存", "Save"),
                    isDestructive = false,
                    onCancel = {
                        dialog.dismiss()
                    },
                    onConfirm = submitAction,
                ),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = ctx.dp(18f)
                },
            )
            titleInput
        }
    }

    private fun buildInputField(
        context: Context,
        label: String,
        initialText: String,
        hintText: String,
        multiLine: Boolean,
        imeOptions: Int,
    ): Pair<LinearLayout, EditText> {
        val p = AppStore.palette
        val strokeIdle = context.dp(0.5f).coerceAtLeast(1)
        val strokeFocused = context.dp(1.2f).coerceAtLeast(1)
        val boxBg: GradientDrawable = roundedBg(
            fillColor = p.bgElevated,
            radiusPx = context.dpF(14f),
            strokeWidthPx = strokeIdle,
            strokeColor = p.border,
        )

        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        wrapper.addView(
            TextView(context).apply {
                text = label
                textSize = 12.5f
                typeface = fontMedium
                setTextColor(p.textSecondary)
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = context.dp(6f)
            },
        )

        val inputBox = FrameLayout(context).apply {
            background = boxBg
            setPadding(context.dp(14f), context.dp(10f), context.dp(14f), context.dp(10f))
        }
        val edit = EditText(context).apply {
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                isAutoHandwritingEnabled = false
            }
            setText(initialText)
            setSelection(text?.length ?: 0)
            hint = hintText
            textSize = 14.5f
            typeface = fontRegular
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            background = null
            setPadding(0, 0, 0, 0)
            this.imeOptions = imeOptions
            if (multiLine) {
                isSingleLine = false
                minLines = 2
                maxLines = 4
                gravity = Gravity.TOP or Gravity.START
                inputType = InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            } else {
                isSingleLine = true
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            }
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    boxBg.setStroke(strokeFocused, p.textPrimary)
                } else {
                    boxBg.setStroke(strokeIdle, p.border)
                }
            }
        }
        inputBox.addView(
            edit,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        wrapper.addView(
            inputBox,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        return wrapper to edit
    }

    fun showSingleChoiceDialog(
        context: Context,
        title: String,
        options: List<Pair<String, String>>,
        selectedIndex: Int,
        onSelected: (Int) -> Unit,
    ) {
        showModalCard(
            context = context,
            hasTextInput = false,
            title = title,
        ) { ctx, dialog, card ->
            val p = AppStore.palette
            options.forEachIndexed { idx, (label, description) ->
                val active = idx == selectedIndex
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundedBg(
                        fillColor = if (active) p.accentSoft else p.bgElevated,
                        radiusPx = ctx.dpF(14f),
                        strokeWidthPx = ctx.dp(if (active) 1f else 0.5f).coerceAtLeast(1),
                        strokeColor = if (active) p.accent else p.border,
                    )
                    setPadding(ctx.dp(14f), ctx.dp(11f), ctx.dp(14f), ctx.dp(11f))
                    setOnClickListener {
                        dialog.dismiss()
                        onSelected(idx)
                    }
                }
                val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                textCol.addView(
                    TextView(ctx).apply {
                        text = label
                        textSize = 14f
                        typeface = if (active) fontSemibold else fontMedium
                        setTextColor(p.textPrimary)
                    },
                )
                if (description.isNotBlank()) {
                    textCol.addView(
                        TextView(ctx).apply {
                            text = description
                            textSize = 12f
                            typeface = fontRegular
                            setTextColor(p.textSecondary)
                        },
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { topMargin = ctx.dp(2f) },
                    )
                }
                row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                if (active) {
                    row.addView(
                        ImageView(ctx).apply {
                            layoutParams = LinearLayout.LayoutParams(ctx.dp(16f), ctx.dp(16f)).apply {
                                marginStart = ctx.dp(10f)
                            }
                            setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.accent, ctx.dpF(2.1f)))
                        },
                    )
                }
                card.addView(
                    row,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (idx < options.lastIndex) bottomMargin = ctx.dp(8f)
                    },
                )
            }
            val cancelBtn = TextView(ctx).apply {
                text = L("取消", "Cancel")
                textSize = 14f
                typeface = fontMedium
                gravity = Gravity.CENTER
                setTextColor(p.textSecondary)
                background = roundedBg(p.bgElevated, ctx.dpF(14f))
                setPadding(ctx.dp(12f), ctx.dp(11.5f), ctx.dp(12f), ctx.dp(11.5f))
                setOnClickListener {
                    dialog.dismiss()
                }
            }
            card.addView(
                cancelBtn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = ctx.dp(14f) },
            )
            null
        }
    }

    private fun buildActionRow(
        context: Context,
        cancelLabel: String,
        confirmLabel: String,
        isDestructive: Boolean,
        onCancel: () -> Unit,
        onConfirm: () -> Unit,
    ): LinearLayout {
        val p = AppStore.palette
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val cancelBtn = TextView(context).apply {
            text = cancelLabel
            textSize = 14f
            typeface = fontMedium
            gravity = Gravity.CENTER
            setTextColor(p.textSecondary)
            background = roundedBg(p.bgElevated, context.dpF(14f))
            setPadding(context.dp(12f), context.dp(11.5f), context.dp(12f), context.dp(11.5f))
            applyPressFeedback(p, cornerRadiusDp = 14f)
            setOnClickListener { onCancel() }
        }
        val confirmBg = if (isDestructive) p.danger else p.textPrimary
        val confirmTextColor = if (isDestructive) 0xFFFFFFFF.toInt() else p.bgSurface
        val confirmBtn = TextView(context).apply {
            text = confirmLabel
            textSize = 14f
            typeface = fontSemibold
            gravity = Gravity.CENTER
            setTextColor(confirmTextColor)
            background = roundedBg(confirmBg, context.dpF(14f))
            setPadding(context.dp(12f), context.dp(11.5f), context.dp(12f), context.dp(11.5f))
            applyPressFeedback(p, cornerRadiusDp = 14f, onDarkSurface = isDestructive || !p.isDark)
            setOnClickListener { onConfirm() }
        }
        row.addView(
            cancelBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(10f)
            },
        )
        row.addView(
            confirmBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        return row
    }

    fun showCustomBubbleColorDialog(
        context: Context,
        initialColor: Int,
        onColorSelected: (Int) -> Unit,
    ) {
        showModalCard(
            context = context,
            hasTextInput = true,
            title = L("自定义主题颜色", "Custom Theme Color"),
        ) { ctx, dialog, card ->
            val p = AppStore.palette
            val hsv = floatArrayOf(220f, 0.78f, 0.85f)
            Color.colorToHSV(initialColor or 0xFF000000.toInt(), hsv)

            val previewCanvas = FrameLayout(ctx).apply {
                setPadding(ctx.dp(14f), ctx.dp(14f), ctx.dp(14f), ctx.dp(14f))
                background = roundedBg(
                    fillColor = p.bgChat,
                    radiusPx = ctx.dpF(16f),
                    strokeWidthPx = ctx.dp(0.6f).coerceAtLeast(1),
                    strokeColor = p.borderStrong,
                )
            }
            val previewBubble = TextView(ctx).apply {
                text = L("主题颜色实时效果", "Live theme color preview")
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = fontRegular
                setPadding(ctx.dp(15f), ctx.dp(10f), ctx.dp(15f), ctx.dp(10f))
            }
            previewCanvas.addView(
                previewBubble,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.END or Gravity.CENTER_VERTICAL,
                ),
            )
            card.addView(
                previewCanvas,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = ctx.dp(14f) },
            )

            class HsvSliderBar(
                private val gradientSupplier: () -> IntArray,
                private val onFraction: (Float) -> Unit,
            ) : View(ctx) {
                var progress: Float = 0f
                    set(value) {
                        field = value.coerceIn(0f, 1f)
                        invalidate()
                    }
                private var lastW = 0
                private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
                private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = ctx.dpF(0.75f)
                    color = p.borderStrong
                }
                private val thumbFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
                private val thumbRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = ctx.dpF(2f)
                    color = 0xFF0D0D0D.toInt()
                }

                fun refreshShader() {
                    if (lastW <= 0) return
                    val colors = gradientSupplier()
                    val pad = ctx.dpF(10f)
                    fillPaint.shader = LinearGradient(
                        pad,
                        0f,
                        (lastW - pad).coerceAtLeast(pad + 1f),
                        0f,
                        colors,
                        null,
                        Shader.TileMode.CLAMP,
                    )
                    invalidate()
                }

                override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                    super.onSizeChanged(w, h, oldw, oldh)
                    lastW = w
                    refreshShader()
                }

                override fun onDraw(canvas: Canvas) {
                    super.onDraw(canvas)
                    if (width <= 0 || height <= 0) return
                    val pad = ctx.dpF(10f)
                    val trackH = ctx.dpF(16f)
                    val top = (height - trackH) * 0.5f
                    val right = (width - pad).coerceAtLeast(pad + 1f)
                    val r = trackH * 0.5f
                    canvas.drawRoundRect(pad, top, right, top + trackH, r, r, fillPaint)
                    canvas.drawRoundRect(pad, top, right, top + trackH, r, r, borderPaint)
                    val cx = pad + (right - pad) * progress
                    val cy = height * 0.5f
                    val thumbR = ctx.dpF(9f)
                    canvas.drawCircle(cx, cy, thumbR, thumbFill)
                    canvas.drawCircle(cx, cy, thumbR, thumbRing)
                }

                override fun onTouchEvent(event: MotionEvent): Boolean {
                    val pad = ctx.dpF(10f)
                    val span = (width - pad * 2f).coerceAtLeast(1f)
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                            parent?.requestDisallowInterceptTouchEvent(true)
                            val frac = ((event.x - pad) / span).coerceIn(0f, 1f)
                            progress = frac
                            onFraction(frac)
                            return true
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            parent?.requestDisallowInterceptTouchEvent(false)
                            return true
                        }
                    }
                    return super.onTouchEvent(event)
                }
            }

            lateinit var hueBar: HsvSliderBar
            lateinit var satBar: HsvSliderBar
            lateinit var valBar: HsvSliderBar
            lateinit var hexInput: EditText
            var suppressHexSync = false

            fun syncUi(updateHexText: Boolean) {
                val color = Color.HSVToColor(hsv)
                val fg = computeContrastingBubbleTextColor(color)
                previewBubble.setTextColor(fg)
                previewBubble.background = if (bubbleNeedsContrastOutline(color, p.bgChat)) {
                    roundedBg(color, ctx.dpF(18f), ctx.dp(0.8f).coerceAtLeast(1), p.borderStrong)
                } else {
                    roundedBg(color, ctx.dpF(18f))
                }
                hueBar.progress = (hsv[0] / 360f).coerceIn(0f, 1f)
                satBar.progress = hsv[1].coerceIn(0f, 1f)
                valBar.progress = hsv[2].coerceIn(0f, 1f)
                satBar.refreshShader()
                valBar.refreshShader()
                if (updateHexText) {
                    suppressHexSync = true
                    val hexStr = formatBubbleHexColor(color)
                    hexInput.setText(hexStr)
                    hexInput.setSelection(hexStr.length)
                    suppressHexSync = false
                }
            }

            hueBar = HsvSliderBar(
                gradientSupplier = {
                    intArrayOf(
                        0xFFFF0000.toInt(),
                        0xFFFFFF00.toInt(),
                        0xFF00FF00.toInt(),
                        0xFF00FFFF.toInt(),
                        0xFF0000FF.toInt(),
                        0xFFFF00FF.toInt(),
                        0xFFFF0000.toInt(),
                    )
                },
                onFraction = { f ->
                    hsv[0] = (f * 360f).coerceIn(0f, 360f)
                    syncUi(updateHexText = true)
                },
            )
            satBar = HsvSliderBar(
                gradientSupplier = {
                    intArrayOf(
                        Color.HSVToColor(floatArrayOf(hsv[0], 0f, hsv[2])),
                        Color.HSVToColor(floatArrayOf(hsv[0], 1f, hsv[2])),
                    )
                },
                onFraction = { f ->
                    hsv[1] = f.coerceIn(0f, 1f)
                    syncUi(updateHexText = true)
                },
            )
            valBar = HsvSliderBar(
                gradientSupplier = {
                    intArrayOf(
                        0xFF000000.toInt(),
                        Color.HSVToColor(floatArrayOf(hsv[0], hsv[1], 1f)),
                    )
                },
                onFraction = { f ->
                    hsv[2] = f.coerceIn(0f, 1f)
                    syncUi(updateHexText = true)
                },
            )

            fun addSliderBlock(label: String, bar: View) {
                card.addView(
                    TextView(ctx).apply {
                        text = label
                        textSize = 11.5f
                        typeface = fontMedium
                        setTextColor(p.textSecondary)
                    },
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = ctx.dp(2f) },
                )
                card.addView(
                    bar,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        ctx.dp(30f),
                    ).apply { bottomMargin = ctx.dp(8f) },
                )
            }
            addSliderBlock(L("色相", "Hue"), hueBar)
            addSliderBlock(L("饱和度", "Saturation"), satBar)
            addSliderBlock(L("明度", "Brightness"), valBar)

            val hexRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            hexRow.addView(
                TextView(ctx).apply {
                    text = L("色值 Hex", "Hex")
                    textSize = 13f
                    typeface = fontMedium
                    setTextColor(p.textSecondary)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = ctx.dp(10f) },
            )
            hexInput = EditText(ctx).apply {
                if (android.os.Build.VERSION.SDK_INT >= 34) {
                    isAutoHandwritingEnabled = false
                }
                hint = "#171717"
                textSize = 14f
                typeface = fontMedium
                isSingleLine = true
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                filters = arrayOf(InputFilter.LengthFilter(7))
                setTextColor(p.textPrimary)
                setHintTextColor(p.textMuted)
                setPadding(ctx.dp(12f), ctx.dp(9f), ctx.dp(12f), ctx.dp(9f))
                background = roundedBg(p.bgElevated, ctx.dpF(12f), ctx.dp(0.6f).coerceAtLeast(1), p.borderStrong)
                addTextChangedListener(
                    object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                        override fun afterTextChanged(s: Editable?) {
                            if (suppressHexSync) return
                            val parsed = parseBubbleHexColor(s?.toString().orEmpty()) ?: return
                            Color.colorToHSV(parsed, hsv)
                            syncUi(updateHexText = false)
                        }
                    },
                )
            }
            hexRow.addView(hexInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(
                hexRow,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = ctx.dp(2f)
                    bottomMargin = ctx.dp(14f)
                },
            )

            syncUi(updateHexText = true)

            card.addView(
                buildActionRow(
                    context = ctx,
                    cancelLabel = L("取消", "Cancel"),
                    confirmLabel = L("应用颜色", "Apply Color"),
                    isDestructive = false,
                    onCancel = {
                        dialog.dismiss()
                    },
                    onConfirm = {
                        val chosen = parseBubbleHexColor(hexInput.text?.toString().orEmpty())
                            ?: Color.HSVToColor(hsv)
                        onColorSelected(chosen)
                        dialog.dismiss()
                    },
                ),
            )
            null
        }
    }

    private fun showModalCard(
        context: Context,
        hasTextInput: Boolean,
        title: String,
        populateBody: (ctx: Activity, dialog: AnimatedModalDialog, card: LinearLayout) -> EditText?,
    ) {
        val activity = context.findActivity() ?: return
        if (activity.isFinishing || activity.isDestroyed) return

        val p = AppStore.palette
        val maxScrimAlpha = if (p.isDark) 0.44f else 0.22f

        val root = FrameLayout(activity).apply {
            clipChildren = false
            clipToPadding = false
        }
        lateinit var dialog: AnimatedModalDialog
        val scrimView = View(activity).apply {
            setBackgroundColor(0xFF000000.toInt())
            alpha = 0f
            setOnClickListener { dialog.dismiss() }
        }
        root.addView(
            scrimView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        val scrollHost = ScrollView(activity).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
        }
        val centerBox = FrameLayout(activity).apply {
            clipChildren = false
            clipToPadding = false
            setOnClickListener { dialog.dismiss() }
        }

        val screenW = activity.resources.displayMetrics.widthPixels
        val cardWidthPx = min(
            activity.dp(328f),
            (screenW - activity.dp(32f)).coerceAtLeast(activity.dp(240f)),
        )
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            background = roundedBg(
                fillColor = p.bgSurface,
                radiusPx = activity.dpF(MiloRadius.DIALOG),
                strokeWidthPx = activity.dp(0.5f).coerceAtLeast(1),
                strokeColor = p.borderStrong,
            )
            setPadding(activity.dp(20f), activity.dp(20f), activity.dp(20f), activity.dp(18f))
            alpha = 0f
            scaleX = 0.88f
            scaleY = 0.88f
        }
        applySoftShadow(card, 20f)

        card.addView(
            TextView(activity).apply {
                text = title
                textSize = MiloTypography.TITLE
                typeface = fontSemibold
                setTextColor(p.textPrimary)
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = activity.dp(14f)
            },
        )

        dialog = AnimatedModalDialog(activity, hasTextInput, root)
        val focusTarget = populateBody(activity, dialog, card)

        centerBox.addView(
            card,
            FrameLayout.LayoutParams(cardWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
                topMargin = activity.dp(16f)
                bottomMargin = activity.dp(16f)
            },
        )
        scrollHost.addView(
            centerBox,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        root.addView(
            scrollHost,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sys = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime(),
            )
            scrollHost.setPadding(sys.left, sys.top, sys.right, sys.bottom)
            insets
        }

        dialog.bindMotionViews(
            card = card,
            scrimView = scrimView,
            maxScrimAlpha = maxScrimAlpha,
            focusTarget = focusTarget,
        )
        activeDialogs.add(dialog)
        dialog.show()
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext?.findActivity()
        else -> null
    }

    private class AnimatedModalDialog(
        context: Context,
        private val hasTextInput: Boolean,
        private val rootView: View,
    ) : ComponentDialog(context) {

        private var cardView: View? = null
        private var scrimView: View? = null
        private var maxScrimAlpha: Float = 0.22f
        private var focusTarget: EditText? = null
        private var dismissing = false
        private var openSpring: ChoreographerSpringAnimator? = null
        private var closeAnimator: ValueAnimator? = null
        private var currentProgress = 0f

        fun bindMotionViews(
            card: View,
            scrimView: View,
            maxScrimAlpha: Float,
            focusTarget: EditText?,
        ) {
            this.cardView = card
            this.scrimView = scrimView
            this.maxScrimAlpha = maxScrimAlpha
            this.focusTarget = focusTarget
        }

        override fun onCreate(savedInstanceState: Bundle?) {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            super.onCreate(savedInstanceState)
            setContentView(rootView)
            setCanceledOnTouchOutside(true)
            window?.let { win ->
                WindowCompat.setDecorFitsSystemWindows(win, false)
                win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                @Suppress("DEPRECATION")
                val adjustMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                val softMode = if (hasTextInput) {
                    adjustMode or WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                } else {
                    adjustMode or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                }
                win.setSoftInputMode(softMode)
                DisplayRefreshRateHelper.applyPeakRefreshRate(win, context, rootView)
            }
            onBackPressedDispatcher.addCallback(
                this,
                object : OnBackPressedCallback(true) {
                    override fun handleOnBackPressed() {
                        dismiss()
                    }
                },
            )
        }

        override fun show() {
            super.show()
            val card = cardView ?: return
            val scrim = scrimView ?: return
            val spring = ChoreographerSpringAnimator(
                stiffness = MiloMotion.SPRING_SNAPPY_STIFFNESS,
                dampingRatio = MiloMotion.SPRING_SNAPPY_DAMPING,
                onUpdate = { pos ->
                    val t = (pos / MiloMotion.SPRING_NORM_SCALE).coerceIn(0f, 1.05f)
                    currentProgress = t.coerceIn(0f, 1f)
                    val scale = 0.88f + 0.12f * t
                    card.scaleX = scale
                    card.scaleY = scale
                    card.alpha = (t * 1.35f).coerceIn(0f, 1f)
                    scrim.alpha = maxScrimAlpha * currentProgress
                },
                onSettle = {
                    currentProgress = 1f
                    card.scaleX = 1f
                    card.scaleY = 1f
                    card.alpha = 1f
                    scrim.alpha = maxScrimAlpha
                },
            )
            openSpring = spring
            if (ValueAnimator.areAnimatorsEnabled()) {
                spring.animateTo(0f, MiloMotion.SPRING_NORM_SCALE)
            } else {
                spring.snapTo(MiloMotion.SPRING_NORM_SCALE)
            }

            focusTarget?.let { edit ->
                edit.requestFocus()
                edit.post {
                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
                }
            }
        }

        override fun cancel() {
            dismiss()
        }

        override fun dismiss() {
            if (dismissing) return
            val card = cardView
            val scrim = scrimView
            if (card == null || scrim == null || !isShowing) {
                activeDialogs.remove(this)
                super.dismiss()
                return
            }
            dismissing = true
            openSpring?.stop()
            focusTarget?.let { edit ->
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(edit.windowToken, 0)
            }
            val startT = currentProgress.coerceIn(0f, 1f)
            if (startT <= 0.001f || !ValueAnimator.areAnimatorsEnabled()) {
                activeDialogs.remove(this)
                super.dismiss()
                return
            }
            closeAnimator = ValueAnimator.ofFloat(startT, 0f).apply {
                duration = MiloMotion.QUICK_MS
                interpolator = MiloMotion.EASE_OUT
                addUpdateListener { va ->
                    val norm = (va.animatedValue as Float).coerceIn(0f, 1f)
                    currentProgress = norm
                    val scale = 0.90f + 0.10f * norm
                    card.scaleX = scale
                    card.scaleY = scale
                    card.alpha = norm
                    scrim.alpha = maxScrimAlpha * norm
                }
                addListener(
                    object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            finishRealDismiss()
                        }

                        override fun onAnimationCancel(animation: Animator) {
                            finishRealDismiss()
                        }
                    },
                )
                start()
            }
        }

        fun dismissImmediate() {
            dismissing = true
            finishRealDismiss()
        }

        private fun finishRealDismiss() {
            activeDialogs.remove(this)
            openSpring?.stop()
            closeAnimator?.removeAllListeners()
            closeAnimator = null
            if (isShowing) {
                try {
                    super.dismiss()
                } catch (_: Throwable) {
                    // Window already detached
                }
            }
        }
    }
}
