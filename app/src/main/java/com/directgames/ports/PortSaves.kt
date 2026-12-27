package com.directgames.ports

import com.directgames.core.GameEntry
import com.directgames.core.Paths
import com.directgames.core.Saves
import com.directgames.core.Wipe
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

    private fun file(id: String) = File(Paths.files, "ports/saves/" + id.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json")
    private fun read(id: String) = runCatching { JSONObject(file(id).readText()) }.getOrDefault(JSONObject())
    @Synchronized private fun write(id: String, how: JSONObject.() -> Unit) { file(id).apply { parentFile!!.mkdirs() }.writeText(read(id).apply(how).toString()) }
    private fun text(o: JSONObject, k: String) = if (o.isNull(k)) null else o.optString(k).ifEmpty { null }

    fun state(id: String): State = read(id).let { State(it.optBoolean("on"), text(it, "folder"), it.optLong("at"), text(it, "problem"), it.optBoolean("both"), if (it.has("possible")) it.getBoolean("possible") else null) }

    /** All that a sync needs is kept, so that later the long lists of ports need not be read for it. */
    fun switch(port: PortCatalog.Port, pkg: String, on: Boolean) = write(port.id) { put("id", port.id); put("on", on); put("pkg", pkg); put("app", app(port)); put("name", port.game.ifBlank { port.name }); remove("problem") }

    /** Another folder has nothing to do with what was seen in the one before. */
    fun folder(port: PortCatalog.Port, f: File) = write(port.id) { put("folder", f.path); remove("seen"); remove("possible"); remove("problem"); put("both", false) }

    /** The port behind an app, if its saves are kept in step. */
    fun of(pkg: String): String? = File(Paths.files, "ports/saves").listFiles().orEmpty().firstNotNullOfOrNull { f -> runCatching { JSONObject(f.readText()) }.getOrNull()?.takeIf { it.optBoolean("on") && it.optString("pkg") == pkg }?.optString("id")?.ifEmpty { null } }

    /**
     * Only a port that reads a folder it names itself is sure to use the files there and not a copy of them; that
     * folder counts then. Reads the disk.
     */
    fun note(port: PortCatalog.Port) {
        val need = port.needs.firstOrNull { it.delivery == PortCatalog.Delivery.SHARED_FOLDER }
        val at = need?.let { Ports.place(port, it) }?.takeIf { File(it).isDirectory }
        if (at != text(read(port.id), "game")) write(port.id) { put("game", at); remove("seen"); remove("possible") }
    }

    /** A folder that can hold a game's saves and nothing else: not a whole storage, and not the phone's own collections. */
    fun fits(f: File, storages: List<File>) = storages.none { it == f || it == f.parentFile && f.name in setOf("Android", "Download", "DCIM", "Pictures", "Documents", "Movies", "Music", "DirectGames") }

    /** The game's number at Steam, if the account has it. */
    fun app(port: PortCatalog.Port): String? = Ports.found[port.id].orEmpty().firstOrNull { it.copy.steam != null && Shelf.owned[StoreId.STEAM].orEmpty().any { o -> o.app == it.copy.steam } }?.copy?.steam

    private fun args(app: String, folder: String, saves: String?, seen: Any?) = JSONObject().put("app", app).put("folder", folder).put("options", JSONObject().put("port", "on").put("saves", saves)).put("seen", seen)

    private fun ask(id: String, app: String, what: String): JSONObject {
        val o = read(id)
        val args = args(app, text(o, "game")?.takeIf { File(it).isDirectory }.orEmpty(), text(o, "folder"), o.opt("seen"))
        return (steam(what, args) as JSONObject).also { r ->
            write(id) {
                put("possible", r.optString("verdict") != "none")
                if (r.optString("verdict") != "none" && (what != "cloud_look" || r.optString("verdict") == "same")) { put("seen", r.opt("seen")); put("at", System.currentTimeMillis()); put("both", false); remove("problem") }
            }
        }
    }

    /** The way to Steam; tests put their own in place. */
    internal var steam: (String, JSONObject) -> Any? = { what, args -> Shelf.store(StoreId.STEAM).ask(what, args, "saves") }
    internal var signedIn: () -> Boolean = { Shelf.store(StoreId.STEAM).account != null }

    private const val KEEP = 5

    /** The saves of now as a .zip beside those of the Windows games. [cloud]: they are the cloud's, of which the first ones always stay. */
    internal fun backUp(name: String, paths: List<File>, cloud: Boolean = false) {
        val all = paths.filter { it.isFile }
        if (all.isEmpty()) return
        val end = if (cloud) " cloud.zip" else " auto.zip"
        val dir = Saves.folder(GameEntry("port", "$name - Android", "")).apply { mkdirs() }
        val to = File(dir, SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.US).format(Date()) + end)
        val next = File(to.path + ".tmp")
        // Their common folder stays out of the names.
        val top = all.map { it.parentFile!! }.reduce { a, b -> generateSequence(a) { it.parentFile }.first { b.startsWith(it) } }
        try { Saves.write(all.associateBy { it.relativeTo(top).path }, "port", next); if (!next.renameTo(to)) throw StoreProblem("The backup could not be written") } finally { next.delete() }
        dir.listFiles().orEmpty().filter { it.name.endsWith(end) }.sortedByDescending { it.name }.drop(KEEP).dropLast(if (cloud) 1 else 0).forEach { it.delete() }
    }

    /**
     * What the cloud has, as a .zip on the phone: a port's save may be of no use to the PC game, and Steam keeps no
     * older ones. [load] is the engine's "cloud_down"; it gets empty folders in place of the real ones. Throws when
     * the cloud's saves cannot be had, and then nothing may go up.
     */
    internal fun keepCloud(name: String, game: Boolean, own: Boolean, load: (folder: String, saves: String?) -> Unit) {
        val at = File(Paths.files, "ports/cloud").apply { Wipe.folder(this); mkdirs() }
        try {
            val folder = File(at, "game").apply { mkdirs() }
            val saves = File(at, "saves").apply { mkdirs() }
            load(if (game) folder.path else "", if (own) saves.path else null)
            backUp(name, at.walkTopDown().filter { it.isFile }.toList(), cloud = true)
        } finally { Wipe.folder(at) }
    }

    /** Brings both sides in step; [choose] is asked when both have changed, null leaves that open. Off the main thread. */
    fun sync(id: String, choose: ((Long, Long) -> CloudSaves.Side)? = null) {
        val o = read(id)
        val app = text(o, "app") ?: return
        if (!signedIn()) return
        try {
            val r = ask(id, app, "cloud_look")
            fun down() { val p = r.optJSONArray("paths"); backUp(text(o, "name") ?: id, (0 until (p?.length() ?: 0)).map { File(p!!.getString(it)) }); ask(id, app, "cloud_down") }
            fun up() {
                keepCloud(text(o, "name") ?: id, text(o, "game")?.let { File(it).isDirectory } == true, text(o, "folder") != null) { folder, saves -> steam("cloud_down", args(app, folder, saves, null)) }
                ask(id, app, "cloud_up")
            }
            when (r.optString("verdict")) {
                "down" -> down()
                "up" -> up()
                "ask" -> when (choose?.invoke(r.optLong("here"), r.optLong("there"))) { CloudSaves.Side.HERE -> up(); CloudSaves.Side.CLOUD -> down(); else -> write(id) { put("both", true) } }
            }
        } catch (e: Exception) {
            android.util.Log.w("DirectGames", "saves of a port", e)
            write(id) { put("problem", (e as? StoreProblem)?.message ?: "No connection") }
        }
    }
}
