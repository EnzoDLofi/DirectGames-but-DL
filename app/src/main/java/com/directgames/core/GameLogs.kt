package com.directgames.core

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.EnumSet

/**
 * What a game itself has written down about a start: Unreal, Unity and the start of Easy Anti-Cheat all
 * leave a log somewhere in the user's folders or beside the game. The newest are put to ours, as
 * "game-<name>", so that nobody has to look for them. Links are not followed: they may lead to the
 * whole phone.
 */
object GameLogs {
    private const val MANY = 8
    private const val MOST = 3L shl 20
    private const val HEAD = 1L shl 20
    /** Folders that write logs of their own which are not about the game, or that are too large to look through. */
    private val others = setOf("steam", "cache", "caches", "gpucache", "code cache", "shadercache", "dxvk", "webcache", "crashpad", "temp", "microsoft")
    private val beside = setOf("logs", "log", "saved", "bepinex", "melonloader", "ue4ss")

    fun home(game: GameEntry): File? = (game.origin?.options?.get("place")?.let(::File) ?: GameNames.own(File(game.exe)) ?: File(game.exe).parentFile)?.takeIf { it.isDirectory }

    fun isLog(name: String): Boolean = name.lowercase().let { n -> n.endsWith(".log") || n.endsWith(".txt") && Regex("(^|[^a-z])(out)?log(s|file)?([^a-z]|$)").containsMatchIn(n) }

    private fun walk(top: File, depth: Int, since: Long, enter: (Path, Int) -> Boolean): List<File> {
        val found = ArrayList<File>(); val base = top.toPath()
        if (!Files.isDirectory(base, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return found
        runCatching {
            Files.walkFileTree(base, EnumSet.noneOf(java.nio.file.FileVisitOption::class.java), depth, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(d: Path, a: BasicFileAttributes) = if (d == base || enter(d, base.relativize(d).nameCount)) FileVisitResult.CONTINUE else FileVisitResult.SKIP_SUBTREE
                override fun visitFile(f: Path, a: BasicFileAttributes): FileVisitResult {
                    if (a.isRegularFile && a.size() > 0 && a.lastModifiedTime().toMillis() >= since && isLog(f.fileName.toString())) found.add(f.toFile())
                    return FileVisitResult.CONTINUE
                }
                override fun visitFileFailed(f: Path, e: IOException) = FileVisitResult.CONTINUE
                override fun postVisitDirectory(d: Path, e: IOException?) = FileVisitResult.CONTINUE
            })
        }
        return found
    }

    /** Logs written since [since], the newest first. [windows]: the game's drive_c; [home]: where the game lies. */
    fun find(windows: File, home: File?, since: Long): List<File> {
        val user = File(windows, "users/steamuser")
        val all = listOf("AppData", "Documents", "Saved Games").flatMap { walk(File(user, it), 9, since) { d, _ -> d.fileName.toString().lowercase() !in others } } +
            // Beside the program only where logs are usual; a game can have a hundred thousand files.
            (home?.let { walk(it, 5, since) { d, n -> n > 1 || d.fileName.toString().lowercase() in beside } } ?: emptyList())
        return all.distinctBy { it.path }.sortedByDescending { it.lastModified() }.take(MANY)
    }

    /** Copies them into [dir]. What is no plain text stays where it is: it could not be cleaned. */
    fun bring(windows: File, home: File?, since: Long, dir: File) {
        dir.listFiles().orEmpty().filter { it.name.startsWith(NAME) }.forEach { it.delete() }
        for (f in find(windows, home, since)) runCatching {
            val text = read(f) ?: return@runCatching
            val base = NAME + f.name.replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").take(80)
            val to = generateSequence(1) { it + 1 }.map { File(dir, if (it == 1) base else base.replaceAfterLast('.', "$it." + base.substringAfterLast('.')).replace(".$it.", "-$it.")) }.first { !it.exists() }
            to.writeText("${f.path.removePrefix(windows.path)}\n\n$text"); to.setLastModified(f.lastModified())
        }
    }

    /** Null when it is not text. Of a very large one the beginning and the end. */
    fun read(f: File): String? {
        val size = f.length()
        val b = java.io.RandomAccessFile(f, "r").use { r ->
            if (size <= MOST) ByteArray(size.toInt()).also { r.readFully(it) }
            else {
                // Even places, or two-byte text would come apart.
                val head = ByteArray(HEAD.toInt()).also { r.readFully(it) }; val rest = ByteArray((MOST - HEAD).toInt()); r.seek((size - rest.size) and 1L.inv()); val n = r.read(rest)
                val wide = head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte()
                head + "\n\n[... ${(size - MOST) / 1024} KB left out here ...]\n\n".toByteArray(if (wide) Charsets.UTF_16LE else Charsets.UTF_8) + rest.copyOf(maxOf(n, 0))
            }
        }
        val text = if (b.size > 1 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) String(b, 2, b.size - 2, Charsets.UTF_16LE) else if (b.any { it == 0.toByte() }) return null else String(b, Charsets.UTF_8)
        return text.takeIf { t -> t.isNotBlank() && t.count { it == '\uFFFD' } <= t.length / 50 }
    }

    const val NAME = "game-"
}
