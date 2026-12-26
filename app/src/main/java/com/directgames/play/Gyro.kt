package com.directgames.play

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.InputDevice
import android.view.Surface
import com.directgames.core.Handling
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * Turns the movement of the phone into aiming. No Android in here, so that it can be tested.
 *
 * Axes as Android has them, seen from the player: x to the right, y up along the screen, z out of it.
 * Turning counts around what is up in the room, not around the screen's own axis, so that it works
 * the same with the phone upright, tilted or flat on the lap. That idea ("player space", with a turn
 * counting up to 1.41 times) is Jibb Smart's, from GamepadMotionHelpers and gyrowiki.jibbsmart.com.
 */
class Tilt {
    /** Radians a second, to the right and up. */
    var right = 0f; private set
    var up = 0f; private set
    /** What the sensor says while it lies still. */
    val rest = FloatArray(3)
    /** Over how many seconds slow movements are evened out; 0 = nothing is touched. */
    var smooth = 0.02f

    private val sky = FloatArray(3)
    private var level = false
    private var levelAt = 0L
    private var at = 0L
    private val slow = FloatArray(2)

    private var from = 0L
    private var count = 0
    private val sum = DoubleArray(3)
    private val squares = DoubleArray(3)

    /** Which way is up. An accelerometer ([rough]) also feels every shake, so it only counts slowly. */
    fun gravity(ns: Long, x: Float, y: Float, z: Float, rough: Boolean) {
        val n = sqrt(x * x + y * y + z * z)
        if (n < 1f) return
        val k = if (!rough || !level) 1f else 1f - exp(-((ns - levelAt) / 1e9f).coerceIn(0f, 0.1f) / 0.2f)
        sky[0] += (x / n - sky[0]) * k; sky[1] += (y / n - sky[1]) * k; sky[2] += (z / n - sky[2]) * k
        level = true; levelAt = ns
    }

    /** One reading; says how many seconds it stands for. */
    fun turn(ns: Long, x: Float, y: Float, z: Float): Float {
        settle(ns, x, y, z)
        val dt = if (at == 0L) 0f else ((ns - at) / 1e9f).coerceIn(0f, 0.05f)
        at = ns
        val a = x - rest[0]; val b = y - rest[1]; val c = z - rest[2]
        val n = hypot(sky[1], sky[2])
        // Counterclockwise is positive, so to the right is less. Without gravity the screen's own axis has to do.
        val sideways = if (level && n > 0.1f) -(b * sky[1] + c * sky[2]) / n else -b
        aim(if (level && n > 0.1f) sign(sideways) * min(abs(sideways) * 1.41f, hypot(b, c)) else sideways, a, dt)
        return dt
    }

    /** Slow movements are evened out, as no hand is still; fast ones go through at once. */
    private fun aim(x: Float, y: Float, dt: Float) {
        if (smooth <= 0f) { right = x; up = y; return }
        val v = hypot(x, y)
        val direct = ((v - CALM) / (QUICK - CALM)).coerceIn(0f, 1f)
        val k = 1f - exp(-dt / smooth)
        slow[0] += (x * (1 - direct) - slow[0]) * k
        slow[1] += (y * (1 - direct) - slow[1]) * k
        val sx = x * direct + slow[0]; val sy = y * direct + slow[1]
        // Not cut off below a limit, only made smaller: the finest corrections still arrive.
        val soft = (hypot(sx, sy) / TREMBLE).coerceAtMost(1f)
        right = sx * soft; up = sy * soft
    }

    /** Half a second as still as only a table is: what the sensor says then is its own error. A hand always trembles more. */
    private fun settle(ns: Long, x: Float, y: Float, z: Float) {
        if (from == 0L || ns < from) { from = ns; count = 0; sum.fill(0.0); squares.fill(0.0) }
        for ((i, v) in floatArrayOf(x, y, z).withIndex()) { sum[i] += v.toDouble(); squares[i] += v.toDouble() * v }
        count++
        if (ns - from < 500_000_000L) return
        if (count >= 20 && (0..2).all { i -> val m = sum[i] / count; abs(m) < 0.1 && squares[i] / count - m * m < STILL * STILL }) for (i in 0..2) rest[i] = (sum[i] / count).toFloat()
        from = 0L
    }

    /** After a pause nothing of before counts. */
    fun stop() { right = 0f; up = 0f; slow.fill(0f); at = 0L; from = 0L }

    companion object {
        private const val STILL = 0.004
        private const val TREMBLE = 0.015f
        private const val CALM = 0.05f
        private const val QUICK = 0.12f
        /** What a game is taken for until it was measured ([Tuner]): degrees a second with the stick all the way, mouse steps for a degree. */
        const val TOP = 120
        const val STEPS = 20f

        /**
         * The stick a game gets: what the thumb does, and the movement on top. Games ignore the first part of a
         * stick's way ([dead], 0 to 1) and often turn slower than the stick says for the rest of it ([curve]: 1 =
         * straight, 2 = squared); [top] is how fast they turn with the stick all the way. Undoing all that, the view
         * turns [ratio] degrees for each degree of the phone.
         */
        fun stick(x: Float, y: Float, right: Float, up: Float, ratio: Float, dead: Float, top: Float, curve: Float): Pair<Float, Float> {
            val k = Math.toDegrees(1.0).toFloat() * ratio / top
            val gx = right * k; val gy = -up * k
            if (hypot(gx, gy) < 0.0003f) return x to y
            val n = hypot(x, y)
            // How fast the thumb alone would turn, as a part of the fastest.
            val own = if (n <= dead) 0f else ((n - dead) / (1 - dead)).pow(curve) / n
            val sx = x * own + gx; val sy = y * own + gy
            val s = hypot(sx, sy)
            if (s < 0.0001f) return 0f to 0f
            // The thumb may reach into the corners, where a stick says more than 1.
            val out = (if (s >= 1f) maxOf(1f, n) else dead + (1 - dead) * s.pow(1 / curve)) / s
            return (sx * out).coerceIn(-1f, 1f) to (sy * out).coerceIn(-1f, 1f)
        }

        /** [steps]: the game's mouse steps for a degree. */
        fun steps(rate: Float, dt: Float, ratio: Float, steps: Float) = Math.toDegrees((rate * dt).toDouble()).toFloat() * ratio * steps

        /** From the phone's own axes to those of the picture. */
        fun turned(rotation: Int, x: Float, y: Float): Pair<Float, Float> = when (rotation) {
            Surface.ROTATION_90 -> -y to x
            Surface.ROTATION_180 -> -x to -y
            Surface.ROTATION_270 -> y to -x
            else -> x to y
        }
    }
}

/** The button that is held to aim. A trigger counts from a light press on, and lets go a little later. */
class AimButton {
    var held = false; private set

    fun read(button: String, buttons: Int, l2: Float, r2: Float): Boolean {
        val from = if (held) 0.06f else 0.12f
        held = when (button) { "always" -> true; "r2" -> r2 >= from; "l1" -> buttons and (1 shl 4) != 0; "r1" -> buttons and (1 shl 5) != 0; else -> l2 >= from }
        return held
    }
}

/**
 * Finds out how a game reads its stick, or its mouse: the app turns the view and the player says when it
 * starts and when it has gone all the way round. Times are in milliseconds; no Android in here.
 */
class Tuner(private val mouse: Boolean) {
    /** WATCH: the app finds it out by itself from the pictures (native/dgscreen/src/turn.rs); this class is for games where it cannot. */
    enum class Step { READY, WATCH, START, AGAIN, FULL, FULL_ROUND, HALF, HALF_ROUND, DONE, FAILED }
    var step = Step.READY; private set
    /** The part of the stick's way that does nothing, degrees a second all the way, the curve; for a mouse the steps for a degree. */
    var dead = 0f; private set
    var top = 0f; private set
    var curve = 1f; private set
    var steps = 0f; private set

    private var since = 0L
    private var first = 0f
    private var mark = 0L
    private var half = 0f

    val running get() = step != Step.READY && step != Step.WATCH && step != Step.DONE && step != Step.FAILED

    private fun go(s: Step, now: Long) { step = s; since = now }

    /** How far the stick is to be pushed to the right now; for a mouse 1 = [PACE] steps a second. */
    fun drive(now: Long): Float {
        // A moment of rest before each new movement.
        val t = (now - since - REST) / 1000f
        if (running && t > (if (step == Step.HALF_ROUND) 90 else 45)) go(Step.FAILED, now)
        if (step == Step.FULL_ROUND || step == Step.HALF_ROUND) return if (step == Step.FULL_ROUND) 1f else half
        if (!running || t < 0) return 0f
        val x = when (step) { Step.START -> 0.03f + t * 0.04f; Step.AGAIN -> maxOf(0f, first - 0.06f) + t * 0.02f; Step.FULL -> 1f; else -> half }
        if ((step == Step.START || step == Step.AGAIN) && x > 0.7f) { go(Step.FAILED, now); return 0f }
        return x
    }

    fun press(now: Long) {
        val x = drive(now)
        // The same press twice, or one before anything moves.
        if (running && now - since < (if (step == Step.FULL_ROUND || step == Step.HALF_ROUND) 400 else REST + 200)) return
        when (step) {
            Step.READY -> go(if (mouse) Step.FULL else Step.START, now)
            // A quarter of a second goes by between seeing and pressing.
            Step.START -> { first = x - 0.04f * 0.25f; go(Step.AGAIN, now) }
            // It moved already when it began again: the true start lies lower.
            Step.AGAIN -> if (now - since < REST + 900 && first > 0.05f) { first -= 0.06f; go(Step.AGAIN, now) } else { first = (x - 0.02f * 0.25f).coerceAtLeast(0f); go(Step.FULL, now) }
            Step.FULL -> { mark = now; go(Step.FULL_ROUND, now) }
            Step.FULL_ROUND -> {
                val round = (now - mark) / 1000f
                if (mouse) { steps = round * PACE / 360f; go(Step.DONE, now) }
                else { top = 360f / round; half = first + 0.5f * (1 - first); go(Step.HALF, now) }
            }
            Step.HALF -> { mark = now; go(Step.HALF_ROUND, now) }
            Step.HALF_ROUND -> { solve(360_000f / (now - mark)); go(Step.DONE, now) }
            else -> {}
        }
    }

    /** The start was only seen when the view already moved ([SEEN] degrees a second), so the true one lies a little before; how far depends on the curve, and the curve on it. */
    private fun solve(slower: Float) {
        dead = first
        repeat(8) {
            curve = (ln((slower / top).coerceIn(0.001f, 0.999f)) / ln((half - dead) / (1 - dead))).coerceIn(0.5f, 3f)
            val f = (SEEN / top).coerceAtMost(0.9f).pow(1 / curve)
            dead = ((first - f) / (1 - f)).coerceIn(0f, first)
        }
    }

    companion object {
        const val PACE = 1500f
        private const val REST = 700L
        private const val SEEN = 2.5f
    }
}

/** The sensors behind it: a controller's own when it has them, else the phone's. Readings come on a thread of their own. */
class Gyro(private val context: Context, private val moved: (Tilt, Float) -> Unit) : SensorEventListener {
    val tilt = Tilt()
    @Volatile var rotation = Surface.ROTATION_0
    var source: String? = null; private set
    @Volatile var readings = 0L; private set
    private var thread: HandlerThread? = null
    private var sensors: SensorManager? = null
    private var pad = false
    private var device: Int? = null

    val running get() = thread != null

    /** [device]: the first controller. False when nothing here can feel movement. */
    fun start(device: Int?): Boolean {
        if (running && device == this.device) return true
        stop()
        this.device = device
        val own = if (Build.VERSION.SDK_INT >= 31) runCatching { device?.let { InputDevice.getDevice(it) }?.sensorManager?.takeIf { it.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null } }.getOrNull() else null
        val m = own ?: context.getSystemService(SensorManager::class.java) ?: return false
        val gyro = m.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return false
        val t = HandlerThread("gyro", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        val h = Handler(t.looper)
        if (!m.registerListener(this, gyro, 5_000, h)) { t.quitSafely(); return false }
        (m.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER))?.let { m.registerListener(this, it, 20_000, h) }
        thread = t; sensors = m; pad = own != null; source = gyro.name + if (pad) " (controller)" else ""
        return true
    }

    fun stop() {
        sensors?.unregisterListener(this)
        thread?.quitSafely()
        thread = null; sensors = null
    }

    override fun onSensorChanged(e: SensorEvent) {
        val (x, y) = if (pad) e.values[0] to e.values[1] else Tilt.turned(rotation, e.values[0], e.values[1])
        when (e.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> { readings++; moved(tilt, tilt.turn(e.timestamp, x, y, e.values[2])) }
            else -> tilt.gravity(e.timestamp, x, y, e.values[2], e.sensor.type == Sensor.TYPE_ACCELEROMETER)
        }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    companion object {
        fun here(context: Context) = runCatching { context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) }.getOrNull() != null
        fun said() = Handling.now.let { "gyro ${it.gyro}, button ${it.gyroButton}, speed ${it.gyroSpeed} %, smoothing ${it.gyroSmooth}, reversed ${it.gyroReversed}; the game: dead zone ${it.gyroSkip} %, top ${it.gyroTop}, curve ${it.gyroCurve} %, mouse ${it.gyroSteps} (0 = not measured)" }
    }
}
