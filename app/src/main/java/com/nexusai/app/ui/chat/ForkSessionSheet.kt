package com.nexusai.app.ui.chat

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.ChoreographerSpringAnimator
import com.nexusai.app.core.DisplayRefreshRateHelper
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.MiloRadius
import com.nexusai.app.core.MiloTypography
import com.nexusai.app.core.applyPressFeedback
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.makeDivider
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.ChatMessage
import com.nexusai.app.model.ChatSession
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.components.MiloToast
import kotlin.math.roundToInt

/**
 * Centered Quiet Luxury modal for branching a conversation from a selected message:
 * 1) Fork into a new session within the current project / standalone scope.
 * 2) Fork into a brand-new project or any other existing project.
 */
object ForkSessionSheet {

    fun show(
        context: Context,
        sourceSession: ChatSession,
        upToMessage: ChatMessage,
        onDismiss: (() -> Unit)? = null,
    ) {
        val cutIndex = sourceSession.messages.indexOfFirst { it.id == upToMessage.id }
        val sliceCount = if (cutIndex >= 0) cutIndex + 1 else sourceSession.messages.size
        val currentProject = AppStore.projects.firstOrNull { it.id == sourceSession.projectId }
        val defaultNewProjName = sourceSession.title
            .removeSuffix(" · 分叉")
            .removeSuffix(" · Fork")
            .trim()
            .take(8)
            .ifEmpty { "nexus" } + "-branch"

        var openSpring: ChoreographerSpringAnimator? = null
        val dialog = Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCanceledOnTouchOutside(true)
        }
        com.nexusai.app.core.registerManagedDialog(
            context = context,
            dialog = dialog,
            onDismiss = {
                openSpring?.stop()
                onDismiss?.invoke()
            },
        )

        val p = AppStore.palette
        val rootCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            background = roundedBg(
                fillColor = p.bgSurface,
                radiusPx = context.dpF(MiloRadius.DIALOG),
                strokeWidthPx = context.dp(0.8f).coerceAtLeast(1),
                strokeColor = p.borderStrong,
            )
            setPadding(context.dp(18f), context.dp(18f), context.dp(18f), context.dp(18f))
        }
        applySoftShadow(rootCard, 20f)

        val scrimBg = View(context).apply {
            setBackgroundColor(if (p.isDark) 0x70000000 else 0x44000000)
        }
        var isDismissing = false
        val dismissSmooth: () -> Unit = {
            if (!isDismissing) {
                isDismissing = true
                openSpring?.stop()
                if (!ValueAnimator.areAnimatorsEnabled() || !dialog.isShowing) {
                    dialog.dismiss()
                } else {
                    val startAlpha = scrimBg.alpha
                    val startCardAlpha = rootCard.alpha
                    val startScale = rootCard.scaleX
                    ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = MiloMotion.SHEET_EXIT_MS
                        interpolator = MiloMotion.EASE_OUT
                        addUpdateListener { va ->
                            val f = va.animatedValue as Float
                            rootCard.alpha = startCardAlpha * (1f - f)
                            val s = startScale - (startScale - 0.96f) * f
                            rootCard.scaleX = s
                            rootCard.scaleY = s
                            scrimBg.alpha = startAlpha * (1f - f)
                        }
                        addListener(
                            object : AnimatorListenerAdapter() {
                                override fun onAnimationEnd(animation: Animator) {
                                    dialog.dismiss()
                                }
                                override fun onAnimationCancel(animation: Animator) {
                                    dialog.dismiss()
                                }
                            },
                        )
                        start()
                    }
                }
            }
        }
        scrimBg.setOnClickListener { dismissSmooth() }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                TextView(context).apply {
                    text = L("分叉对话", "Fork Chat")
                    textSize = MiloTypography.TITLE
                    typeface = fontSemibold
                    setTextColor(p.textPrimary)
                },
            )
            addView(
                TextView(context).apply {
                    text = L(
                        "$sliceCount 条消息 · ${sourceSession.modelName}",
                        "$sliceCount message${if (sliceCount == 1) "" else "s"} · ${sourceSession.modelName}",
                    )
                    textSize = 12f
                    typeface = fontRegular
                    fontFeatureSettings = "tnum"
                    setTextColor(p.textMuted)
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.dp(2f)
                },
            )
        }
        headerRow.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(
            TextView(context).apply {
                text = L("取消", "Cancel")
                textSize = 13f
                typeface = fontMedium
                setTextColor(p.textSecondary)
                setPadding(context.dp(13f), context.dp(6f), context.dp(13f), context.dp(6f))
                background = roundedBg(p.bgElevated, context.dpF(14f))
                applyPressFeedback(p, cornerRadiusDp = 14f)
                setOnClickListener { dismissSmooth() }
            },
        )
        rootCard.addView(
            headerRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(16f)
            },
        )

        val maxPreferredH = (context.resources.displayMetrics.heightPixels * 0.78f).roundToInt()
        val scroll = CappedScrollView(context, maxPreferredH).apply {
            isVerticalScrollBarEnabled = false
        }
        val contentCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(
            contentCol,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        rootCard.addView(
            scroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        fun buildActionOptionCard(
            icon: AppIcon,
            title: String,
            trailingIcon: AppIcon,
            onClick: () -> Unit,
        ): LinearLayout {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedBg(p.bgElevated, context.dpF(18f))
                setPadding(context.dp(15f), context.dp(14f), context.dp(14f), context.dp(14f))
                applyPressFeedback(p, cornerRadiusDp = 18f)
                setOnClickListener {
                    onClick()
                }
            }
            val iconBadge = FrameLayout(context).apply {
                background = roundedBg(p.bgSurface, context.dpF(12f))
                addView(
                    ImageView(context).apply {
                        layoutParams = FrameLayout.LayoutParams(context.dp(18f), context.dp(18f), Gravity.CENTER)
                        setImageDrawable(AppIconDrawable(icon, p.textPrimary, context.dpF(1.85f)))
                    },
                )
            }
            card.addView(iconBadge, LinearLayout.LayoutParams(context.dp(38f), context.dp(38f)).apply { marginEnd = context.dp(12f) })

            card.addView(
                TextView(context).apply {
                    text = title
                    textSize = 15f
                    typeface = fontSemibold
                    setTextColor(p.textPrimary)
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            card.addView(
                ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(context.dp(16f), context.dp(16f)).apply {
                        marginStart = context.dp(8f)
                    }
                    setImageDrawable(AppIconDrawable(trailingIcon, p.textMuted, context.dpF(1.8f)))
                },
            )
            return card
        }

        // Option 1: Fork to new session in current project (or standalone if projectless)
        val sameScopeTitle = if (currentProject != null) {
            L("在「${currentProject.name}」新建分叉会话", "Fork to a new chat in \"${currentProject.name}\"")
        } else {
            L("分叉为新独立对话", "Fork as New Standalone Chat")
        }
        val optionCurrentProject = buildActionOptionCard(
            icon = AppIcon.FORK,
            title = sameScopeTitle,
            trailingIcon = AppIcon.CHEVRON_RIGHT,
        ) {
            AppStore.forkSessionFromMessage(
                sourceSessionId = sourceSession.id,
                upToMessageId = upToMessage.id,
                targetProjectId = sourceSession.projectId,
            )
            val scopeName = currentProject?.name ?: L("独立会话", "Standalone")
            MiloToast.show(
                context,
                L(
                    "已新建分叉对话（$sliceCount 条）",
                    "Forked $sliceCount message${if (sliceCount == 1) "" else "s"} in \"$scopeName\"",
                ),
            )
            dismissSmooth()
        }
        contentCol.addView(
            optionCurrentProject,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(10f)
            },
        )

        // Option 2: Fork to a brand-new project or another existing project
        val targetPickerContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        val chevronIconView = ImageView(context)
        val optionOtherOrNewCard = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg(p.bgElevated, context.dpF(18f))
            setPadding(context.dp(15f), context.dp(14f), context.dp(14f), context.dp(14f))
        }
        val folderBadge = FrameLayout(context).apply {
            background = roundedBg(p.bgSurface, context.dpF(12f))
            addView(
                ImageView(context).apply {
                    layoutParams = FrameLayout.LayoutParams(context.dp(18f), context.dp(18f), Gravity.CENTER)
                    setImageDrawable(AppIconDrawable(AppIcon.FOLDER, p.textPrimary, context.dpF(1.85f)))
                },
            )
        }
        optionOtherOrNewCard.addView(folderBadge, LinearLayout.LayoutParams(context.dp(38f), context.dp(38f)).apply { marginEnd = context.dp(12f) })
        optionOtherOrNewCard.addView(
            TextView(context).apply {
                text = L("分叉到新或其他项目", "Fork to New or Another Project")
                textSize = 15f
                typeface = fontSemibold
                setTextColor(p.textPrimary)
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        chevronIconView.layoutParams = LinearLayout.LayoutParams(context.dp(16f), context.dp(16f)).apply {
            marginStart = context.dp(8f)
        }
        chevronIconView.setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, p.textMuted, context.dpF(1.8f)))
        optionOtherOrNewCard.addView(chevronIconView)

        var isExpanded = false
        optionOtherOrNewCard.setOnClickListener {
            isExpanded = !isExpanded
            targetPickerContainer.visibility = if (isExpanded) View.VISIBLE else View.GONE
            chevronIconView.setImageDrawable(
                AppIconDrawable(
                    if (isExpanded) AppIcon.CHEVRON_DOWN else AppIcon.CHEVRON_RIGHT,
                    p.textMuted,
                    context.dpF(1.8f),
                ),
            )
        }
        contentCol.addView(
            optionOtherOrNewCard,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )

        // Expanded Picker Content: 1) New project inline creator 2) Existing projects list
        val newProjRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg(p.bgElevated, context.dpF(16f))
            setPadding(context.dp(12f), context.dp(8f), context.dp(8f), context.dp(8f))
        }
        val newProjInput = EditText(context).apply {
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                isAutoHandwritingEnabled = false
            }
            hint = L("新项目名称（默认：$defaultNewProjName）", "New project name (default: $defaultNewProjName)")
            textSize = 13.5f
            typeface = fontRegular
            background = null
            isSingleLine = true
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setPadding(context.dp(4f), context.dp(6f), context.dp(8f), context.dp(6f))
        }
        val createForkBtn = TextView(context).apply {
            text = L("新建并分叉", "Create & Fork")
            textSize = 12.5f
            typeface = fontMedium
            setTextColor(p.bgSurface)
            background = roundedBg(p.textPrimary, context.dpF(12f))
            setPadding(context.dp(12f), context.dp(8f), context.dp(12f), context.dp(8f))
            applyPressFeedback(p, cornerRadiusDp = 12f, onDarkSurface = !p.isDark)
            setOnClickListener {
                val name = newProjInput.text?.toString()?.trim()?.ifEmpty { defaultNewProjName } ?: defaultNewProjName
                val (proj, _) = AppStore.forkSessionToNewProject(
                    sourceSessionId = sourceSession.id,
                    upToMessageId = upToMessage.id,
                    newProjectName = name,
                )
                MiloToast.show(
                    context,
                    L(
                        "已新建项目「${proj.name}」并分叉",
                        "Created project \"${proj.name}\" & forked",
                    ),
                )
                dismissSmooth()
            }
        }
        newProjRow.addView(newProjInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        newProjRow.addView(createForkBtn)

        targetPickerContainer.addView(
            TextView(context).apply {
                text = L("新建项目承接分支", "Create New Project")
                textSize = 12f
                typeface = fontMedium
                setTextColor(p.textMuted)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(14f)
                bottomMargin = context.dp(8f)
            },
        )
        targetPickerContainer.addView(newProjRow)

        val orderedProjects = AppStore.projects.sortedBy { if (it.id == sourceSession.projectId) 1 else 0 }
        if (orderedProjects.isNotEmpty()) {
            targetPickerContainer.addView(
                TextView(context).apply {
                    text = L("选择已有项目", "Existing Projects")
                    textSize = 12f
                    typeface = fontMedium
                    setTextColor(p.textMuted)
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.dp(14f)
                    bottomMargin = context.dp(8f)
                },
            )
            val projectsCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(p.bgElevated, context.dpF(16f))
                clipToOutline = true
            }
            orderedProjects.forEachIndexed { idx, proj ->
                val isCurrentProj = proj.id == sourceSession.projectId
                val projRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(14f), context.dp(12f), context.dp(14f), context.dp(12f))
                    applyPressFeedback(p)
                    setOnClickListener {
                        AppStore.forkSessionFromMessage(
                            sourceSessionId = sourceSession.id,
                            upToMessageId = upToMessage.id,
                            targetProjectId = proj.id,
                        )
                        MiloToast.show(context, L("已分叉到项目「${proj.name}」", "Forked to project \"${proj.name}\""))
                        dismissSmooth()
                    }
                }
                projRow.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(context.dp(17f), context.dp(17f)).apply {
                            marginEnd = context.dp(10f)
                        }
                        setImageDrawable(AppIconDrawable(AppIcon.FOLDER, proj.accentColor, context.dpF(1.85f)))
                    },
                )
                val projInfoCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(
                        TextView(context).apply {
                            text = if (isCurrentProj) L("${proj.name}（当前）", "${proj.name} (Current)") else proj.name
                            textSize = 14f
                            typeface = fontMedium
                            setTextColor(p.textPrimary)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        },
                    )
                    addView(
                        TextView(context).apply {
                            text = "${proj.branch} · ${proj.subtitle}"
                            textSize = 11.5f
                            typeface = fontRegular
                            setTextColor(p.textMuted)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        },
                    )
                }
                projRow.addView(projInfoCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                projRow.addView(
                    TextView(context).apply {
                        text = L("分叉至此", "Fork Here")
                        textSize = 12f
                        typeface = fontMedium
                        setTextColor(p.accent)
                    },
                )
                projectsCard.addView(projRow)
                if (idx < orderedProjects.lastIndex) {
                    projectsCard.addView(makeDivider(context, p.border, startMarginDp = 14f))
                }
            }
            targetPickerContainer.addView(projectsCard)
        }

        contentCol.addView(targetPickerContainer)

        val maxCardW = minOf(
            context.resources.displayMetrics.widthPixels - context.dp(32f),
            context.dp(376f),
        )
        val modalLp = FrameLayout.LayoutParams(
            maxCardW,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER,
        )
        val backdrop = FrameLayout(context).apply {
            addView(
                scrimBg,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            addView(rootCard, modalLp)
        }

        ViewCompat.setOnApplyWindowInsetsListener(backdrop) { _, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            val bottomInset = maxOf(ime, nav)
            modalLp.topMargin = top + context.dp(16f)
            modalLp.bottomMargin = bottomInset + context.dp(16f)
            modalLp.leftMargin = sys.left + context.dp(16f)
            modalLp.rightMargin = sys.right + context.dp(16f)
            rootCard.layoutParams = modalLp
            val screenH = context.resources.displayMetrics.heightPixels
            val avail = (screenH - top - bottomInset - context.dp(132f)).coerceAtLeast(context.dp(160f))
            scroll.updateMaxHeightPx(minOf(maxPreferredH, avail))
            insets
        }

        dialog.setOnCancelListener { dismissSmooth() }
        dialog.setContentView(backdrop)
        dialog.window?.let { win ->
            WindowCompat.setDecorFitsSystemWindows(win, false)
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            @Suppress("DEPRECATION")
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            DisplayRefreshRateHelper.applyPeakRefreshRate(win, context, backdrop)
        }
        dialog.show()
        if (ValueAnimator.areAnimatorsEnabled()) {
            rootCard.alpha = 0f
            rootCard.scaleX = 0.95f
            rootCard.scaleY = 0.95f
            scrimBg.alpha = 0f
            val spring = ChoreographerSpringAnimator(
                stiffness = MiloMotion.SPRING_SHEET_STIFFNESS,
                dampingRatio = MiloMotion.SPRING_SHEET_DAMPING,
                onUpdate = { raw ->
                    val frac = (raw / MiloMotion.SPRING_NORM_SCALE).coerceIn(0f, 1f)
                    rootCard.alpha = frac
                    val s = 0.95f + 0.05f * frac
                    rootCard.scaleX = s
                    rootCard.scaleY = s
                    scrimBg.alpha = frac
                },
                onSettle = {
                    rootCard.alpha = 1f
                    rootCard.scaleX = 1f
                    rootCard.scaleY = 1f
                    scrimBg.alpha = 1f
                },
            )
            openSpring = spring
            spring.animateTo(0f, MiloMotion.SPRING_NORM_SCALE)
        }
    }

    private class CappedScrollView(
        context: Context,
        private var maxHeightPx: Int,
    ) : ScrollView(context) {
        fun updateMaxHeightPx(nextPx: Int) {
            if (maxHeightPx != nextPx) {
                maxHeightPx = nextPx
                requestLayout()
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val mode = MeasureSpec.getMode(heightMeasureSpec)
            val size = MeasureSpec.getSize(heightMeasureSpec)
            val capped = if (maxHeightPx > 0 && (mode == MeasureSpec.UNSPECIFIED || size > maxHeightPx)) {
                MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
            } else {
                heightMeasureSpec
            }
            super.onMeasure(widthMeasureSpec, capped)
        }
    }
}
