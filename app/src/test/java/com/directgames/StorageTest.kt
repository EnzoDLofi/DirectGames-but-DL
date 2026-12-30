package com.directgames

import com.directgames.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

/** What the app keeps, clears and moves on the phone's storage. */
class StorageTest {
    @get:Rule val temp = TemporaryFolder()

    private fun put(dir: File, path: String, text: String = path) = File(dir, path).apply { parentFile!!.mkdirs(); writeText(text) }
    private fun link(at: File, to: File) { at.parentFile!!.mkdirs(); Files.createSymbolicLink(at.toPath(), to.toPath()) }
    /** Something of the user's outside, which nothing here may touch. */
    private val dear by lazy { temp.newFolder("sdcard").also { put(it, "photos/dear.jpg", "dear") } }
    private fun safe() = assertEquals("dear", File(dear, "photos/dear.jpg").readText())

    // ---- backups of saves

    private val stay = listOf(
        // A folder called cache, logs or tools may hold saves; so may files called .log.
        "users/x/Documents/My Games/Game/Cache/slot1.sav", "users/x/AppData/Local/Game/Saved/SaveGames/slot.sav", "users/x/AppData/Local/Game/Saved/Logs/journey.log", "users/x/Saved Games/Diary/logs/day1.log",
        "users/x/Documents/My Games/Rocket League/TAGame/SaveData/DBE_Production/a.save", "users/x/Documents/My Games/Rocket League/TAGame/Cache/b.save", "users/x/Documents/My Games/Rocket League/TAGame/Config/TASystemSettings.ini",
        "users/x/Documents/Rockstar Games/GTA V/Profiles/F00/SGTA50000", "users/x/Documents/Rockstar Games/Social Club/Titles/GTA V/metadata.dat", "users/x/AppData/Local/Rockstar Games/Social Club/settings.dat", "users/x/AppData/Local/Rockstar Games/GTA V/Overlay/save.dat",
        "users/x/AppData/LocalLow/VRChat/VRChat/LocalPlayerModerations/a.vrcset", "users/x/AppData/LocalLow/VRChat/VRChat/config.json", "users/x/AppData/LocalLow/Studio/Game/Tools/tools.sav", "users/x/AppData/LocalLow/Studio/Game/Player.log.sav", "users/x/AppData/LocalLow/Studio/Game/WebCache/save.dat",
        "users/x/Pictures/VRChat/2026-12/shot.png", "ProgramData/Trackmania/config.json", "ProgramData/Game/Cache/save.dat", "users/x/Documents/Trackmania/Tracks/Cache/mine.Map.Gbx",
    )
    private val away = listOf(
        "users/x/AppData/LocalLow/VRChat/VRChat/Cache-WindowsPlayer/848B/data", "users/x/AppData/LocalLow/VRChat/VRChat/TextureDiskCache-WindowsPlayer/FB/data", "users/x/AppData/LocalLow/VRChat/VRChat/Tools/yt-dlp.exe", "users/x/AppData/LocalLow/Studio/Game/Player.log", "users/x/AppData/LocalLow/Studio/Game/Player-prev.log",
        "users/x/AppData/Local/Rockstar Games/Social Club/Overlay/Renderer/libcef.dll", "users/x/AppData/Local/Rockstar Games/Social Club/Instance 452/Overlay/a", "users/x/Documents/My Games/Rocket League/TAGame/Cache/WebCache/a.jpg", "users/x/Documents/My Games/Rocket League/TAGame/Logs/Launch.log",
        "users/x/AppData/Roaming/EasyAntiCheat/12/34/anticheatlauncher.log", "ProgramData/Trackmania/Cache/6C.jpg",
    )

    @Test fun `only what comes again by itself is left out of the saves`() {
        val c = temp.newFolder("drive_c")
        for (n in stay + away) put(c, n)
        // In the folder the user has named himself everything counts.
        val own = temp.newFolder("own"); put(own, "Logs/a.log"); put(own, "Player.log"); put(own, "WebCache/x")
        link(File(c, "users/x/Desktop/out"), dear)
        assertEquals((stay.map { "windows/$it" } + listOf("game/Logs/a.log", "game/Player.log", "game/WebCache/x")).toSortedSet(), Saves.files(c, own).keys.toSortedSet())
        for (n in away) assertTrue(n, Saves.comesAgain("windows/$n"))
        // They come along when a game changes its Wine.
        val (from, to) = temp.newFolder("g", "a") to temp.newFolder("g2", "b")
        for (n in stay) put(from, "drive_c/$n")
        Saves.move(from, to)
        for (n in stay) assertEquals(n, File(to, "drive_c/$n").readText())
        safe()
    }

    private fun zip(dir: File, name: String, day: Long, vararg names: String, comment: String = "m"): File {
        val c = temp.newFolder()
        val f = File(dir.apply { mkdirs() }, "$name.zip")
        Saves.write(names.associate { "windows/$it" to put(c, it, it.repeat(3)).apply { setLastModified(1_600_000_000_000) } }, comment, f)
        f.setLastModified(1_700_000_000_000 + day * 86_400_000)
        return f
    }

    @Test fun `of the automatic backups the newest two stay, of those made by hand all`() {
        val dir = temp.newFolder("saves")
        for (i in 1L..5) zip(dir, "2026-01-0$i auto", i, stay[0])
        for (i in 1L..4) zip(dir, "2026-01-0$i", i, stay[0])
        put(dir, "note auto.txt"); File(dir, "folder auto.zip").mkdirs()
        val held = File(dir, "2026-01-01 auto.zip").path
        link(File(dir, "photos auto"), dear)
        Saves.thin(dir, 2, setOf(held))
        assertEquals(setOf("2026-01-05 auto.zip", "2026-01-04 auto.zip", "2026-01-01 auto.zip", "2026-01-01.zip", "2026-01-02.zip", "2026-01-03.zip", "2026-01-04.zip", "note auto.txt", "folder auto.zip", "photos auto"), dir.list()!!.toSet())
        safe()
    }

    @Test fun `a backup that cannot be read does not count`() {
        val dir = temp.newFolder("saves")
        for (i in 1L..3) zip(dir, "$i auto", i, stay[0])
        put(dir, "4 auto.zip", "half").setLastModified(1_800_000_000_000)
        Saves.thin(dir, 2, emptySet())
        assertEquals(setOf("2 auto.zip", "3 auto.zip", "4 auto.zip"), dir.list()!!.toSet())
        // With fewer good ones than are to stay nothing goes.
        File(dir, "3 auto.zip").writeText("broken"); File(dir, "3 auto.zip").setLastModified(1_790_000_000_000)
        Saves.thin(dir, 2, emptySet())
        assertEquals(3, dir.list()!!.size)
    }

    @Test fun `an old backup gets smaller and keeps every save`() {
        val dir = temp.newFolder("saves")
        val c = temp.newFolder()
        val big = put(c, away[0]).apply { writeBytes(java.util.Random(1).let { r -> ByteArray(3 shl 20).also(r::nextBytes) }) }
        val f = File(dir, "1 auto.zip")
        Saves.write(stay.associate { "windows/$it" to put(c, it) } + ("windows/" + away[0] to big), "mark", f)
        f.setLastModified(1_700_000_000_000)
        Saves.slim(f)
        assertTrue(f.length() < 100_000); assertEquals(1_700_000_000_000, f.lastModified()); assertEquals(1, dir.list()!!.size)
        ZipFile(f).use { z -> assertEquals("mark", z.comment); assertEquals(stay.size, z.size()); for (n in stay) assertEquals(n, z.getInputStream(z.getEntry("windows/$n")).reader().readText()) }
        // One with little to gain is not touched, nor one that is broken.
        val small = zip(dir, "2 auto", 2, stay[0], away[1]); val was = small.readBytes(); Saves.slim(small); assertArrayEquals(was, small.readBytes())
        val bad = put(dir, "3 auto.zip", "x"); assertTrue(runCatching { Saves.slim(bad) }.isFailure); assertEquals("x", bad.readText())
    }
}
