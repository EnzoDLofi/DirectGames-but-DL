package com.directgames.play

/** Where touches, the mouse and keys go: to Windows, or to the Mac game that is played. */
object Inputs {
    interface Taker {
        fun pointer(flags: Int, x: Float, y: Float, wheel: Int)
        fun key(scan: Int, flags: Int)
        fun text(unit: Int)
    }

    @Volatile var taker: Taker? = null

    fun pointer(flags: Int, x: Float, y: Float, wheel: Int) { taker?.pointer(flags, x, y, wheel) ?: Screen.pointer(flags, x, y, wheel) }
    fun key(scan: Int, flags: Int) { taker?.key(scan, flags) ?: Screen.key(scan, flags) }
    fun text(unit: Int) { taker?.text(unit) ?: Screen.text(unit) }
}
