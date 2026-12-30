package com.directgames.core

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * The graphics driver and the anti-cheat package we recommend at the moment, from online/recommended.json in the app's
 * repository. A new one reaches everybody who leaves the choice to us without a new version of the app, and changing
 * the file back takes it away again. What the app itself brings counts while nothing else was read; a new version of
 * the app begins with its own parts.
 */
object Recommended {
    private const val LIST = "https://raw.githubusercontent.com/The412Banner/DirectGames/main/online/recommended.json"
    /** Only our own releases. */
    private const val FROM = "https://github.com/The412Banner/"
    private const val HOUR = 3_600_000L

    /** [name]: of a driver; of the anti-cheat package its version. */
    data class Item(val name: String, val url: String, val bytes: Long, val sum: String)

    private val file get() = File(Paths.components, "online.json")
    private fun kept() = runCatching { JSONObject(file.readText()) }.getOrNull()

    /** The driver that was fetched; null: the one of the app. */
    val driver: String? get() = kept()?.optString("driver")?.ifEmpty { null }
    /** Another anti-cheat package than the one the app knows; it is fetched before a game that needs it. */
    val linux: Item? get() = kept()?.let { item(it, "linux", Int.MAX_VALUE) }

    /** An entry of the list, if this version of the app can use it and it is one of ours. */
    internal fun item(o: JSONObject, key: String, app: Int): Item? {
        val e = o.optJSONObject(key) ?: return null
        val i = Item(e.optString("name"), e.optString("url"), e.optLong("bytes"), e.optString("sha256").lowercase())
        return i.takeIf { e.optInt("app") <= app && i.name.isNotBlank() && i.url.startsWith(FROM) && ".." !in i.url && i.bytes > 0 && Regex("[0-9a-f]{64}").matches(i.sum) }
    }

    /** A new version of the app brings its own parts. */
    fun forget() { file.delete() }

    private fun keep(driver: String?, linux: JSONObject?) {
        val o = JSONObject().put("looked", System.currentTimeMillis())
        driver?.let { o.put("driver", it) }; linux?.let { o.put("linux", it) }
        val new = File(file.path + ".new"); new.parentFile?.mkdirs(); new.writeText(o.toString())
        if (!new.renameTo(file)) new.delete()
    }

    /** Reads the list at most once an hour and fetches the driver. Without a connection everything stays as it is. */
    @Synchronized fun look(c: Context) {
        val app = c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode.toInt()
        if (!Phone.current.wantsTurnip || !Components.ready(c)) return
        if (System.currentTimeMillis() - (kept()?.optLong("looked") ?: 0) in 0 until HOUR) return
        runCatching { take(Components.open(LIST).use { it.reader().readText() }, app, Components::open) }
            .onFailure { android.util.Log.w("DirectGames", "recommended", it) }
    }

    internal fun take(text: String, app: Int, open: (String) -> java.io.InputStream) {
        val list = JSONObject(text)
        val linux = list.optJSONObject("linux")?.takeIf { item(list, "linux", app).let { i -> i != null && i.name != EasyAntiCheat.VERSION } }
        val new = item(list, "driver", app)
        val here = Components.list(PartType.DRIVER)
        // Ours already, or one the user has added under the same name.
        val name = when {
            new == null || here.any { it.name == new.name && it.ours && !Components.fetched(it) } -> null
            here.any { it.name == new.name } -> new.name
            else -> { fetch(new, open); new.name }
        }
        val before = driver
        keep(name, linux)
        // The one before stays: a game may be running on it, and it is the way back.
        for (p in here) if (Components.fetched(p) && p.name != name && p.name != before) Wipe.folder(p.dir)
    }

    private fun fetch(i: Item, open: (String) -> java.io.InputStream) {
        val f = File(Paths.files, "recommended.part")
        try {
            val sum = MessageDigest.getInstance("SHA-256")
            open(i.url).use { from -> f.outputStream().use { to -> val b = ByteArray(1 shl 16); while (true) { val n = from.read(b); if (n < 0) break; if (f.length() > i.bytes) throw IOException("The download is damaged"); sum.update(b, 0, n); to.write(b, 0, n) } } }
            if (f.length() != i.bytes || sum.digest().joinToString("") { "%02x".format(it) } != i.sum) throw IOException("The download is damaged")
            f.inputStream().use { Components.addOurs(it, i.name) }
        } finally { f.delete() }
    }
}
