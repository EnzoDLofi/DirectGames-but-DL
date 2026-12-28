package com.K1rAQu.Machlator

/** Written for DirectGames: the vibration of a game goes where that of all others goes (play/Pads.kt). */
object Rumble {
    @Volatile var to: ((left: Int, right: Int, ms: Int) -> Unit)? = null
    fun play(left: Int, right: Int, durationMs: Int) { to?.invoke(left, right, durationMs) }
}
