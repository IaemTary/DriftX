package app.driftx

import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

// <logic>
/** "v1.2", "1.2.0" or "1.1.0-beta.8" -> the numbers before any suffix. */
fun versionParts(v: String): List<Int> =
    Regex("\\d+").findAll(v.removePrefix("v").substringBefore('-')).map { it.value.toIntOrNull() ?: 0 }.toList()

fun isNewerVersion(latest: String, ours: String): Boolean {
    val x = versionParts(latest)
    val y = versionParts(ours)
    for (i in 0 until maxOf(x.size, y.size)) {
        val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
        if (d != 0) return d > 0
    }
    return false
}

/** The APK for this phone's CPU: the first of its ABIs (best first) that an asset names, else the universal one, else any APK. */
fun pickApk(names: List<String>, abis: List<String>): String? {
    val apks = names.filter { it.endsWith(".apk") }
    for (abi in abis) apks.firstOrNull { it.contains(abi) }?.let { return it }
    return apks.firstOrNull { it.contains("universal") } ?: apks.firstOrNull()
}
// </logic>

/** The newest release on GitHub, with the APK that suits this phone. */
class UpdateInfo(val version: String, val notes: String, val file: String, val url: String, val size: Long)

fun parseRelease(json: String, abis: List<String>): UpdateInfo? {
    val rel = JSONObject(json)
    val tag = rel.optString("tag_name")
    if (tag.isBlank()) return null
    val assets = rel.optJSONArray("assets") ?: return null
    val byName = LinkedHashMap<String, JSONObject>()
    for (i in 0 until assets.length()) {
        val a = assets.getJSONObject(i)
        byName[a.optString("name")] = a
    }
    val name = pickApk(byName.keys.toList(), abis) ?: return null
    val a = byName.getValue(name)
    return UpdateInfo(tag.removePrefix("v"), rel.optString("body"), name, a.optString("browser_download_url"), a.optLong("size"))
}

/**
 * Updates from this repo's GitHub releases: finds a newer one, remembers a skipped version, downloads the
 * APK with Android's download service (so it carries on in the background) and hands it to the installer.
 * It only holds state; the screens (banner, popup, settings) read it and call its functions.
 */
object Updater {
    enum class Phase { Idle, Available, Downloading, Ready, Failed }
    enum class Outcome { UpToDate, Found, Error }

    var info by mutableStateOf<UpdateInfo?>(null); private set
    var phase by mutableStateOf(Phase.Idle); private set
    /** 0..1 while downloading. */
    var progress by mutableFloatStateOf(0f); private set
    var problem by mutableStateOf<String?>(null); private set
    var checking by mutableStateOf(false); private set
    /** What the last manual check found; null until one finishes. */
    var outcome by mutableStateOf<Outcome?>(null); private set
    /** This install's version name. */
    var current by mutableStateOf(""); private set
    /** The version the user chose to skip (kept across launches). */
    var skipped by mutableStateOf(""); private set
    /** The cross: hides the banner until the app is opened fresh. */
    var dismissed by mutableStateOf(false); private set

    /** Should the Home banner show right now? */
    val showBanner: Boolean
        get() {
            val i = info ?: return false
            return phase != Phase.Idle && !dismissed && !(phase == Phase.Available && i.version == skipped)
        }

    private const val CHANNEL = "updates"
    private const val NOTIF_ID = 4407
    private var app: Context? = null
    private val main = Handler(Looper.getMainLooper())
    private val prefs get() = app!!.getSharedPreferences("updates", Context.MODE_PRIVATE)
    @Volatile private var polling = false
    private var waitingForPermission = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val id = i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
            if (id == prefs.getLong("dl_id", -2)) main.post { reconcile(fromBroadcast = true) }
        }
    }

    fun init(ctx: Context) {
        val c = ctx.applicationContext
        app = c
        current = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull().orEmpty()
        skipped = prefs.getString("skipped", "").orEmpty()
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT))
        }
        nm.cancel(NOTIF_ID)
        // already running the version we downloaded last time: the file has done its job
        val dv = prefs.getString("dl_version", "").orEmpty()
        if (dv.isNotEmpty() && !isNewerVersion(dv, current)) {
            updateDir(c)?.deleteRecursively()
            prefs.edit().remove("dl_id").remove("dl_version").remove("dl_file").apply()
        }
        ContextCompat.registerReceiver(c, receiver, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), ContextCompat.RECEIVER_EXPORTED)
    }

    /** Looks at GitHub for a newer release. Once per launch on its own; a manual check ignores a skipped version. */
    fun check(manual: Boolean) {
        if (app == null || checking) return
        checking = true
        if (manual) outcome = null
        Thread {
            var got: UpdateInfo? = null
            var error = false
            try {
                val c = URL("https://api.github.com/repos/IaemTary/DriftX/releases/latest").openConnection() as HttpURLConnection
                c.connectTimeout = 8_000
                c.readTimeout = 8_000
                c.setRequestProperty("Accept", "application/vnd.github+json")
                got = parseRelease(c.inputStream.bufferedReader().use { it.readText() }, Build.SUPPORTED_ABIS.toList())
            } catch (_: Throwable) {
                error = true
            }
            main.post { finishCheck(got, error, manual) }
        }.start()
    }

    private fun finishCheck(got: UpdateInfo?, error: Boolean, manual: Boolean) {
        checking = false
        if (error) {
            if (manual) outcome = Outcome.Error
            return
        }
        if (got != null && isNewerVersion(got.version, current)) {
            val same = info?.version == got.version
            info = got
            if (!same) {
                phase = Phase.Available
                progress = 0f
                problem = null
            }
            reconcile(fromBroadcast = false)
            if (manual) outcome = Outcome.Found
            else if (got.version != skipped && phase == Phase.Available) announce(got)
        } else {
            if (phase == Phase.Available || phase == Phase.Idle) {
                info = null
                phase = Phase.Idle
            }
            if (manual) outcome = Outcome.UpToDate
        }
    }

    /** The basic way to say so, until the Home banner takes over. */
    private fun announce(i: UpdateInfo) {
        Drift.notice = Notice(
            "DriftX ${i.version} is available", "${size(i.size)} · you have $current", lasting = true,
            action = "Update" to { Drift.notice = null; download() },
        )
    }

    /** Skip this version: no banner for it again. A newer one still shows. */
    fun skip() {
        val i = info ?: return
        prefs.edit().putString("skipped", i.version).apply()
        skipped = i.version
    }

    /** The cross: out of the way until the app is opened fresh. */
    fun dismiss() {
        dismissed = true
    }

    fun download() {
        val c = app ?: return
        val i = info ?: return
        if (phase == Phase.Ready) { install(); return }
        if (phase != Phase.Available && phase != Phase.Failed) return
        try {
            val dir = updateDir(c) ?: error("no storage")
            dir.mkdirs()
            dir.listFiles()?.forEach { it.delete() }
            val dm = c.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val id = dm.enqueue(
                DownloadManager.Request(Uri.parse(i.url))
                    .setTitle("DriftX ${i.version}")
                    .setDescription("Update")
                    .setDestinationInExternalFilesDir(c, Environment.DIRECTORY_DOWNLOADS, "update/${i.file}")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE),
            )
            prefs.edit().putLong("dl_id", id).putString("dl_version", i.version).putString("dl_file", i.file).apply()
            progress = 0f
            problem = null
            phase = Phase.Downloading
            Drift.notice = Notice("Downloading DriftX ${i.version}", "It installs when it's done. Progress is in your notifications.")
            poll(id)
        } catch (e: Throwable) {
            failDownload("Couldn't start the download")
        }
    }

    /** What state is the saved download in? Picks it up again after a restart, or when it finishes. */
    private fun reconcile(fromBroadcast: Boolean) {
        val c = app ?: return
        val i = info ?: return
        val p = prefs
        val id = p.getLong("dl_id", -1)
        if (id < 0 || p.getString("dl_version", "") != i.version) return
        val dm = c.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        dm.query(DownloadManager.Query().setFilterById(id))?.use { q ->
            if (!q.moveToFirst()) return
            when (q.getInt(q.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    if (apkFile(c, i.file)?.exists() == true) {
                        if (fromBroadcast) finishDownload() else { progress = 1f; phase = Phase.Ready }
                    }
                }
                DownloadManager.STATUS_FAILED -> failDownload("The download didn't finish")
                else -> {
                    if (phase != Phase.Downloading) phase = Phase.Downloading
                    poll(id)
                }
            }
        }
    }

    private fun poll(id: Long) {
        if (polling) return
        polling = true
        Thread {
            try {
                val c = app ?: return@Thread
                val dm = c.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                while (phase == Phase.Downloading) {
                    var status = -1
                    var got = 0L
                    var total = 0L
                    dm.query(DownloadManager.Query().setFilterById(id))?.use { q ->
                        if (q.moveToFirst()) {
                            status = q.getInt(q.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                            got = q.getLong(q.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                            total = q.getLong(q.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                        }
                    }
                    val s = status
                    main.post {
                        if (total > 0) progress = (got.toFloat() / total).coerceIn(0f, 1f)
                        when (s) {
                            DownloadManager.STATUS_SUCCESSFUL -> finishDownload()
                            DownloadManager.STATUS_FAILED -> failDownload("The download didn't finish")
                            -1 -> failDownload("The download was cancelled")
                        }
                    }
                    if (s == DownloadManager.STATUS_SUCCESSFUL || s == DownloadManager.STATUS_FAILED || s == -1) break
                    Thread.sleep(400)
                }
            } finally {
                polling = false
            }
        }.start()
    }

    private fun finishDownload() {
        if (phase == Phase.Ready) return
        progress = 1f
        problem = null
        phase = Phase.Ready
        if (DriftApp.inFront) install() else notifyReady()
    }

    private fun failDownload(why: String) {
        if (phase == Phase.Failed) return
        phase = Phase.Failed
        problem = why
        Drift.notice = Notice("Update download failed", "$why. You can try again.")
    }

    /** Opens Android's installer on the downloaded APK (asking first for the "install unknown apps" permission). */
    fun install() {
        val c = app ?: return
        val i = info ?: return
        val f = apkFile(c, i.file)
        if (f == null || !f.exists()) {
            phase = Phase.Failed
            problem = "The downloaded file is gone"
            return
        }
        if (!c.packageManager.canRequestPackageInstalls()) {
            waitingForPermission = true
            runCatching {
                c.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            return
        }
        runCatching { c.startActivity(installIntent(c, f)) }
    }

    /** Back in the app: carry on with an install that was waiting for the permission. */
    fun onForeground() {
        val c = app ?: return
        (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID)
        if (waitingForPermission && c.packageManager.canRequestPackageInstalls()) {
            waitingForPermission = false
            install()
        }
    }

    /** Android won't let an app open the installer on its own from the background: leave a tap-to-install notification. */
    private fun notifyReady() {
        val c = app ?: return
        val i = info ?: return
        val f = apkFile(c, i.file) ?: return
        val pi = PendingIntent.getActivity(c, 7, installIntent(c, f), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(c, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("DriftX ${i.version} is ready")
            .setContentText("Tap to install")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, n)
    }

    private fun installIntent(c: Context, f: File): Intent =
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(FileProvider.getUriForFile(c, "app.driftx.logs", f), "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun updateDir(c: Context): File? = c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { File(it, "update") }

    private fun apkFile(c: Context, name: String): File? = updateDir(c)?.let { File(it, name) }
}
