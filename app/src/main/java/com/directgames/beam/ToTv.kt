package com.directgames.beam

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.directgames.core.Words
import com.directgames.play.PadState
import com.directgames.play.PlayScreen
import java.net.InetSocketAddress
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
    private var search: NsdManager.DiscoveryListener? = null
    private var sender: Sender? = null

    /** Looks for televisions that wait, until [rest]. */
    fun look(c: Context) {
        if (search != null) return
        val nsd = c.applicationContext.getSystemService(NsdManager::class.java)
        val waiting = ArrayDeque<NsdServiceInfo>(); var busy = false
        // Android asks for one address at a time.
        fun next() {
            if (busy) return
            val s = waiting.removeFirstOrNull() ?: return; busy = true
            @Suppress("DEPRECATION")
            nsd.resolveService(s, object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, e: Int) { ui.post { busy = false; next() } }
                override fun onServiceResolved(i: NsdServiceInfo) { ui.post { busy = false; i.host?.hostAddress?.let { h -> found = found.filter { it.name != i.serviceName } + Tv(i.serviceName, h, i.port) }; next() } }
            })
        }
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) { android.util.Log.w("DirectGames", "no search for televisions: $e") }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceFound(s: NsdServiceInfo) { ui.post { waiting.addLast(s); next() } }
            override fun onServiceLost(s: NsdServiceInfo) { ui.post { found = found.filter { it.name != s.serviceName } } }
        }
        search = l; found = emptyList()
        runCatching { nsd.discoverServices(Wire.SERVICE, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { search = null }
    }
    fun rest(c: Context) { search?.let { runCatching { c.applicationContext.getSystemService(NsdManager::class.java).stopServiceDiscovery(it) } }; search = null }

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
