package com.nexusai.app

import com.nexusai.app.ui.chat.ComposerDictation
import org.junit.Assert.*
import org.junit.Test

class ComposerDictationTest {
    @Test fun stopAllowsFinalOnceButNotMorePartialResults() {
        val voice = ComposerDictation()
        val token = voice.request()
        assertTrue(voice.begin(token))
        assertTrue(voice.acceptsPartial(token))
        voice.stop()
        assertFalse(voice.acceptsPartial(token))
        assertTrue(voice.finish(token))
        assertFalse(voice.finish(token))
    }

    @Test fun stalePermissionAndRecognitionCallbacksDoNotTouchNewDraft() {
        val voice = ComposerDictation()
        val first = voice.request()
        voice.cancel()
        assertFalse(voice.begin(first))
        val second = voice.request()
        assertTrue(voice.begin(second))
        voice.stop()
        val latest = voice.request()
        assertTrue(voice.begin(latest))
        assertFalse(voice.finish(second))
        assertTrue(voice.listening)
        voice.cancel()
        assertFalse(voice.finish(latest))
    }

    @Test fun micIsHiddenWhenThePrimaryButtonAlreadyControlsDictation() {
        val voice = ComposerDictation()
        assertFalse(voice.showMic(false, false))
        assertTrue(voice.showMic(true, false))
        assertTrue(voice.showMic(false, true))
        assertFalse(voice.showMic(true, true))
        voice.begin(voice.request())
        assertFalse(voice.showMic(false, true))
        assertTrue(voice.showMic(true, true))
    }
}
