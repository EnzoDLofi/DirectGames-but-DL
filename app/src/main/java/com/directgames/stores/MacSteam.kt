package com.directgames.stores

import android.app.ActivityManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Process
import com.K1rAQu.Machlator.SteamHostJni
import com.K1rAQu.Machlator.SteamRuntimePackage
import com.directgames.core.Components
import com.directgames.core.GameEntry
import com.directgames.core.Mac
import com.directgames.core.Paths
import com.directgames.core.Wipe
import org.json.JSONObject
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Steam for Mac games: Valve's own client for Android, loaded from Valve by whoever is signed in to Steam, runs in
 * a process beside the game and answers it as the client on a Mac would. After Machlator (SteamHost.kt, MIT).
 */
object MacSteam {
    private val root get() = File(Paths.files, "mac-steam")
    val home get() = File(root, "home")
    private val client get() = File(root, "client")
    private val version get() = File(root, "version")
    private val status get() = File(root, "status")
    /** What the client writes is of use only to whoever looks for a fault. */
    private val log get() = File(root, "steam_host.log")

    val ready get() = version.isFile && SteamRuntimePackage.REQUIRED.all { File(client, it).isFile }
    fun on(g: GameEntry) = g.mac && g.origin?.store == StoreId.STEAM && g.origin.options["offline"] != "on"

    /** Valve's newest, checked by the sum Valve names. Without a connection the one that is here stays. */
    private fun install(progress: (Float) -> Unit) {
        // Looked for once a day.
        if (ready && System.currentTimeMillis() - version.lastModified() < 24 * 3600_000L) return
        val p = try { Components.open(SteamRuntimePackage.CDN + SteamRuntimePackage.MANIFEST).use { SteamRuntimePackage.parse(it.reader().readText()) } } catch (e: IOException) { if (ready) return; throw e } ?: throw IOException("Valve offers no such client")
        if (ready && version.readText() == p.version) { version.setLastModified(System.currentTimeMillis()); return }
        val zip = File(root.apply { mkdirs() }, "client.part")
        try {
            var done = 0L
            Components.open(p.url).use { from -> zip.outputStream().use { to -> val b = ByteArray(1 shl 16); while (true) { val n = from.read(b); if (n < 0) break; to.write(b, 0, n); done += n; if (done > p.size) throw IOException("The download is damaged"); progress(done.toFloat() / p.size) } } }
            if (!SteamRuntimePackage.verify(zip, p)) throw IOException("The download is damaged")
            version.delete()
            SteamRuntimePackage.unpack(zip, client)
            version.writeText(p.version)
        } finally { zip.delete() }
    }

    private fun state(): Map<String, String> = runCatching { status.readLines().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.take(it) to l.substring(it + 1) } }.toMap() }.getOrDefault(emptyMap())
    private fun alive(c: Context): Boolean = c.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty().any { it.processName.endsWith(PROCESS) }

    /** Signs the client in for [g]. Throws with the reason when that does not work; the game can then start without. */
    fun start(c: Context, g: GameEntry, stopped: () -> Boolean, progress: (Float) -> Unit) {
        val steam = Shelf.store(StoreId.STEAM)
        val me = steam.ask("launch") as JSONObject
        install(progress)
        // One account, one connection that games count for: ours steps aside.
        runCatching { steam.ask("pause") }
        // In its very first run the client says it is ready before it knows what the account has, and answers no game until then.
        val known = File(home, "Steam/appcache/appinfo")
        val first = known.list().isNullOrEmpty()
        signIn(c, g, me, stopped)
        val until = System.currentTimeMillis() + 30_000
        while (first && System.currentTimeMillis() < until && known.listFiles().orEmpty().maxOfOrNull { it.lastModified() }.let { it == null || System.currentTimeMillis() - it < 2000 }) { if (stopped()) throw Stopped(); Thread.sleep(200) }
    }

    private fun signIn(c: Context, g: GameEntry, me: JSONObject, stopped: () -> Boolean) {
        stop(c)
        status.delete()
        home.mkdirs()
        c.startService(Intent(c, MacSteamService::class.java).putExtra("name", me.getString("name")).putExtra("token", me.getString("token")).putExtra("id", me.optString("id").toLongOrNull() ?: 0L).putExtra("app", g.origin!!.app.toInt()))
        val until = System.currentTimeMillis() + 60_000
        var seen = false
        while (System.currentTimeMillis() < until) {
            if (stopped()) throw Stopped()
            val s = state()
            if (s["state"] == "ready") return
            if (s["state"] in setOf("failed", "login_failed", "stopped")) throw IOException("Steam: ${s["detail"] ?: s["state"]}")
            val here = alive(c)
            if (seen && !here) throw IOException("Steam's client has ended")
            seen = seen || here
            Thread.sleep(200)
        }
        throw IOException("Steam does not answer")
    }

    /** What the game's process needs to find the client. */
    fun environment(g: GameEntry) = mapOf(
        "MACHLATOR_STEAM_LIBDIR" to client.path, "MACHLATOR_STEAM_HOME" to home.path, "MACHLATOR_CLOUD_SAVES" to "off",
        "SteamAppId" to g.origin!!.app, "SteamGameId" to g.origin.app, "Steam3Master" to "127.0.0.1:57343", "SteamClientService" to "127.0.0.1:57344",
        "STEAM_SSL_CERT_FILE" to certificates.path, "MACHLATOR_STEAM_DLC" to g.origin.options["extras"].orEmpty().split('\n').filter { it.isNotEmpty() }.joinToString(","),
    )

    /** After the game: the client signs off, and our own connection comes back. */
    fun end(c: Context) { stop(c); runCatching { Shelf.store(StoreId.STEAM).ask("resume") } }

    private fun stop(c: Context) {
        if (!alive(c)) return
        runCatching { c.startService(Intent(c, MacSteamService::class.java).putExtra("stop", true)) }
        for (i in 0 until 50) { if (!alive(c)) return; Thread.sleep(100) }
    }

    /** The game holds on to it, so that Android does not end the one before the other. */
    fun hold(c: Context) = runCatching { c.bindService(Intent(c, MacSteamService::class.java), object : ServiceConnection { override fun onServiceConnected(n: ComponentName?, b: IBinder?) {}; override fun onServiceDisconnected(n: ComponentName?) {} }, Context.BIND_IMPORTANT or Context.BIND_ABOVE_CLIENT) }

    fun addLog(to: File) { runCatching { if (log.isFile) File(to, "steam-client.log").writeText(log.readText()) } }

    // ---- in its own process

    const val PROCESS = ":macsteam"
    private val certificates get() = File(home, "cacert.pem")

    /** The authorities the phone trusts, in the one file the client reads. */
    private fun trust() {
        val from = listOf("/apex/com.android.conscrypt/cacerts", "/system/etc/security/cacerts").map(::File).firstOrNull { !it.list().isNullOrEmpty() } ?: return
        val (a, b) = "-----BEGIN CERTIFICATE-----" to "-----END CERTIFICATE-----"
        certificates.bufferedWriter().use { w -> for (f in from.listFiles().orEmpty().sortedBy { it.name }) runCatching { f.readText() }.getOrNull()?.let { t -> val s = t.indexOf(a); val e = t.indexOf(b); if (s in 0 until e) w.write(t.substring(s, e + b.length) + "\n") } }
    }

    @android.annotation.SuppressLint("UnsafeDynamicallyLoadedCode")
    internal fun run(i: Intent): Int {
        System.load(File(Mac.dir, "libmlr_steamhost.so").path)
        home.mkdirs(); log.delete()
        trust()
        return SteamHostJni.run(client.path, home.path, certificates.path, i.getStringExtra("name")!!, i.getStringExtra("token")!!, i.getLongExtra("id", 0), i.getIntExtra("app", 0), status.path, log.path)
    }
}

/** Valve's client cannot be unloaded, so its process ends with it. */
class MacSteamService : Service() {
    private val binder = Binder()
    private var worker: Thread? = null
    override fun onBind(i: Intent?): IBinder = binder

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        val busy = worker?.isAlive == true
        if (i == null || i.getBooleanExtra("stop", false)) { if (busy) SteamHostJni.stop() else over() }
        else if (!busy) worker = thread(name = "steam-client") {
            runCatching { MacSteam.run(i) }.onSuccess { android.util.Log.i("DirectGames", "steam client ended: $it") }.onFailure { android.util.Log.w("DirectGames", "steam client", it) }
            over()
        }
        return START_NOT_STICKY
    }

    private fun over() { stopSelf(); Process.killProcess(Process.myPid()) }
}
