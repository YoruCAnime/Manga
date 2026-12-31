package com.yoruc.mangacracker.ui

import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.type

/**
 * One press of a key = one action. Windows repeats a key that stays down a moment too long (so play / pause flipped
 * twice: paused, then playing again), and the key's release also "clicks" whichever button has the focus (the play
 * button after a click on it). [press] is true once for each real press; the repeats and the release are swallowed.
 */
class HeldKey {
    private var down = false
    private var last = 0L

    /** True: act now. False: swallow it (a repeat, or the release). */
    fun press(e: KeyEvent): Boolean {
        val now = System.nanoTime() / 1_000_000
        if (e.type != KeyEventType.KeyDown) { down = false; return false }
        // a repeat arrives every ~30 ms while the key stays down; a release that got lost (the window lost the focus)
        // must not block the next real press
        val repeat = down && now - last < 700
        down = true; last = now
        return !repeat
    }
}
