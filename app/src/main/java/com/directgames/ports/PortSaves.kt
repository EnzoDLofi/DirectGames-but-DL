package com.directgames.ports

import com.directgames.core.GameEntry
import com.directgames.core.Paths
import com.directgames.core.Saves
import com.directgames.stores.CloudSaves
import com.directgames.stores.Shelf
import com.directgames.stores.StoreId
import com.directgames.stores.StoreProblem
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Steam's cloud for a port that knows none itself. A port keeps its saves where it likes; only two places can be
 * known: the folder of game files it reads, and one the user points to. Off until the user switches it on. As
 * everywhere else nothing is deleted in the cloud, and what is replaced here is backed up first.
 */
object PortSaves {
    class State(val on: Boolean, val folder: String?, val at: Long, val problem: String?, val both: Boolean, /** Null: never looked. */ val possible: Boolean?)

    private fun file(port: PortCatalog.Port) = File(Paths.files, "ports/saves/" + port.id.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json")
    private fun read(port: PortCatalog.Port) = runCatching { JSONObject(file(port).readText()) }.getOrDefault(JSONObject())
    @Synchronized private fun write(port: PortCatalog.Port, how: JSONObject.() -> Unit) { file(port).apply { parentFile!!.mkdirs() }.writeText(read(port).apply(how).toString()) }
    private fun text(o: JSONObject, k: String) = if (o.isNull(k)) null else o.optString(k).ifEmpty { null }

    fun state(port: PortCatalog.Port): State = read(port).let { State(it.optBoolean("on"), text(it, "folder"), it.optLong("at"), text(it, "problem"), it.optBoolean("both"), if (it.has("possible")) it.getBoolean("possible") else null) }
    fun switch(port: PortCatalog.Port, on: Boolean) = write(port) { put("on", on); remove("problem") }

    /** Another folder has nothing to do with what was seen in the one before. */
    fun folder(port: PortCatalog.Port, f: File) = write(port) { put("folder", f.path); remove("seen"); remove("possible"); remove("problem"); put("both", false) }

    /** A folder that can hold a game's saves and nothing else: not a whole storage, and not the phone's own collections. */
    fun fits(f: File, storages: List<File>) = storages.none { it == f || it == f.parentFile && f.name in setOf("Android", "Download", "DCIM", "Pictures", "Documents", "Movies", "Music", "DirectGames") }

    /** The game's number at Steam, if the account has it. */
    fun app(port: PortCatalog.Port): String? = Ports.found[port.id].orEmpty().firstOrNull { it.copy.steam != null && Shelf.owned[StoreId.STEAM].orEmpty().any { o -> o.app == it.copy.steam } }?.copy?.steam

    private fun ask(port: PortCatalog.Port, app: String, what: String): JSONObject {
        val o = read(port)
        // Only a port that reads a folder it names itself is sure to use the files there and not a copy of them.
        val need = port.needs.firstOrNull { it.delivery == PortCatalog.Delivery.SHARED_FOLDER }
        val game = need?.let { Ports.place(port, it) }?.takeIf { File(it).isDirectory }.orEmpty()
        val args = JSONObject().put("app", app).put("folder", game).put("options", JSONObject().put("port", "on").put("saves", text(o, "folder"))).put("seen", o.opt("seen"))
        return (Shelf.store(StoreId.STEAM).ask(what, args, "saves") as JSONObject).also { r ->
            write(port) {
                put("possible", r.optString("verdict") != "none")
                if (r.optString("verdict") != "none" && (what != "cloud_look" || r.optString("verdict") == "same")) { put("seen", r.opt("seen")); put("at", System.currentTimeMillis()); put("both", false); remove("problem") }
            }
        }
    }

    private const val KEEP = 5

    /** The saves of now as a .zip beside those of the Windows games. */
    private fun backUp(port: PortCatalog.Port, paths: List<File>) {
        val all = paths.filter { it.isFile }
        if (all.isEmpty()) return
        val dir = Saves.folder(GameEntry("port", port.game.ifBlank { port.name } + " - Android", "")).apply { mkdirs() }
        val to = File(dir, SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.US).format(Date()) + " auto.zip")
        val next = File(to.path + ".tmp")
        // Their common folder stays out of the names.
        val top = all.map { it.parentFile!! }.reduce { a, b -> generateSequence(a) { it.parentFile }.first { b.startsWith(it) } }
        try { Saves.write(all.associateBy { it.relativeTo(top).path }, "port", next); if (!next.renameTo(to)) throw StoreProblem("The backup could not be written") } finally { next.delete() }
        dir.listFiles().orEmpty().filter { it.name.endsWith(" auto.zip") }.sortedByDescending { it.lastModified() }.drop(KEEP).forEach { it.delete() }
    }

    /** Brings both sides in step; [choose] is asked when both have changed, null leaves that open. Off the main thread. */
    fun sync(port: PortCatalog.Port, choose: ((Long, Long) -> CloudSaves.Side)? = null) {
        val app = app(port) ?: return
        if (Shelf.store(StoreId.STEAM).account == null) return
        try {
            val r = ask(port, app, "cloud_look")
            fun down() { val p = r.optJSONArray("paths"); backUp(port, (0 until (p?.length() ?: 0)).map { File(p!!.getString(it)) }); ask(port, app, "cloud_down") }
            when (r.optString("verdict")) {
                "down" -> down()
                "up" -> ask(port, app, "cloud_up")
                "ask" -> when (choose?.invoke(r.optLong("here"), r.optLong("there"))) { CloudSaves.Side.HERE -> ask(port, app, "cloud_up"); CloudSaves.Side.CLOUD -> down(); else -> write(port) { put("both", true) } }
            }
        } catch (e: Exception) {
            android.util.Log.w("DirectGames", "saves of a port", e)
            write(port) { put("problem", (e as? StoreProblem)?.message ?: "No connection") }
        }
    }
}
