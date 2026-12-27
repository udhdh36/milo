package com.nexusai.app.state

import java.util.concurrent.atomic.AtomicBoolean

/** Main-thread ownership. Workers only read their own cancellation flag. */
internal class UploadAttempts {
    private val active = mutableMapOf<String, AtomicBoolean>()

    fun start(id: String): AtomicBoolean {
        cancel(id)
        return AtomicBoolean().also { active[id] = it }
    }

    fun cancel(id: String) {
        active.remove(id)?.set(true)
    }

    fun isCurrent(id: String, flag: AtomicBoolean) = active[id] === flag

    fun finish(id: String, flag: AtomicBoolean): Boolean {
        if (!isCurrent(id, flag)) return false
        active.remove(id)
        return true
    }
}
