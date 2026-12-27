// From DroidDeck (GPL-3.0, https://github.com/Droid-Deck/DroidDeck, launcher/ports/PortMatch.kt), fitted to this app.
package com.directgames.ports

import com.directgames.core.GameEntry
import com.directgames.core.GameNames
import com.directgames.stores.Owned
import com.directgames.stores.StoreId
import java.io.File
import java.nio.file.Files

// Whether the player has the PC game a port needs: installed (with its folder) or only owned in a store.
// A Steam app ID the catalog mentions is matched by ID alone; everything else by title, with Decomp Buddy's rules.
object PortMatch {
    // A game the player owns or has installed. [folder] is set when its files are on this device.
    /** [store]: null for a game added by hand. [entry]: its entry in the library. */
    class Copy(val store: StoreId?, val id: String?, val title: String, val folder: File?, val owned: Owned?, val entry: String?) {
        /** Its number at Steam, if it came from there; one added by hand is only known by its name. */
        val steam get() = id.takeIf { store == StoreId.STEAM }
    }

    enum class How { EXACT, TITLE }

    class Found(val copy: Copy, val how: How) {
        val installed get() = copy.folder != null
    }

    /** The library's games with their folders, then what the accounts own. */
    fun copies(games: List<GameEntry>, owned: Collection<Owned>): List<Copy> {
        val here = games.filter { it.exe.isNotEmpty() }.mapNotNull { g ->
            val folder = g.origin?.options?.get("place")?.let(::File) ?: GameNames.own(File(g.exe)) ?: return@mapNotNull null
            if (!folder.isDirectory) return@mapNotNull null
            Copy(g.origin?.store, g.origin?.app ?: g.steam?.toString(), g.title ?: g.name, folder, null, g.id)
        }.distinctBy { it.folder }
        return here + owned.filter { it.installs }.map { Copy(it.store, it.app, it.title, null, it, null) }
    }

    // Each copy filed under every title a port could ask for it by, so matching is a map lookup per port title.
    class Index(copies: List<Copy>) {
        val byTitle: Map<String, List<Copy>> = HashMap<String, MutableList<Copy>>().also { m ->
            copies.forEach { c -> keys(c.title).forEach { k -> m.getOrPut(k) { mutableListOf() } += c } }
        }
        val bySteamId: Map<String, List<Copy>> = copies.filter { it.steam != null }.groupBy { it.id!! }
    }

    // Best first: installed before owned, an ID match before a title match.
    fun find(port: PortCatalog.Port, index: Index): List<Found> {
        val candidates = port.titles.flatMap { t -> norm(t).let { n -> index.byTitle[n].orEmpty() + index.byTitle[flat(n)].orEmpty() } } +
            port.steamAppIds.flatMap { index.bySteamId[it].orEmpty() }
        return candidates.distinct().mapNotNull { c -> how(port, c)?.let { Found(c, it) } }
            .sortedWith(compareBy({ !it.installed }, { it.how.ordinal }))
            .distinctBy { "${it.copy.store}:${it.copy.id ?: it.copy.title}:${it.copy.folder}" }
    }

    fun find(port: PortCatalog.Port, copies: List<Copy>): List<Found> = find(port, Index(copies))

    internal fun how(port: PortCatalog.Port, copy: Copy): How? {
        if (copy.store == StoreId.STEAM && copy.id in WRONG) return null
        if (copy.store == StoreId.STEAM && port.steamAppIds.isNotEmpty()) return if (copy.id in port.steamAppIds) How.EXACT else null
        // A remake Steam sells under the original's name is another game to a port of the original.
        if (copy.store == StoreId.STEAM && copy.id in REMAKES) return null
        val keys = keys(copy.title)
        return if (port.titles.any { norm(it).let { n -> n in keys || flat(n) in keys } }) How.TITLE else null
    }

    // Steam apps named like the classic a port was made for: DOOM (2016), Resident Evil 2 (2019) and 3 (2020),
    // Need for Speed Most Wanted (2012), Oblivion Remastered. A port made for one of them names its app id.
    /** Numbers the lists give to the wrong game: the port of Need for Speed Most Wanted is of the one of 2005, which Steam has never sold. */
    private val WRONG = setOf("1262560")
    private val REMAKES = setOf("379720", "883710", "952060", "1262560", "2623190")

    // After Decomp Buddy's rules (src/stores.js): a leading possessive ("Sid Meier's") is dropped and store-edition words
    // may follow the title. A subtitle after a colon or dash counts only when it names an edition ("Game of the Year
    // Edition", "Director's Cut") or is a tagline ("Fallout: A Post Nuclear Role Playing Game"); another subtitle is
    // another game ("Fallout: New Vegas", "Half-Life: Alyx"). "Remastered" is left out: those are often new engines.
    private val EDITION = Regex(" (?:goty|game of the year|gold|complete|deluxe|definitive|anniversary|enhanced|classic|steam|gog)(?: edition)?$")
    private val EDITION_WORDS = setOf("goty", "game", "of", "the", "year", "gold", "complete", "deluxe", "definitive", "anniversary", "enhanced",
        "classic", "steam", "gog", "edition", "director", "directors", "s", "cut", "ultimate", "special", "collector", "collectors", "premium",
        "platinum", "hd", "version", "original")
    private val WORD = Regex("[^a-z0-9]+")
    private val MARKS = Regex("[™®©]")
    private val PARENS = Regex("\\([^)]*\\)")
    private val POSSESSIVE = Regex("^[\\w.]+(?: [\\w.]+)?'s ")
    private val OTHER = Regex("[^a-z0-9:–-]+")
    private val SPACES = Regex("\\s+")
    private val SEPARATORS = listOf(":", " -", " –", " :")

    internal fun norm(title: String): String = title.lowercase().replace(MARKS, "").replace("&", " and ")
        .replace(PARENS, " ").replace(POSSESSIVE, "").replace(OTHER, " ").replace(SPACES, " ").trim()

    // The titles a store title answers to: itself, what comes before each subtitle, and itself without an edition.
    internal fun keys(store: String): Set<String> {
        val n = norm(store)
        val out = mutableSetOf(n)
        for (sep in SEPARATORS) {
            var i = n.indexOf(sep)
            while (i > 0) {
                if (minor(n.substring(i + sep.length))) out += n.substring(0, i)
                i = n.indexOf(sep, i + 1)
            }
        }
        EDITION.find(n)?.let { out += n.substring(0, it.range.first) }
        // The same title with or without its punctuation ("The Sims: Legacy Collection", "The Sims™ Legacy Collection").
        out += out.map(::flat)
        return out.filterTo(HashSet()) { it.length >= 2 }
    }

    // A subtitle that leaves the game the same: an edition's name, or a tagline that starts with "a"/"an".
    private fun minor(rest: String): Boolean {
        val words = rest.split(WORD).filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        return words.first() == "a" || words.first() == "an" || words.all { it in EDITION_WORDS } && words.any { it !in setOf("the", "of", "s") }
    }

    internal fun flat(title: String): String = title.replace(Regex("[:–-]"), " ").replace(SPACES, " ").trim()

    internal fun sameGame(wanted: String, store: String): Boolean = keys(store).let { k -> norm(wanted).let { n -> n in k || flat(n) in k } }

    // The file a port names, matched without case, up to 4 folders below [dir].
    // Names come from a remote catalog, so "." and ".." are refused and a match reached through a link that leaves
    // [dir] does not count.
    fun locate(dir: File, name: String, accept: (File) -> Boolean = { true }): File? {
        val parts = name.replace('\\', '/').split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty() || parts.any { it == "." || it == ".." }) return null
        val base = runCatching { dir.canonicalPath.trimEnd('/') + "/" }.getOrNull() ?: return null
        var level = listOf(dir)
        repeat(5) {
            for (d in level) resolve(d, parts, base)?.takeIf(accept)?.let { return it }
            // A linked folder that leads out of [dir] is not searched.
            level = level.flatMap { d -> d.listFiles()?.filter { it.isDirectory && runCatching { it.canonicalPath.startsWith(base) }.getOrDefault(false) }?.sortedBy { it.name }.orEmpty() }
            if (level.size > 400) return null
        }
        return null
    }

    internal fun holdsGame(dir: File, need: PortCatalog.DataNeed?, partial: (String) -> Boolean): Boolean {
        if (!dir.isDirectory) return false
        need?.fileName?.let { name ->
            return locate(dir, name) { it.isFile && !partial(it.path) } != null
        }
        if (partial(dir.path)) return false
        val names = need?.names.orEmpty()
        if (names.isNotEmpty()) return names.all { name -> locate(dir, name) { !partial(it.path) } != null }
        return dir.walkTopDown()
            .onEnter { it == dir || (!Files.isSymbolicLink(it.toPath()) && !partial(it.path)) }
            .any { it.isFile && !it.name.startsWith(PortData.OURS) && !Files.isSymbolicLink(it.toPath()) && !partial(it.path) }
    }

    // Each step of the name must stay inside [inside] (a canonical folder path ending in "/"), so no part of the search
    // walks through a link that leads out of it.
    private fun resolve(base: File, parts: List<String>, inside: String): File? {
        var cur = base
        for ((i, part) in parts.withIndex()) {
            val next = File(cur, part).takeIf { it.exists() } ?: cur.listFiles()?.firstOrNull { it.name.equals(part, ignoreCase = true) } ?: return null
            if (!runCatching { next.canonicalPath.startsWith(inside) }.getOrDefault(false)) return null
            if (i < parts.lastIndex && !next.isDirectory) return null
            cur = next
        }
        return cur
    }
}
