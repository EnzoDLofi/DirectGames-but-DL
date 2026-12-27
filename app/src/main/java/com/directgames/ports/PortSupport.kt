package com.directgames.ports

import com.directgames.core.Artwork
import com.directgames.core.Paths
import java.io.File

/**
 * What a port can do by itself. No list says that, so it is read from what its makers write about it:
 * the two lists and the first page of its project. What nobody mentions stays open.
 */
object PortSupport {
    enum class Thing(val title: String, internal val find: Regex) {
        STEAM("Steam sign-in", Regex("(?:log(?:ged|ging)?|sign(?:ed|ing)?)[- ]?(?:in|into|on|with)\\b[^.!?]{0,60}\\bsteam\\b|\\bsteam\\b[^.!?]{0,20}(?:log[- ]?in|sign[- ]?in|account|guard)|\\bsteam(?: and \\w+)? integration\\b")),
        CLOUD("Cloud saves", Regex("\\b(?:steam |gog |epic )?cloud[- ]?(?:saves?|sync\\w*)\\b|\\bsteam cloud\\b|\\b(?:sync\\w*|upload\\w*|download\\w*)\\b[^.!?]{0,30}\\b(?:cloud|save sync)\\b|\\bsaves?\\b[^.!?]{0,30}\\b(?:in|to|from|with) the cloud\\b|\\bsave[- ]sync\\b|\\bsync\\w*[^.!?]{0,20}\\bsaves?\\b")),
        ACHIEVEMENTS("Achievements", Regex("\\bachievements?\\b")),
        ONLINE("Online play", Regex("\\b(?:online|steam|internet|crossplay) (?:multiplayer|play|co-?op|matches)\\b|\\bmultiplayer\\b|\\bcrossplay\\b")),
        CONTROLLER("Controller", Regex("\\b(?:controllers?|gamepads?)\\b")),
        MODS("Mods", Regex("\\bmods?\\b|\\bworkshop\\b")),
    }

    /** The words that turn a line round: "no achievements", "- [ ] Cloud saves", "cloud saves are planned". */
    private val not = Regex("\\b(?:no|not|non|without|isn't|aren't|don't|doesn't|cannot|can't|won't|lacks?|lacking|missing|disabled|unsupported|unavailable|planned|todo|to-do|future|coming|roadmap|yet|broken|excluded?)\\b|\\[ ]|❌|✖|✗|🚫|⏳")
    /** Headings of lists of what is missing. */
    private val notHere = Regex("\\bnot\\b|n't\\b|limitation|roadmap|to-?do|planned|missing|known issues|future|out of scope|ideas")
    /** Lines about something else that has the same words. */
    private val other = Regex("icloud|cloud gaming|android's cloud|cloud backup|cloud test")

    /** Said by its makers; a thing nobody speaks of is not in it. */
    fun read(text: String): Map<Thing, Boolean> {
        val out = HashMap<Thing, Boolean>()
        var under = false
        // A table's cells and a paragraph's sentences stand for themselves.
        for (line in text.lowercase().replace('’', '\'').split(Regex("\n|(?<=[.!?;])\\s"))) {
            if (line.trimStart().startsWith("#")) under = notHere.containsMatchIn(line)
            if (line.length < 4 || other.containsMatchIn(line)) continue
            val no = under || not.containsMatchIn(line)
            // A long line with a "not" in it may well be about something else, and nobody writes that a controller does not work.
            for (t in Thing.entries) if (t.find.containsMatchIn(line)) { if (!no) out[t] = true else if (line.length < 120 && t != Thing.CONTROLLER && t != Thing.MODS) out.putIfAbsent(t, false) }
        }
        return out
    }

    private const val WEEK = 7 * 24 * 3600_000L

    /** What is known without the net. */
    fun known(port: PortCatalog.Port, repo: String?): Map<Thing, Boolean> = read(words(port) + "\n" + (repo?.let { file(it).takeIf(File::isFile)?.readText() } ?: ""))

    /** The same after a look at the project's first page. Off the main thread. */
    fun look(port: PortCatalog.Port, repo: String?): Map<Thing, Boolean> {
        if (repo != null && REPO.matches(repo)) file(repo).let { f ->
            if (!f.isFile || System.currentTimeMillis() - f.lastModified() > WEEK) runCatching {
                listOf("README.md", "readme.md", "README.MD").firstNotNullOfOrNull { Artwork.ask("https://raw.githubusercontent.com/$repo/HEAD/$it") }?.let { t -> f.parentFile!!.mkdirs(); f.writeText(t.take(300_000)) }
            }
        }
        return known(port, repo)
    }

    private val REPO = Regex("[A-Za-z0-9._-]+/[A-Za-z0-9._-]+")
    private fun file(repo: String) = File(Paths.files, "ports/pages/" + repo.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".md")
    private fun words(p: PortCatalog.Port) = (listOf(p.description) + p.needs.map { it.text }).joinToString("\n")
}
