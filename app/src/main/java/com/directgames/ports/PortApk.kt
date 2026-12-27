// The rules are DroidDeck's (GPL-3.0, https://github.com/Droid-Deck/DroidDeck, launcher/ports/PortApk.kt), and through it Recompa's.
package com.directgames.ports

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.directgames.core.Paths
import com.directgames.core.Updates
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/** A port's app: whether it is here and which version, whether it is really its maker's, and installing it. */
object PortApk {
    /**
     * OK: signed by a key the list names, or, where it names none, installed from here; only these are updated.
     * UNVERIFIED: nobody says whose key it should be. OLD_KEY: its maker has a new key since, so it has to be
     * uninstalled first. UNKNOWN_SIGNER: somebody else's.
     */
    enum class Trust { OK, UNVERIFIED, OLD_KEY, UNKNOWN_SIGNER }

    class Installed(val pkg: String, val version: String?, val tag: String?, val repo: String?, val trust: Trust = Trust.OK)

    /** Something to tell the user. */
    class Refused(message: String) : IOException(message)

    private val PACKAGE = Regex("[A-Za-z]\\w*(?:\\.[A-Za-z]\\w*)+")
    private val folder get() = File(Paths.files, "ports/apps").apply { mkdirs() }

    /** What was installed from here: release, repo, version code and time. */
    private fun record(pkg: String): File { require(PACKAGE.matches(pkg)) { "not a package name: $pkg" }; return File(folder, pkg) }
    /** One of the lists does not always name the package; what an installation turned out to be is kept. */
    private fun nameRecord(port: PortCatalog.Port) = File(folder, "port." + port.id.replace(Regex("[^A-Za-z0-9._-]"), "_"))
    private val unfit get() = File(folder, "unfit")

    /** Packages that have no code for this phone. */
    fun incompatible(): Set<String> = unfit.takeIf { it.isFile }?.readLines()?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet().orEmpty()
    private fun markUnfit(pkg: String) = unfit.writeText((incompatible() + pkg).joinToString("\n"))

    /** The processors an app has code for; empty when it needs none. */
    internal fun apkAbis(apk: File): Set<String> = runCatching {
        ZipFile(apk).use { z -> z.entries().asSequence().map { it.name }.filter { it.startsWith("lib/") }.mapNotNull { it.split('/').getOrNull(1)?.takeIf { a -> a.isNotEmpty() } }.toSet() }
    }.getOrDefault(emptySet())
    internal fun fits(abis: Set<String>, device: List<String>) = abis.isEmpty() || abis.any { it in device }

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): List<String> = (info.signingInfo?.apkContentsSigners ?: info.signatures).orEmpty().map { c ->
        java.security.MessageDigest.getInstance("SHA-256").digest(c.toByteArray()).joinToString("") { "%02x".format(java.util.Locale.US, it) }
    }

    /** All builds of [port] on the phone, the one installed from here first. */
    fun installed(context: Context, port: PortCatalog.Port): List<Installed> {
        val pm = context.packageManager
        val known = nameRecord(port).takeIf { it.isFile }?.readText()?.trim()?.ifEmpty { null }
        return (listOfNotNull(known) + port.packages).distinct().filter { PACKAGE.matches(it) }.mapNotNull { pkg ->
            val info = runCatching { pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES) }.getOrNull() ?: return@mapNotNull null
            val signers = runCatching { signers(info) }.getOrDefault(emptyList())
            // The note is about one installation; once the app came from elsewhere it no longer counts.
            val lines = record(pkg).takeIf { it.isFile }?.readLines().orEmpty().takeIf { it.getOrNull(2)?.toLongOrNull() == info.longVersionCode && it.getOrNull(3)?.toLongOrNull() == info.lastUpdateTime }.orEmpty()
            val noted = lines.getOrNull(0)?.ifEmpty { null }
            val repo = lines.getOrNull(1)?.ifEmpty { null }
            val forks = port.apks.filter { it.pkg == null || it.pkg == pkg }.ifEmpty { port.apks }
            val owner = owner(forks, signers, repo, noted != null)
            val trust = trust(owner, forks, pkg, signers)
            // Another app under a name that a game engine gives to everybody.
            if (pkg == "com.company.game" && trust == Trust.UNKNOWN_SIGNER) return@mapNotNull null
            val apk = owner ?: forks.firstOrNull { it.repo == repo } ?: forks.first()
            Installed(pkg, info.versionName, noted?.takeIf { apk.repo == repo } ?: identify(info.applicationInfo?.sourceDir, info.versionName, apk), owner?.repo ?: repo, trust)
        }
    }

    /** Whose build an app is: the one whose key has signed it, else, where no key is named, the one installed from here. */
    internal fun owner(forks: List<PortCatalog.Apk>, signers: List<String>, repo: String?, noted: Boolean): PortCatalog.Apk? {
        val signed = forks.filter { f -> f.signers.isNotEmpty() && signers.any { it in f.signers } }
        return signed.firstOrNull { it.repo == repo } ?: signed.firstOrNull() ?: if (noted) forks.firstOrNull { it.repo == repo && it.signers.isEmpty() } else null
    }

    internal fun trust(owner: PortCatalog.Apk?, forks: List<PortCatalog.Apk>, pkg: String, signers: List<String>): Trust = when {
        owner != null -> Trust.OK
        forks.any { f -> f.formerLines.any { (it.pkg == null || it.pkg == pkg) && it.signer != null && it.signer in signers } } -> Trust.OLD_KEY
        forks.all { it.signers.isEmpty() } -> Trust.UNVERIFIED
        else -> Trust.UNKNOWN_SIGNER
    }

    internal fun normalize(version: String) = version.trim().lowercase().removePrefix("version").trim().removePrefix("v").trim()

    internal fun tagFor(apk: PortCatalog.Apk, sha256: String?, version: String?): String? {
        sha256?.let { apk.knownTags[it.lowercase()] }?.let { return it }
        val v = version?.let(::normalize)?.ifEmpty { null } ?: return null
        return apk.tags.ifEmpty { listOf(apk.tag) }.firstOrNull { normalize(it) == v }
    }

    private fun identify(at: String?, version: String?, apk: PortCatalog.Apk): String? = tagFor(apk, if (apk.knownTags.isEmpty()) null else at?.let { sumOf(File(it)) }, version)

    /** Going through a whole app takes a while, so each answer is kept as long as the file is the same. */
    private fun sumOf(f: File): String? {
        val kept = File(folder, "sums.json")
        val all = runCatching { JSONObject(kept.readText()) }.getOrDefault(JSONObject())
        val key = "${f.path}|${f.length()}|${f.lastModified()}"
        all.optString(key).ifEmpty { null }?.let { return it }
        return runCatching { Updates.sum(f) }.getOrNull()?.also { all.put(key, it); runCatching { kept.writeText(all.toString()) } }
    }

    /** The app inside a release that comes as an archive. */
    internal fun unzip(zip: File, entry: Regex?, out: File, path: String? = null, sha256: String? = null): File {
        ZipFile(zip).use { z ->
            val all = z.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".apk", true) }.toList()
            val e = (if (path != null) z.getEntry(path) else if (entry != null) all.firstOrNull { entry.containsMatchIn(it.name.substringAfterLast('/')) } else all.firstOrNull()) ?: throw Refused("There is no app in the download")
            z.getInputStream(e).use { i -> out.outputStream().use { i.copyTo(it) } }
        }
        if (sha256 != null && !sha256.equals(Updates.sum(out), true)) { out.delete(); throw Refused("The download is damaged") }
        return out
    }

    // ---- installing

    fun allowed(context: Context) = context.packageManager.canRequestPackageInstalls()
    fun ask(context: Context) { runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }

    private const val ANSWER = ".PORT"
    private class Answer { val here = CountDownLatch(1); @Volatile var status = -1; @Volatile var says: String? = null; @Volatile var question: Intent? = null }
    private val waiting = ConcurrentHashMap<Int, Answer>()

    /** Checks that [apk] is what the list says, hands it to Android and waits for the user's answer there. Its package, or null when [stop] ended it. */
    fun install(context: Context, port: PortCatalog.Port, build: PortCatalog.Apk, apk: File, stop: () -> Boolean): String? {
        val info = context.packageManager.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES) ?: throw Refused("The download is damaged")
        val pkg = info.packageName
        if (!fits(apkAbis(apk), Build.SUPPORTED_ABIS.toList())) { markUnfit(pkg); throw Refused("This app has no code for this phone's processor") }
        if (build.pkg != null && pkg != build.pkg || build.signers.isNotEmpty() && signers(info).none { it in build.signers }) throw Refused("This is not the app of its maker. It was not installed")
        hear(context.applicationContext)
        val i = context.packageManager.packageInstaller
        val id = i.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(pkg); setSize(apk.length()); if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        })
        val answer = Answer().also { waiting[id] = it }
        try {
            i.openSession(id).use { s ->
                s.openWrite("app", 0, apk.length()).use { o -> apk.inputStream().use { it.copyTo(o, 1 shl 16) }; s.fsync(o) }
                if (stop()) { s.abandon(); return null }
                val back = Intent(context.packageName + ANSWER).setPackage(context.packageName)
                s.commit(PendingIntent.getBroadcast(context, id, back, PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0).intentSender)
            }
            val until = System.currentTimeMillis() + 15 * 60_000L
            while (!answer.here.await(500, TimeUnit.MILLISECONDS)) if (stop() || System.currentTimeMillis() > until) { runCatching { i.abandonSession(id) }; return null }
        } catch (e: Exception) { runCatching { i.abandonSession(id) }; throw e } finally { waiting.remove(id) }
        if (answer.status == PackageInstaller.STATUS_FAILURE_ABORTED) return null
        if (answer.status != PackageInstaller.STATUS_SUCCESS) { if (answer.says?.contains("NO_MATCHING_ABIS") == true) markUnfit(pkg); throw Refused(why(answer.status, answer.says)) }
        val now = context.packageManager.getPackageInfo(pkg, 0)
        record(pkg).writeText("${build.tag}\n${build.repo}\n${now.longVersionCode}\n${now.lastUpdateTime}\n")
        nameRecord(port).writeText(pkg)
        return pkg
    }

    internal fun why(status: Int, says: String?): String = when {
        says?.contains("NO_MATCHING_ABIS") == true || status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "This app does not run on this phone"
        says?.contains("UPDATE_INCOMPATIBLE") == true || status == PackageInstaller.STATUS_FAILURE_CONFLICT -> "Another maker's copy of this app is installed. Uninstall it first"
        says?.contains("VERSION_DOWNGRADE") == true -> "A newer version is installed already"
        status == PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough space"
        status == PackageInstaller.STATUS_FAILURE_INVALID -> "The download is damaged"
        else -> "Android did not install it"
    }

    /** Without the second flag Android may bring back the question of an earlier attempt, and a yes to that installs nothing. */
    private fun show(app: Context, question: Intent) { runCatching { app.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) } }

    /** Android's question once more, for somebody who has left it. */
    fun again(context: Context) { waiting.values.firstNotNullOfOrNull { it.question }?.let { show(context.applicationContext, it) } }

    private var ear: BroadcastReceiver? = null

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    @Synchronized private fun hear(app: Context) {
        if (ear != null) return
        ear = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val a = waiting[i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)] ?: return
                val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) { @Suppress("DEPRECATION") i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.let { a.question = it; show(app, it) }; return }
                a.status = status; a.says = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                if (status != PackageInstaller.STATUS_SUCCESS) android.util.Log.w("DirectGames", "port: $status ${a.says}")
                a.here.countDown()
            }
        }.also { if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(it, IntentFilter(app.packageName + ANSWER), Context.RECEIVER_NOT_EXPORTED) else app.registerReceiver(it, IntentFilter(app.packageName + ANSWER)) }
    }

    // ---- using it

    /** True when an app reads files outside its own folders only after the user has allowed it; Android tells nobody else whether he has. */
    fun wantsFiles(context: Context, pkg: String): Boolean = runCatching { context.packageManager.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS) }.getOrNull()?.requestedPermissions.orEmpty().any { it == "android.permission.MANAGE_EXTERNAL_STORAGE" || it == "android.permission.READ_EXTERNAL_STORAGE" }

    fun openFileAccess(context: Context, pkg: String) {
        val uri = Uri.parse("package:$pkg")
        val all = runCatching { context.packageManager.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS) }.getOrNull()?.requestedPermissions.orEmpty().contains("android.permission.MANAGE_EXTERNAL_STORAGE")
        fun open(action: String) = context.startActivity(Intent(action, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        runCatching { if (all) open(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION) else open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }.recoverCatching { open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }
    }

    fun open(context: Context, pkg: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        return runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }

    fun uninstall(context: Context, pkg: String) { runCatching { context.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
}
