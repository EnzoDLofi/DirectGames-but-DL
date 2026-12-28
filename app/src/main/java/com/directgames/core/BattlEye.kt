package com.directgames.core

import com.directgames.stores.Engine as Stores
import com.directgames.stores.Owned
import com.directgames.stores.Shelf
import com.directgames.stores.StoreId
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * BattlEye the way its makers and Valve meant it for systems like this one: Valve's "Proton BattlEye
 * Runtime", which hands a game over to BattlEye's own library for Linux. Nothing of it is changed, and
 * whether it lets a game in is BattlEye's to say. The library is made for PCs, so the game runs in x86-64
 * Wine inside Box64.
 */
object BattlEye {
    /** The Wine it is tried with, and the runtime's number at Steam. */
    const val WINE = "11.0-19.1-x86_64"
    private const val RUNTIME = "1161040"

    /** Played on a server that asks for it; these have it on by themselves. */
    private val usual = setOf("304930")

    private val seen = ConcurrentHashMap<String, Boolean>()
    /** Whether the game brings BattlEye: its folder lies beside the program or in one of the three folders above. */
    fun there(game: GameEntry): Boolean = game.app == null && game.exe.isNotEmpty() && seen.getOrPut(game.exe) {
        generateSequence(File(game.exe).parentFile) { it.parentFile }.take(4).any { d -> File(d, "BattlEye").list().orEmpty().any { it.equals("BEClient_x64.dll", true) } }
    }
    /** Rockstar's games with a part that is played alone and one with others; only the second one asks for BattlEye. */
    private val split = setOf("271590", "3240220")
    fun splits(game: GameEntry): Boolean = game.origin?.takeIf { it.store == StoreId.STEAM }?.app in split && there(game)
    /** What such a game can be started as; [GameEntry.battleye] says which, or that it asks. */
    val modes = listOf(false to "Story Mode", true to "GTA Online")
    fun asks(game: GameEntry): Boolean = splits(game) && game.battleye == null

    fun on(game: GameEntry): Boolean = there(game) && (game.battleye ?: (game.origin?.takeIf { it.store == StoreId.STEAM }?.app in usual))

    private val dir get() = File(Paths.files, "stores/parts/battleye")
    private val ready get() = listOf("BEClient_x64.so", "v1/lib64/wine/beclient_x64.so", "v1/lib64/wine/beclient_x64.dll").all { File(dir, it).isFile }
    private val wine get() = Components.list(PartType.WINE).firstOrNull { it.kind == Kind.X86 && Components.sameWine(it.name, WINE) }

    /** The game as it runs with BattlEye. GTA Online looks for the game in Steam, so there it is never started without. */
    fun with(game: GameEntry): GameEntry = if (on(game)) game.copy(origin = if (splits(game)) game.origin!!.let { it.copy(options = it.options + ("start" to "lite") + ("offline" to "off")) } else game.origin, parts = game.parts + (PartType.WINE to (wine?.name ?: throw IOException("BattlEye could not be loaded: x86-64 Wine")))) else game

    /** Gets what is missing: x86-64 Wine once, and the runtime from Steam; that one is looked after every few days. */
    fun bring(online: Boolean, at: (String, Float) -> Unit) {
        if (wine == null) {
            at("x86-64 Wine", 0f)
            val offer = Repo.all.first().offers(PartType.WINE).firstOrNull { "x86_64" in it.name && Components.sameWine(it.name, WINE) } ?: throw IOException("BattlEye could not be loaded: x86-64 Wine")
            Components.download(offer) { at("x86-64 Wine", it) }
        }
        val note = File(dir, ".directgames.json")
        if (ready && (!online || System.currentTimeMillis() - note.lastModified() < 3 * 86_400_000L)) return
        val steam = Shelf.store(StoreId.STEAM)
        if (steam.account == null) { if (ready) return; throw IOException("Sign in to Steam first") }
        at("BattlEye", 0f)
        Stores.watch("battleye", object : Stores.Watcher { override fun at(done: Long, total: Long) = at("BattlEye", if (total > 0) done.toFloat() / total else 0f); override fun says(what: String?) {} })
        try {
            steam.install(Owned(StoreId.STEAM, JSONObject().put("app", RUNTIME).put("title", "Proton BattlEye Runtime").put("data", JSONObject().put("os", "linux").put("port", true))), dir.apply { mkdirs() }, null, emptyList(), "battleye")
            note.setLastModified(System.currentTimeMillis())
        } catch (e: Exception) {
            // What is here still works, most of the time.
            if (!ready) throw e
            android.util.Log.w("DirectGames", "battleye", e)
        } finally { Stores.watch("battleye", null) }
        if (!ready) throw IOException("BattlEye could not be loaded: Steam")
    }

    /**
     * What it needs of Box64: exact flags, because its library is packed in a way that computes with them,
     * and no shortcut for returns, as it changes where it returns to. Games made with Unity get the setting
     * for its Mono, unless the user has picked one. The Rockstar stand-in looks at the first name.
     */
    fun environment(game: GameEntry, runtime: File = dir): Map<String, String> {
        val mono = game.presets[Engine.BOX64] == null && File(File(game.exe).parentFile, "MonoBleedingEdge").isDirectory
        return (if (mono) Presets.all(Engine.BOX64).first { it.id == "UNITY_MONO_BLEEDING_EDGE" }.environment else emptyMap()) +
            mapOf("PROTON_BATTLEYE_RUNTIME" to runtime.path, "BOX64_LD_PRELOAD" to "libdgglibc.so", "BOX64_DYNAREC_SAFEFLAGS" to "2", "BOX64_DYNAREC_CALLRET" to "0")
    }
    const val LIBRARIES = "beclient,beclient_x64=b,n"
}
