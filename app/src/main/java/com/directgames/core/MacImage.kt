package com.directgames.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.K1rAQu.Machlator.DmgInstaller
import com.directgames.stores.Downloads
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/** Takes a game out of a Mac's disk image (.dmg). The image stays as it is. */
class MacImage(val file: File) {
    private val installer = DmgInstaller(File(Paths.run, "image").apply { mkdirs() })
    /** What is being done, 0 to 1. */
    var progress by mutableFloatStateOf(0f); private set
    var problem by mutableStateOf<String?>(null); private set
    @Volatile private var stopped = false

    /** The game in it. Throws when it holds none that runs here. */
    fun look(): DmgInstaller.Found {
        val all = installer.bundlesIn(file)
        val best = all.filter { it.foreignCpu == null }.maxByOrNull { it.bytes }
        return best ?: throw IOException(if (all.isEmpty()) "No game is in this file" else "Made for Intel Macs only")
    }

    fun install(f: DmgInstaller.Found, storage: File, then: (GameEntry) -> Unit) = thread(name = "image") {
        val to = Downloads.folder(storage, f.name.removeSuffix(".app"))
        try {
            // One that was broken off before is begun anew.
            if (installer.pending() != null) installer.abandon()
            if (File(to, f.name).exists()) throw IOException("The game is there already")
            to.mkdirs()
            val plan = installer.plan(file, f.volumePath, to, keepImage = true)
            if (installer.run(plan, { done, all -> progress = if (all > 0) done.toFloat() / all else 0f }) { stopped } != DmgInstaller.Outcome.DONE) throw IOException("Stopped")
            val b = Mac.main(to) ?: throw IOException("No game is in this file")
            Mac.problem(b)?.let { throw IOException(it) }
            then(Library.add(b.executable!!, b.name, mac = true))
        } catch (e: Exception) {
            android.util.Log.w("DirectGames", "image", e)
            runCatching { installer.abandon() }
            to.delete()
            if (!stopped) problem = e.message ?: "That did not work"
        }
    }

    fun stop() { stopped = true }
}
