package com.directgames.stores

import android.content.Context
import com.directgames.core.GameEntry
import com.directgames.core.Paths
import com.directgames.core.Registry
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Rockstar's games want the Rockstar Games Launcher around them. Here the store engine
 * (native/stores/src/shop/rockstar) signs the user in and gets the Social Club's files, and
 * native/rockstar stands in for the launcher: it starts the game and hands it the sign-in.
 */
object Rockstar {
    private val known = ConcurrentHashMap<String, Boolean>()

    /** Told by what the game itself says to the launcher. For 64-bit games from Steam so far. */
    fun on(game: GameEntry): Boolean = game.app == null && !game.mac && game.exe.isNotEmpty() && game.origin?.store == StoreId.STEAM && known.getOrPut(game.exe) { File(game.exe).parentFile?.list().orEmpty().any { it.equals("title.rgl", true) } }

    /** With Steam ("lite") or with Rockstar alone ("goldberg"); empty: not chosen yet. The game's own program without either is not one of them. */
    fun way(o: Origin): String = o.options["start"].orEmpty().takeIf { it == "lite" || it == "goldberg" } ?: ""
    val ways = listOf("lite" to "Steam", "goldberg" to "Rockstar only")

    private val store get() = Shelf.store(StoreId.ROCKSTAR)
    private fun prefix(game: GameEntry) = File(game.folder, "windows")

    /**
     * Gets the sign-in and the files, puts what the game looks for into its Windows, and gives the program to
     * start instead. With SteamLite ([lite]) it is Steam's client that starts it; then this gives null.
     */
    fun start(context: Context, game: GameEntry, exe: File, lite: Boolean, arguments: List<String>, log: File?, say: (String) -> Unit): List<String>? {
        if (store.account == null) throw IOException("Sign in to Rockstar Games first")
        if (!Launch.online(context)) throw IOException("No connection to the store")
        val prefix = prefix(game)
        // In place before anything is handed over.
        File(Paths.libraries, "libdgrockstar.so").copyTo(File(prefix, "drive_c/Program Files/Rockstar Games/Launcher/Launcher.exe"), overwrite = true)
        val args = JSONObject().put("exe", exe.path).put("root", Launch.place(game).path).put("prefix", prefix.path).put("parts", File(Paths.files, "stores/parts").apply { mkdirs() }.path)
            .put("arguments", JSONArray(arguments)).put("log", log?.path ?: "").put("steam", game.origin?.app ?: "").put("spec", if (lite) File(prefix, "drive_c/${game.origin!!.app}.spec").path else "")
        Engine.watch("rockstar", object : Engine.Watcher { override fun at(done: Long, total: Long) {}; override fun says(what: String?) { say(what ?: "") } })
        val r = try { store.ask("begin", args, "rockstar") as JSONObject } catch (e: SignedOut) { Shelf.problems[StoreId.ROCKSTAR] = e.message ?: ""; throw e } finally { Engine.watch("rockstar", null) }
        val values = r.getJSONArray("registry").let { a -> (0 until a.length()).map { a.getJSONArray(it) } }
        for ((file, list) in values.groupBy { it.getString(0) }) Registry(File(prefix, "$file.reg")).apply { for (v in list) raw(v.getString(1), v.getString(2), v.getString(3)) }.save()
        return if (lite) null else listOf(r.getString("program"))
    }

    /** A sign-in the game did not take must not stay behind. */
    fun ended(game: GameEntry) { runCatching { store.ask("ended", JSONObject().put("prefix", prefix(game).path)) } }
}
