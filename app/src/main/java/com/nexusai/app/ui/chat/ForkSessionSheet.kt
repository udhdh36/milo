package com.nexusai.app.ui.chat

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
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
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.makeDivider
import com.nexusai.app.core.roundedBg
import com.nexusai.app.core.topRoundedBg
import com.nexusai.app.model.ChatMessage
import com.nexusai.app.model.ChatSession
import com.nexusai.app.state.AppStore
import kotlin.math.roundToInt

/**
 * Bottom sheet for branching a conversation from a selected message:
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
            .trim()
            .take(8)
            .ifEmpty { "nexus" } + "-branch"

        val dialog = Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCanceledOnTouchOutside(true)
            setOnDismissListener { onDismiss?.invoke() }
        }

        val p = AppStore.palette
        val rootCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            background = topRoundedBg(p.bgSurface, context.dpF(28f))
            setPadding(context.dp(18f), context.dp(10f), context.dp(18f), context.dp(22f))
        }

        // Top drag handle
        rootCard.addView(
            View(context).apply {
                background = roundedBg(p.borderStrong, context.dpF(2f))
            },
            LinearLayout.LayoutParams(context.dp(36f), context.dp(4f)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = context.dp(14f)
            },
        )

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                TextView(context).apply {
                    text = "分叉会话"
                    textSize = 18f
                    typeface = fontSemibold
                    setTextColor(p.textPrimary)
                },
            )
            addView(
                TextView(context).apply {
                    text = "保留至此节点共 $sliceCount 条消息 · 继承 ${sourceSession.modelName}"
                    textSize = 12f
                    typeface = fontRegular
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
                text = "取消"
                textSize = 13f
                typeface = fontMedium
                setTextColor(p.textSecondary)
                setPadding(context.dp(13f), context.dp(6f), context.dp(13f), context.dp(6f))
                background = roundedBg(p.bgElevated, context.dpF(14f))
                setOnClickListener { dialog.dismiss() }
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
            subtitle: String,
            trailingIcon: AppIcon,
            onClick: () -> Unit,
        ): LinearLayout {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedBg(p.bgElevated, context.dpF(18f))
                setPadding(context.dp(15f), context.dp(14f), context.dp(14f), context.dp(14f))
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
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

            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    TextView(context).apply {
                        text = title
                        textSize = 15f
                        typeface = fontSemibold
                        setTextColor(p.textPrimary)
                    },
                )
                addView(
                    TextView(context).apply {
                        text = subtitle
                        textSize = 12f
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                    },
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        topMargin = context.dp(2f)
                    },
                )
            }
            card.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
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
            "分叉到当前项目新会话"
        } else {
            "分叉为新独立对话"
        }
        val sameScopeSubtitle = if (currentProject != null) {
            "在当前项目「${currentProject.name}」内新建分支会话"
        } else {
            "在「独立会话」中新建分支会话"
        }
        val optionCurrentProject = buildActionOptionCard(
            icon = AppIcon.FORK,
            title = sameScopeTitle,
            subtitle = sameScopeSubtitle,
            trailingIcon = AppIcon.CHEVRON_RIGHT,
        ) {
            AppStore.forkSessionFromMessage(
                sourceSessionId = sourceSession.id,
                upToMessageId = upToMessage.id,
                targetProjectId = sourceSession.projectId,
            )
            val scopeName = currentProject?.name ?: "独立会话"
            Toast.makeText(context, "已在「$scopeName」新建分叉会话（$sliceCount 条消息）", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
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
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    TextView(context).apply {
                        text = "分叉到新或其他项目"
                        textSize = 15f
                        typeface = fontSemibold
                        setTextColor(p.textPrimary)
                    },
                )
                addView(
                    TextView(context).apply {
                        text = "新建项目承接分支，或选择其他已有项目"
                        textSize = 12f
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                    },
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        topMargin = context.dp(2f)
                    },
                )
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
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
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
            hint = "新项目名称（默认：$defaultNewProjName）"
            textSize = 13.5f
            typeface = fontRegular
            background = null
            isSingleLine = true
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setPadding(context.dp(4f), context.dp(6f), context.dp(8f), context.dp(6f))
        }
        val createForkBtn = TextView(context).apply {
            text = "新建并分叉"
            textSize = 12.5f
            typeface = fontMedium
            setTextColor(p.bgSurface)
            background = roundedBg(p.textPrimary, context.dpF(12f))
            setPadding(context.dp(12f), context.dp(8f), context.dp(12f), context.dp(8f))
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                val name = newProjInput.text?.toString()?.trim()?.ifEmpty { defaultNewProjName } ?: defaultNewProjName
                val (proj, _) = AppStore.forkSessionToNewProject(
                    sourceSessionId = sourceSession.id,
                    upToMessageId = upToMessage.id,
                    newProjectName = name,
                )
                Toast.makeText(context, "已新建项目「${proj.name}」并分叉 $sliceCount 条消息", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        newProjRow.addView(newProjInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        newProjRow.addView(createForkBtn)

        targetPickerContainer.addView(
            TextView(context).apply {
                text = "新建项目承接分支"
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
                    text = "选择已有项目"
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
            }
            orderedProjects.forEachIndexed { idx, proj ->
                val isCurrentProj = proj.id == sourceSession.projectId
                val projRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(14f), context.dp(12f), context.dp(14f), context.dp(12f))
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        AppStore.forkSessionFromMessage(
                            sourceSessionId = sourceSession.id,
                            upToMessageId = upToMessage.id,
                            targetProjectId = proj.id,
                        )
                        Toast.makeText(context, "已分叉到项目「${proj.name}」", Toast.LENGTH_SHORT).show()
                        dialog.dismiss()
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
                            text = if (isCurrentProj) "${proj.name}（当前）" else proj.name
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
                        text = "分叉至此"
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

        val backdrop = FrameLayout(context).apply {
            setBackgroundColor(if (p.isDark) 0x70000000 else 0x44000000)
            setOnClickListener { dialog.dismiss() }
            addView(
                rootCard,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM,
                ),
            )
        }

        ViewCompat.setOnApplyWindowInsetsListener(backdrop) { _, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            val imeOpen = ime > nav + context.dp(40f)
            backdrop.setPadding(sys.left, top + context.dp(24f), sys.right, if (imeOpen) ime else 0)
            rootCard.setPadding(
                context.dp(18f),
                context.dp(10f),
                context.dp(18f),
                context.dp(22f) + (if (imeOpen) 0 else nav),
            )
            val screenH = context.resources.displayMetrics.heightPixels
            val avail = (screenH - top - maxOf(ime, nav) - context.dp(120f)).coerceAtLeast(context.dp(160f))
            scroll.updateMaxHeightPx(minOf(maxPreferredH, avail))
            insets
        }

        dialog.setContentView(backdrop)
        dialog.window?.let { win ->
            WindowCompat.setDecorFitsSystemWindows(win, false)
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            @Suppress("DEPRECATION")
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.show()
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
