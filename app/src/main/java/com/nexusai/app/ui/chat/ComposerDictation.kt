package com.nexusai.app.ui.chat

/** Stopping audio still permits one final transcript. Editing or leaving invalidates it. */
internal class ComposerDictation {
    private var current: Any? = null
    var listening = false
        private set

    fun request(): Any = Any().also { current = it }
    fun begin(token: Any): Boolean {
        if (current !== token) return false
        listening = true
        return true
    }

    fun acceptsPartial(token: Any) = listening && current === token
    fun stop() { listening = false }

    fun finish(token: Any): Boolean = current === token && cancel()

    fun cancel(): Boolean {
        if (current == null) return false
        current = null
        listening = false
        return true
    }

    fun showMic(hasContent: Boolean, running: Boolean): Boolean =
        if (hasContent) !running || listening else running && !listening
}
