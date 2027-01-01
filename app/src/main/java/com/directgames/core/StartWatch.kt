package com.directgames.core

/** Decides when a start has failed or a game has ended, for Wine's desktop stays open without one. Asked once a second. */
class StartWatch {
    private var quiet = 0

    /** [running]: the game or a window is there; [starting]: Windows itself is not up yet; [early]: too soon to tell. */
    fun over(running: Boolean, starting: Boolean, early: Boolean): Boolean {
        quiet = if (early || running) 0 else quiet + 1
        return quiet >= 5
    }

    companion object {
        /** Windows is given up on after this many looks. */
        const val MOST = 60
    }
}
