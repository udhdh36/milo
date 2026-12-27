package com.nexusai.app.core

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import java.net.URI
import java.util.Locale
import java.util.WeakHashMap

/**
 * Activity-scoped registry for raw [Dialog] instances so configuration changes and
 * [Activity.onDestroy] synchronously tear down every open modal/sheet before `super.onDestroy()`,
 * running all `OnDismissListener` cleanup hooks without `WindowLeaked`.
 */
object ManagedDialogRegistry {

    private class Entry(
        val dialog: Dialog,
        val immediateDismiss: (() -> Unit)?,
    )

    private val lock = Any()
    private val dialogsByActivity = WeakHashMap<Activity, LinkedHashSet<Entry>>()

    fun register(
        context: Context,
        dialog: Dialog,
        immediateDismiss: (() -> Unit)? = null,
        onDismiss: (() -> Unit)? = null,
    ) {
        val activity = findActivity(context)
        val entry = Entry(dialog = dialog, immediateDismiss = immediateDismiss)
        if (activity != null && !activity.isDestroyed) {
            synchronized(lock) {
                dialogsByActivity.getOrPut(activity) { LinkedHashSet() }.add(entry)
            }
        }
        dialog.setOnDismissListener {
            unregister(activity, entry)
            onDismiss?.invoke()
        }
    }

    fun dismissAllForActivity(activity: Activity) {
        val snapshot: List<Entry> = synchronized(lock) {
            dialogsByActivity.remove(activity)?.toList().orEmpty()
        }
        // Dismiss newest child dialogs first (e.g. confirmation dialog stacked over takeover sheet).
        for (i in snapshot.indices.reversed()) {
            val entry = snapshot[i]
            runCatching {
                if (entry.dialog.isShowing) {
                    val fast = entry.immediateDismiss
                    if (fast != null) {
                        fast.invoke()
                    } else {
                        entry.dialog.dismiss()
                    }
                }
            }
        }
    }

    private fun unregister(activity: Activity?, entry: Entry) {
        if (activity == null) return
        synchronized(lock) {
            val set = dialogsByActivity[activity] ?: return
            set.remove(entry)
            if (set.isEmpty()) {
                dialogsByActivity.remove(activity)
            }
        }
    }

    internal fun activeCountForActivityForTests(activity: Activity): Int = synchronized(lock) {
        dialogsByActivity[activity]?.size ?: 0
    }

    internal fun clearForTests() {
        synchronized(lock) {
            dialogsByActivity.clear()
        }
    }

    tailrec fun findActivity(context: Context?): Activity? = when (context) {
        null -> null
        is Activity -> context
        is ContextWrapper -> findActivity(context.baseContext)
        else -> null
    }
}

fun registerManagedDialog(
    context: Context,
    dialog: Dialog,
    immediateDismiss: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    ManagedDialogRegistry.register(
        context = context,
        dialog = dialog,
        immediateDismiss = immediateDismiss,
        onDismiss = onDismiss,
    )
}

internal fun isAllowedExternalHttpUrl(rawUrl: String?): Boolean {
    val clean = rawUrl?.trim().orEmpty()
    if (clean.isEmpty()) return false
    val scheme = runCatching { URI(clean).scheme }.getOrNull()
        ?: clean.substringBefore(':', missingDelimiterValue = "")
    val lower = scheme.trim().lowercase(Locale.ROOT)
    if (lower != "https" && lower != "http") return false
    val remainder = clean.substringAfter("://", missingDelimiterValue = "").trim()
    return remainder.isNotEmpty()
}

fun parseSafeExternalHttpUri(rawUrl: String?): Uri? {
    val clean = rawUrl?.trim().orEmpty()
    if (!isAllowedExternalHttpUrl(clean)) return null
    val uri = runCatching { Uri.parse(clean) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    if (scheme != null && scheme != "https" && scheme != "http") return null
    return uri
}
