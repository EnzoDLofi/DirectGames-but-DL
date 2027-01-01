package com.directgames.beam

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.directgames.beam.Wire.text
import com.directgames.core.Words
import com.directgames.play.PadState
import com.directgames.play.PlayScreen
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.nio.ByteBuffer
import kotlin.concurrent.thread

/**
 * A running game on a television with DirectGames-TV, over the home network. The television becomes one more
 * display; play/SecondScreen.kt moves the game there, and the menu stays here.
 */
object ToTv {
    data class Tv(val name: String, val host: String, val port: Int)
    var found by mutableStateOf<List<Tv>>(emptyList()); private set
    /** Where the game is shown, or will be in a moment. */
    var now by mutableStateOf<String?>(null); private set

    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var search: DatagramSocket? = null
    private var sender: Sender? = null

    /** Looks for televisions that wait, until [rest]. */
    fun look() {
        if (search != null) return
        val socket = runCatching { DatagramSocket().apply {
            broadcast = true; soTimeout = 400
            // Questions to addresses nobody has wait in here for seconds; with the usual size the last ones are thrown away.
            sendBufferSize = 1 shl 20
        } }.getOrNull() ?: return
        search = socket; found = emptyList()
        thread(name = "tv-search") {
            val question = Wire.packet(Wire.WHO, 5).putInt(Wire.VERSION).array()
            val seen = HashMap<String, Pair<Tv, Long>>()
            val p = DatagramPacket(ByteArray(300), 300)
            while (search === socket) {
                for (a in neighbours()) runCatching { socket.send(DatagramPacket(question, question.size, a, Wire.PORT)) }
                val end = System.currentTimeMillis() + 2000
                while (search === socket && System.currentTimeMillis() < end) {
                    p.length = 300
                    runCatching { socket.receive(p) }.onSuccess { runCatching { ByteBuffer.wrap(p.data, 0, p.length).let { b -> if (b.get().toInt() == Wire.HERE) { val busy = b.get().toInt() == 1; val t = Tv(b.text(), p.address.hostAddress!!, p.port); if (!busy || t.name == now) seen[t.host] = t to System.currentTimeMillis() else seen -= t.host } } } }
                    val all = seen.values.filter { System.currentTimeMillis() - it.second < 7000 }.map { it.first }.sortedBy { it.name }
                    if (all != found) ui.post { if (search === socket) found = all }
                }
            }
            socket.close()
        }
    }
    fun rest() { search = null }

    /** Every address in the home networks this device is in; of a large one only those near its own. */
    private fun neighbours(): List<InetAddress> = NetworkInterface.getNetworkInterfaces().toList().filter { runCatching { it.isUp && !it.isLoopback && !it.isPointToPoint }.getOrDefault(false) }.flatMap { it.interfaceAddresses }
        .filter { it.address is Inet4Address && it.address.isSiteLocalAddress }.flatMap { i -> val own = i.address.address; (1..254).filter { it != own[3].toInt() and 0xff }.map { InetAddress.getByAddress(byteArrayOf(own[0], own[1], own[2], it.toByte())) } + listOfNotNull(i.broadcast) }

    fun show(a: PlayScreen, tv: Tv) {
        stop()
        now = tv.name
        thread(name = "to-tv") {
            var mine: Sender? = null
            val s = Sender(a, InetSocketAddress(tv.host, tv.port), 1920, 1080, 60, object : Sender.Told {
                override fun ready() {}
                override fun pad(n: Int, buttons: Int, axes: FloatArray, directions: Int) { val p = PadState().also { it.buttons = buttons; it.cross = directions; axes.copyInto(it.axes) }; ui.post { a.pads()?.far(n, p) { strong, weak, ms -> mine?.rumble(n, strong, weak, ms) } } }
                override fun times(t: String) { android.util.Log.i("DirectGames", "to the TV: $t") }
                override fun over(why: String?) { ui.post { if (sender === mine) { sender = null; now = null }; for (n in 0 until 4) a.pads()?.far(n, null); if (why != null) { android.util.Log.w("DirectGames", "to the TV: $why"); Toast.makeText(a, Words.of("That did not work"), Toast.LENGTH_LONG).show() } } }
            })
            mine = s
            ui.post { sender = s }
            try { s.start() } catch (e: Exception) { android.util.Log.w("DirectGames", "to the TV", e); s.close(e.message ?: "$e") }
        }
    }
    fun stop() { val s = sender ?: return; sender = null; now = null; thread { s.close() } }
}
