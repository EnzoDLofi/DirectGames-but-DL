package com.directgames.stores

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.directgames.core.GameEntry
import com.directgames.play.Inputs
import com.directgames.play.Screen
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A server that players run. [join]: where the game connects to, [at]: where it answers questions. */
data class GameServer(val at: String, val join: String, val name: String, val map: String, val players: Int, val bots: Int, val max: Int, /** Its time in milliseconds, 0 = not known. */ val ms: Int, val secure: Boolean, /** So many players it names when asked for them; null = it does not say, or was not asked. */ val listed: Int? = null) {
    /** Without bots; those it cannot name do not count. */
    val people get() = (players - bots).coerceAtLeast(0).let { n -> if (listed != null && listed * 2 < n) listed else n }
    val full get() = max in 1..players

    companion object {
        /** More than any of these games lets in. */
        private const val MOST = 128

        /** So many on one address are no servers but stand-ins: they answer from nearby for one that is far away. */
        private const val CROWD = 20
        private val GameServer.host get() = at.substringBefore(':')

        /** Claims a crowd, but nobody is there when asked for names. */
        private fun lies(s: GameServer) = s.max > MOST || s.ms > 0 && s.players >= 10 && (if (s.listed != null) s.listed * 2 < s.players else s.max >= 40 && s.players >= s.max - 2)

        /**
         * What is worth showing, and how many were left out for their invented numbers. Advertisers put dozens of
         * stand-ins for one server everywhere, many of them always full: each server is shown once, its stand-ins
         * only where it is not there itself, and without their time, which is not that of the server.
         */
        fun honest(all: List<GameServer>): Pair<List<GameServer>, Int> {
            val crowds = all.groupingBy { it.host }.eachCount().filterValues { it >= CROWD }.keys
            fun brim(s: GameServer) = s.max >= 40 && s.players >= s.max - 2
            val alike = all.filter(::brim).groupingBy { it.players to it.max }.eachCount().filterValues { it >= 4 }.keys
            val (bad, good) = all.partition { lies(it) || brim(it) && (it.players to it.max) in alike }
            val once = good.map { if (it.host in crowds) it.copy(ms = 0) else it }.sortedWith(compareBy({ it.host in crowds }, { if (it.ms > 0) it.ms else 999 })).distinctBy { Triple(it.name, it.map, it.max) }
            val (own, others) = once.partition { it.host !in crowds }
            return own + others.distinctBy { it.map to it.people } to bad.size
        }

        fun of(o: JSONObject) = GameServer(o.getString("at"), o.optString("join").ifEmpty { o.getString("at") }, clean(o.optString("name")), o.optString("map"), o.optInt("players"), o.optInt("bots"), o.optInt("max"), o.optInt("ms"), o.optBoolean("secure"))

        /** Without the flames, skulls and boxes that are to draw the eye. */
        internal fun clean(name: String): String {
            val s = StringBuilder()
            var i = 0
            while (i < name.length) {
                val c = name.codePointAt(i); i += Character.charCount(c)
                when (Character.getType(c).toByte()) {
                    Character.OTHER_SYMBOL, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED, Character.FORMAT, Character.CONTROL, Character.MODIFIER_SYMBOL, Character.ENCLOSING_MARK, Character.NON_SPACING_MARK -> s.append(' ')
                    else -> s.appendCodePoint(c)
                }
            }
            return s.replace(Regex("\\s+"), " ").trim().trim('|', '-', ' ').ifEmpty { name.trim() }
        }
    }
}

enum class ServerFilter(val title: String) { PEOPLE("People playing"), NEAR("Near me"), STARRED("Favorites"), ALL("All") }

/** What is known of a game's servers while its page is open. */
class ServerList(val game: GameEntry, private val ask: (String, JSONObject) -> Any? = { w, a -> Shelf.store(StoreId.STEAM).ask(w, a, "") }) {
    var all by mutableStateOf<List<GameServer>?>(null); private set
    /** Servers whose numbers cannot be true. */
    var invented by mutableStateOf(0); private set
    var wrong by mutableStateOf<String?>(null); private set
    var loading by mutableStateOf(false); private set

    /** Takes some seconds: the list first, then the times, a few servers after the other. Never on the main thread. */
    fun load(goOn: () -> Boolean = { true }) {
        if (loading) return
        loading = true; wrong = null
        try {
            val answer = ask("game_servers", JSONObject().put("app", game.origin!!.app).put("folder", Launch.place(game).path)) as JSONObject
            val list = answer.optJSONArray("servers").objects()
            android.util.Log.i("DirectGames", "servers of ${game.name}: ${answer.optJSONArray("asked")}, the first: ${list.firstOrNull()}")
            // Nobody can type a password here.
            val open = list.filter { !it.optBoolean("locked") }.map(GameServer::of).distinctBy { it.at }
            var now = open
            fun show() { val (good, bad) = GameServer.honest(now); invented = bad; all = good }
            show()
            for (part in order(now, ServerFilter.PEOPLE, emptySet(), null).let { it + (now - it.toSet()) }.take(360).chunked(60)) {
                if (!goOn()) return
                val said = ask("servers_now", JSONObject().put("at", JSONArray(part.map { it.at }))) as JSONObject
                val asked = part.map { it.at }.toSet()
                android.util.Log.i("DirectGames", "servers: ${said.length()} of ${part.size} answer")
                // Where no one answers the network lets no such questions through.
                if (said.length() == 0) continue
                now = now.mapNotNull { s -> if (s.at !in asked) s else said.optJSONObject(s.at)?.takeIf { !it.optBoolean("locked") }?.let { o -> s.copy(map = o.optString("map").ifEmpty { s.map }, players = o.optInt("players"), bots = o.optInt("bots"), max = o.optInt("max"), ms = o.optInt("ms").coerceAtLeast(1), secure = o.optBoolean("secure"), listed = if (o.has("listed")) o.optInt("listed") else null) } }
                show()
            }
            android.util.Log.i("DirectGames", "servers: $invented invented, the fullest: ${now.sortedByDescending { it.players }.take(12).joinToString { "${it.at} ${it.players}/${it.max} ${it.ms} ms, ${it.listed} named" }}")
        } catch (e: StoreProblem) { wrong = e.message } catch (e: Exception) { android.util.Log.w("DirectGames", "servers", e); wrong = "No connection" } finally { loading = false }
    }

    companion object {
        /** Whether players of this game meet on servers of their own; then its page has a button for them. */
        fun has(g: GameEntry) = g.origin?.store == StoreId.STEAM && g.exe.isNotEmpty() && !g.mac && runCatching { Shelf.store(StoreId.STEAM).ask("has_servers", JSONObject().put("app", g.origin.app)) as? Boolean }.getOrNull() == true

        /** The best ones first: many people, and not far away. */
        fun order(all: List<GameServer>, filter: ServerFilter, starred: Set<String>, map: String?): List<GameServer> = all.filter { (map == null || it.map == map) && when (filter) {
            ServerFilter.PEOPLE -> it.people > 0 && !it.full; ServerFilter.NEAR -> it.ms in 1..90; ServerFilter.STARRED -> it.join in starred; ServerFilter.ALL -> true
        } }.sortedWith(if (filter == ServerFilter.NEAR) compareBy<GameServer> { it.ms }.thenByDescending { it.people } else compareByDescending<GameServer> { it.people > 0 }.thenByDescending { it.people - (if (it.ms > 0) it.ms else 150) / 5 }.thenBy { it.name })

        /** "workshop/125438255/de_dust2_xmas" -> "de_dust2_xmas", and the maps everyone knows by their names. */
        fun mapName(map: String): String = map.substringAfterLast('/').substringAfterLast('\\').let { known[it] ?: it }
        private val known = mapOf("de_dust2" to "Dust II", "de_mirage" to "Mirage", "de_inferno" to "Inferno", "de_nuke" to "Nuke", "de_train" to "Train", "de_cache" to "Cache", "de_overpass" to "Overpass", "de_vertigo" to "Vertigo", "de_ancient" to "Ancient", "de_anubis" to "Anubis", "de_cbble" to "Cobblestone", "de_tuscan" to "Tuscan", "cs_office" to "Office", "cs_italy" to "Italy", "cs_assault" to "Assault", "cs_militia" to "Militia", "cs_agency" to "Agency")

        /** The game's own picture of a map, or of the one it is a version of. */
        fun picture(folder: File, map: String): File? {
            val dir = folder.listFiles()?.map { File(it, "maps") }?.firstOrNull { it.isDirectory } ?: return null
            var n = map.substringAfterLast('/').lowercase()
            while (n.length > 3) { File(dir, "$n.jpg").takeIf { it.isFile }?.let { return it }; if ('_' !in n.substring(3)) return null; n = n.substringBeforeLast('_') }
            return null
        }
    }
}

/**
 * Starts a game on a server. Most take "+connect". The separate Counter-Strike: Global Offensive throws that away
 * ("Deferring connect command!"), and its menu hears no key but the one of its console: there the words lie ready in a
 * file of ours, and we open the console and say them in short, until the game notes that it has heard.
 */
object ServerJoin {
    private const val FILE = "directgames_join"
    private val address = Regex("\\d{1,3}(\\.\\d{1,3}){3}:\\d{1,5}")
    private fun shy(g: GameEntry) = g.origin?.app == "4465480"
    private fun home(g: GameEntry) = File(Launch.place(g), "csgo")

    /** [g] as it is started this time. */
    fun with(g: GameEntry, server: String): GameEntry {
        if (!address.matches(server)) return g
        tidy(g)
        // Without protection these servers would refuse.
        val own = g.arguments.replace(Regex("(^|\\s)-insecure(?=\\s|$)"), "").trim()
        if (!shy(g)) return g.copy(arguments = "$own +connect $server".trim())
        File(home(g), "cfg/$FILE.cfg").writeText("con_enable 1\nbind \"`\" \"toggleconsole\"\nalias dg \"echo DGJOINED; con_logfile \\\"\\\"; toggleconsole; connect $server\"\ncon_logfile \"$FILE.log\"\n")
        return g.copy(arguments = "$own +exec $FILE".trim())
    }

    /** Says it until the game has heard. [wait]: not now, the user is in our menu. */
    fun knock(g: GameEntry, goOn: () -> Boolean, wait: () -> Boolean, seconds: Int = 240) {
        if (!shy(g)) return
        val log = File(home(g), "$FILE.log")
        val end = System.currentTimeMillis() + seconds * 1000L
        while (goOn() && System.currentTimeMillis() < end) {
            Thread.sleep(700)
            if (wait() || Screen.stats().firstMs == 0L || !log.isFile) continue
            for (k in listOf(CONSOLE, D, G, ENTER)) { Inputs.press(k, true); Thread.sleep(40); Inputs.press(k, false); Thread.sleep(if (k == CONSOLE) 350 else 40) }
            repeat(6) { Thread.sleep(250); if (heard(log)) { tidy(g); return } }
        }
        tidy(g)
    }
    internal fun heard(log: File) = runCatching { "DGJOINED" in log.readText() }.getOrDefault(false)

    private fun tidy(g: GameEntry) { if (shy(g)) { File(home(g), "cfg/$FILE.cfg").delete(); File(home(g), "$FILE.log").delete() } }

    private val CONSOLE = 0x29
    private val D = 0x20
    private val G = 0x22
    private val ENTER = 0x1c
}
