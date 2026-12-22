package app.driftx

import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.provider.Settings
import android.system.Os
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class TState { Request, Waiting, Xfer, Done, Failed, Declined, Cancelled }

data class FileItem(val name: String, val size: Long)
data class Device(val id: String, val name: String, val kind: String, val drift: Boolean = false)
data class TrustedDevice(val id: String, val name: String, val auto: Boolean)
data class Notice(val title: String, val detail: String?, val lasting: Boolean = false, val action: Pair<String, () -> Unit>? = null)

class Transfer(
    val share: Long,
    val incoming: Boolean,
    peer: String,
    val files: List<FileItem>,
    pin: String?,
    val drift: Boolean = false,
    trusted: Boolean = false,
    val texts: Int = 0,
    val textKind: String? = null,
) {
    var peer by mutableStateOf(peer)
    var pin by mutableStateOf(pin)
    var trusted by mutableStateOf(trusted)
    private var stateValue by mutableStateOf(TState.Request)
    var state: TState
        get() = stateValue
        set(v) {
            stateValue = v
            if (v == TState.Done || v == TState.Failed || v == TState.Cancelled) History.add(this)
        }
    var done by mutableLongStateOf(0L)
    var total by mutableLongStateOf(files.sumOf { it.size })
    var bps by mutableFloatStateOf(0f)
    var medium by mutableStateOf<String?>(null)
    var text by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)
    /** Outgoing: what was sent, so a failed send can be tried again without finding it again. */
    var sent: Outbox? = null
    /** When it started moving, and whether we've said it's stuck on Bluetooth. */
    var movingSince = 0L
    var warnedSlow = false
    var warnedBt = false
    var warnedCoChannel = false
    /** On a fast link: since when it has been slow (0 = it isn't), and whether we said so. */
    var slowSince = 0L
    var warnedWeak = false
    val saved = mutableStateListOf<String>()
    val savedUris = mutableStateListOf<Uri>()
    val savedPaths = mutableStateListOf<String>()
    var savedCount = 0
    init {
        repeat(files.size) {
            savedPaths.add("")
            savedUris.add(Uri.EMPTY)
        }
    }
    val progress get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f

    /** The title inside a sentence ("wants to share a link"); file names keep their case. */
    val phrase: String get() = if (files.size == 1) title else title.replaceFirstChar { it.lowercase() }

    val title: String
        get() = when {
            files.size == 1 -> files[0].name
            files.size > 1 -> "${files.size} files"
            textKind == "url" -> "A link"
            texts > 0 -> "Some text"
            else -> "Nothing"
        }
}

enum class Visibility { TenMinutes, Always, Hidden }

data class CustomFolder(val uri: String, val label: String)

/** App state + the core. One per process; the UI observes it (Compose state, main thread only). */
object Drift {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    private var core: Core? = null
    private var p2pFreq: Int? = null
    private var multicast: WifiManager.MulticastLock? = null

    var name by mutableStateOf("")
    var started by mutableStateOf(false)
    var visibility by mutableStateOf(Visibility.TenMinutes)
        private set
    var visibleUntil by mutableLongStateOf(0L)
    var scanning by mutableStateOf(false)
    val devices = mutableStateListOf<Device>()
    val transfers = mutableStateListOf<Transfer>()
    var trusted by mutableStateOf(listOf<TrustedDevice>())
    var notice by mutableStateOf<Notice?>(null)
    /** Things waiting to be sent while the user picks a device (from Share or the picker). */
    var outbox by mutableStateOf<Outbox?>(null)

    /** A folder the user picked (Storage Access Framework tree); null = use savePreset. */
    var saveTree by mutableStateOf<Uri?>(null)
        private set
    /** Preset folder when saveTree is null: "DriftX" (Download/DriftX), "Download", or "Quick Share". */
    var savePreset by mutableStateOf("DriftX")
        private set
    /** Saved custom folders (up to 4). */
    val customFolders = mutableStateListOf<CustomFolder>()
    var collisionMode by mutableStateOf("rename")
        private set
    var trustedAliasMap by mutableStateOf(mapOf<String, String>())
        private set
    /** Show the link type (Bluetooth, Wi-Fi Direct...) in the status line and transfer screen. */
    var linkDetails by mutableStateOf(false)
        private set
    /** Ink (default), Monolith or Field, as on the desktop. */
    var look by mutableStateOf(Look.Ink)
        private set
    private val prefs get() = app.getSharedPreferences("drift", Context.MODE_PRIVATE)

    val visible get() = visibility != Visibility.Hidden
    val rootDriftDir: File
        get() = File(Environment.getExternalStorageDirectory(), "DriftX")

    private fun checkAllFilesAccess(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

    var allFilesAccess by mutableStateOf(false)
        private set

    private var coreDir: String? = null

    val downloadDir: File
        get() = if (allFilesAccess) rootDriftDir
                else File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "DriftX")

    fun init(ctx: Context) {
        if (core != null) return
        app = ctx.applicationContext
        // links to files from earlier sends (nothing is being sent yet)
        runCatching { File(app.cacheDir, "send").deleteRecursively() }
        runCatching { File(app.cacheDir, "zipsend").deleteRecursively() }
        name = prefs.getString("name", null)?.takeIf { it.isNotBlank() } ?: systemName()
        linkDetails = prefs.getBoolean("link_details", false)
        look = runCatching { Look.valueOf(prefs.getString("look", null) ?: "Ink") }.getOrDefault(Look.Ink)
        collisionMode = prefs.getString("collision_mode", null) ?: "rename"
        trustedAliasMap = runCatching {
            val o = JSONObject(prefs.getString("trusted_aliases", "{}") ?: "{}")
            val m = LinkedHashMap<String, String>()
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = o.optString(k)
                if (v.isNotBlank()) m[k] = v
            }
            m
        }.getOrDefault(emptyMap())
        savePreset = prefs.getString("save_preset", null) ?: "DriftX"
        val persisted = app.contentResolver.persistedUriPermissions.map { it.uri.toString() }.toSet()
        runCatching {
            prefs.getString("custom_folders", null)?.let { raw ->
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val u = o.optString("uri")
                    val lbl = o.optString("label")
                    if (u.isNotEmpty() && u in persisted && customFolders.size < 4) {
                        customFolders += CustomFolder(u, lbl.ifEmpty { labelForTree(Uri.parse(u)) })
                    }
                }
            }
        }
        // keep the picked folder only while we still hold its permission
        saveTree = prefs.getString("save_tree", null)?.let(Uri::parse)
            ?.takeIf { u -> app.contentResolver.persistedUriPermissions.any { it.uri == u && it.isWritePermission } }
        // migrate a previously saved single custom tree into customFolders
        saveTree?.let { t ->
            val u = t.toString()
            if (customFolders.none { it.uri == u } && customFolders.size < 4) {
                customFolders += CustomFolder(u, labelForTree(t))
                saveCustomFolders()
            }
        }
        val c = Core { e -> main.post { onEvent(e) } }
        core = c
        multicast = (app.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createMulticastLock("drift-mdns").apply { setReferenceCounted(false); acquire() }
        allFilesAccess = checkAllFilesAccess()
        val dir = downloadDir
        dir.mkdirs()
        coreDir = dir.absolutePath
        val cfg = JSONObject()
            .put("device_name", name)
            .put("download_dir", dir.absolutePath)
            .put("data_dir", app.filesDir.absolutePath)
        DeviceKey.secretHex(app)?.let { cfg.put("device_secret", it) }
        started = c.start(cfg)
        if (started) show(if (prefs.getBoolean("always_visible", false)) Visibility.Always else Visibility.TenMinutes)
        else notice = Notice("DriftX couldn't start", "Restart the app.", lasting = true)
        if (!allFilesAccess) {
            notice = Notice(
                "Save straight to DriftX folder",
                "Android 12+ needs All files access to create DriftX at the root of storage. Until allowed, files save to Download/DriftX.",
                lasting = true,
                action = "Allow" to { requestAllFilesAccess() },
            )
        }
    }

    private fun systemName() = Settings.Global.getString(app.contentResolver, "device_name")?.takeIf { it.isNotBlank() } ?: Build.MODEL

    // ---------------------------------------------------------------- settings

    /** What phones and PCs see. Blank = the phone's own name. */
    fun rename(n: String) {
        val v = n.trim().take(40)
        prefs.edit().putString("name", v).apply()
        name = v.ifEmpty { systemName() }
        cmd("settings", "device_name" to name)
    }

    fun useLook(l: Look) {
        look = l
        prefs.edit().putString("look", l.name).apply()
    }

    fun useCollisionMode(mode: String) {
        collisionMode = mode
        prefs.edit().putString("collision_mode", mode).apply()
    }

    fun setTrustedAlias(id: String, alias: String) {
        val m = trustedAliasMap.toMutableMap()
        if (alias.isBlank()) m.remove(id) else m[id] = alias.trim().take(40)
        trustedAliasMap = m
        val o = JSONObject()
        for ((k, v) in m) o.put(k, v)
        prefs.edit().putString("trusted_aliases", o.toString()).apply()
    }

    fun showLinkDetails(on: Boolean) {
        linkDetails = on
        prefs.edit().putBoolean("link_details", on).apply()
    }

    /** A folder from the system picker, or null for Download/DriftX. */
    fun saveInto(tree: Uri?) {
        if (tree == null) savePresetTo("DriftX") else addCustomFolder(tree)
    }

    private fun saveCustomFolders() {
        val arr = JSONArray()
        for (f in customFolders) arr.put(JSONObject().put("uri", f.uri).put("label", f.label))
        prefs.edit().putString("custom_folders", arr.toString()).apply()
    }

    private fun labelForTree(t: Uri): String {
        val id = runCatching { DocumentsContract.getTreeDocumentId(t) }.getOrNull() ?: return "Chosen folder"
        if (t.authority == "com.android.externalstorage.documents") {
            val (vol, path) = id.split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            val root = if (vol == "primary") "" else "SD card"
            return listOf(root, path).filter { it.isNotEmpty() }.joinToString("/").ifEmpty { "Internal storage" }
        }
        val name = runCatching {
            app.contentResolver.query(DocumentsContract.buildDocumentUriUsingTree(t, id), arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: return "Chosen folder"
        return if (t.authority == "com.android.providers.downloads.documents" && name != "Download") "Download/$name" else name
    }

    /** Add or select a custom folder (max 4 saved). */
    fun addCustomFolder(tree: Uri) {
        val cr = app.contentResolver
        runCatching { cr.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        val uriStr = tree.toString()
        val label = labelForTree(tree)
        val existing = customFolders.indexOfFirst { it.uri == uriStr }
        if (existing >= 0) {
            customFolders[existing] = CustomFolder(uriStr, label)
        } else if (customFolders.size < 4) {
            customFolders += CustomFolder(uriStr, label)
        }
        saveCustomFolders()
        saveTree = tree
        prefs.edit().putString("save_tree", uriStr).putString("save_preset", savePreset).apply()
    }

    /** Switch to a saved custom folder. */
    fun selectCustomFolder(uri: String) {
        val u = Uri.parse(uri)
        runCatching { app.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        saveTree = u
        prefs.edit().putString("save_tree", uri).apply()
    }

    /** Remove a saved custom folder (only the × button calls this). */
    fun removeCustomFolder(uri: String) {
        val idx = customFolders.indexOfFirst { it.uri == uri }
        if (idx < 0) return
        customFolders.removeAt(idx)
        saveCustomFolders()
        runCatching {
            app.contentResolver.releasePersistableUriPermission(
                Uri.parse(uri),
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        if (saveTree?.toString() == uri) {
            saveTree = null
            prefs.edit().putString("save_tree", null).putString("save_preset", savePreset).apply()
        }
    }

    /** Choose one of the preset folders without deleting saved custom folders. */
    fun savePresetTo(preset: String) {
        saveTree = null
        savePreset = preset
        prefs.edit().putString("save_tree", null).putString("save_preset", preset).apply()
    }

    /** "Download/DriftX", preset folder, or the picked folder as the user knows it. */
    val saveLabel: String
        get() {
            val t = saveTree
            if (t == null) {
                return when (savePreset) {
                    "Download" -> "Download"
                    "Quick Share" -> "Download/Quick Share"
                    else -> if (allFilesAccess) "DriftX" else "Download/DriftX"
                }
            }
            return customFolders.firstOrNull { it.uri == t.toString() }?.label ?: labelForTree(t)
        }

    /**
     * The core writes into Download/DriftX (it needs a real path); with a picked folder each finished file
     * then moves there through the storage framework. One local copy; a file handle from Kotlin would
     * avoid it (later).
     */
    private fun presetDir(preset: String): File {
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        return when (preset) {
            "Download" -> downloads
            "Quick Share" -> File(downloads, "Quick Share")
            else -> downloadDir
        }
    }

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (f.exists()) {
            f = File(dir, "$base ($i)$ext")
            i++
        }
        return f
    }

    private fun categoryForName(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "apk", "apks", "xapk", "apkm", "obb", "aab", "ipa", "app", "exe", "msi", "msix", "msixbundle", "appx", "appxbundle", "dmg", "pkg", "deb", "rpm" -> "Apps"
            "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst", "lz4", "iso", "cab" -> "Compressed"
            "mp4", "mkv", "webm", "avi", "mov", "wmv", "flv", "m4v", "3gp", "3g2", "ts", "mts", "m2ts", "mpg", "mpeg", "ogv", "rmvb", "asf", "vob" -> "Videos"
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "tif", "tiff", "svg", "raw", "dng", "cr2", "nef", "arw", "orf", "rw2", "avif", "jfif" -> "Photos"
            "mp3", "m4a", "aac", "wav", "flac", "ogg", "oga", "opus", "wma", "amr", "mid", "midi", "mka", "aiff", "ape" -> "Audio"
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "csv", "tsv", "epub", "mobi", "rtf", "odt", "ods", "odp" -> "Documents"
            else -> "Other"
        }
    }

    private fun moveToPreset(preset: String, path: String, categorize: Boolean, done: (Uri?, String?) -> Unit) = Thread {
        runCatching {
            val f = File(path)
            val destRoot = presetDir(preset)
            destRoot.mkdirs()
            val rel = runCatching { f.parentFile!!.relativeTo(downloadDir).path }.getOrDefault("")
            var safeRel = sanitizeRelPath(rel)
            if (safeRel == "file" || safeRel.startsWith("file/")) safeRel = safeRel.removePrefix("file").trimStart('/')
            val name = sanitizeFileName(f.name)
            val destParent = when {
                !categorize -> if (safeRel.isNotEmpty()) File(destRoot, safeRel).apply { mkdirs() } else destRoot
                safeRel.isEmpty() -> File(destRoot, categoryForName(name)).apply { mkdirs() }
                safeRel == "Folders" || safeRel.startsWith("Folders/") -> File(destRoot, safeRel).apply { mkdirs() }
                else -> File(destRoot, "Folders/$safeRel").apply { mkdirs() }
            }
            val candidate = File(destParent, name)
            var dest = candidate
            val existing = candidate.exists() && f.canonicalPath != candidate.canonicalPath
            var skip = false
            if (existing) {
                when (collisionMode) {
                    "skip" -> { skip = true; dest = candidate }
                    "overwrite" -> { runCatching { candidate.delete() }; dest = candidate }
                    else -> dest = uniqueFile(destParent, name)
                }
            }
            val finalPath = if (skip) {
                runCatching { f.delete() }
                candidate.absolutePath
            } else if (f.canonicalPath == dest.canonicalPath) {
                dest.absolutePath
            } else if (f.renameTo(dest)) {
                dest.absolutePath
            } else {
                f.inputStream().use { inp -> dest.outputStream().use { out -> inp.copyTo(out, 1 shl 20) } }
                f.delete()
                dest.absolutePath
            }
            var d = f.parentFile
            while (d != null && d != downloadDir && d.delete()) d = d.parentFile
            finalPath
        }.onSuccess { finalPath ->
            runCatching { MediaScannerConnection.scanFile(app, arrayOf(finalPath), null, null) }
            main.post { done(null, finalPath) }
        }.onFailure {
            main.post { done(null, null) }
        }
    }.start()

    private fun findChildDoc(tree: Uri, parent: Uri, name: String): Uri? {
        val cr = app.contentResolver
        val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        cr.query(kids, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == name && c.getString(2) != DocumentsContract.Document.MIME_TYPE_DIR) {
                    return DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                }
            }
        }
        return null
    }

    private fun moveToTree(tree: Uri, path: String, done: (Uri?) -> Unit) = Thread {
        val r = runCatching {
            val f = File(path)
            val cr = app.contentResolver
            var parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val rel = runCatching { f.parentFile!!.relativeTo(downloadDir).path }.getOrDefault("")
            var safeRel = sanitizeRelPath(rel)
            if (safeRel == "file" || safeRel.startsWith("file/")) safeRel = safeRel.removePrefix("file").trimStart('/')
            synchronized(treeLock) {
                for (part in safeRel.split('/').filter { it.isNotBlank() && it != "." }) parent = childDir(tree, parent, part)
            }
            val name = sanitizeFileName(f.name)
            val existing = findChildDoc(tree, parent, name)
            var doc: Uri? = null
            var skip = false
            if (existing != null) {
                when (collisionMode) {
                    "skip" -> { skip = true; doc = existing }
                    "overwrite" -> {
                        runCatching { DocumentsContract.deleteDocument(cr, existing) }
                    }
                    else -> {}
                }
            }
            if (doc == null) {
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream"
                doc = DocumentsContract.createDocument(cr, parent, mime, name) ?: error("couldn't create $name")
            }
            if (!skip) {
                cr.openOutputStream(doc!!)?.use { out -> f.inputStream().use { it.copyTo(out, 1 shl 20) } }
                f.delete()
            } else {
                runCatching { f.delete() }
            }
            var d = f.parentFile
            while (d != null && d != downloadDir && d.delete()) d = d.parentFile
            doc!!
        }
        r.exceptionOrNull()?.let { android.util.Log.w("Drift", "move to picked folder failed; kept in Download/DriftX", it) }
        main.post { done(r.getOrNull()) }
    }.start()

    /** Files finish on separate threads: two making the same folder at once would get "Show" and "Show (1)". */
    private val treeLock = Any()

    /** The folder called `name` inside `parent` in the chosen tree (made if it isn't there yet). */
    private fun childDir(tree: Uri, parent: Uri, name: String): Uri {
        val cr = app.contentResolver
        val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        cr.query(kids, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == name && c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    return DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                }
            }
        }
        return DocumentsContract.createDocument(cr, parent, DocumentsContract.Document.MIME_TYPE_DIR, name) ?: error("couldn't create folder $name")
    }

    private fun cmd(c: String, vararg kv: Pair<String, Any?>) {
        val o = JSONObject().put("c", c)
        for ((k, v) in kv) o.put(k, v)
        core?.send(o)
    }

    // ---------------------------------------------------------------- visibility

    private val hide = Runnable { show(Visibility.Hidden) }

    fun show(v: Visibility) {
        visibility = v
        if (v != Visibility.Hidden) prefs.edit().putBoolean("always_visible", v == Visibility.Always).apply()
        main.removeCallbacks(hide)
        if (v == Visibility.TenMinutes) {
            visibleUntil = System.currentTimeMillis() + 10 * 60_000
            main.postDelayed(hide, 10 * 60_000)
        } else visibleUntil = 0
        cmd("visibility", "everyone" to (v != Visibility.Hidden))
        VisibleService.visibilityChanged()
    }

    fun requestAllFilesAccess() {
        notice = null
        runCatching {
            app.startActivity(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                    .setData(Uri.parse("package:${app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun onForeground() {
        val now = checkAllFilesAccess()
        if (now != allFilesAccess) {
            allFilesAccess = now
            if (now && notice?.title == "Save straight to DriftX folder") notice = null
        }
        if (coreDir != downloadDir.absolutePath) {
            restartCore()
        }
    }

    private fun restartCore() {
        core?.stop()
        core = null
        val dir = downloadDir
        dir.mkdirs()
        coreDir = dir.absolutePath
        val nc = Core { e -> main.post { onEvent(e) } }
        core = nc
        val cfg = JSONObject()
            .put("device_name", name)
            .put("download_dir", dir.absolutePath)
            .put("data_dir", app.filesDir.absolutePath)
        DeviceKey.secretHex(app)?.let { cfg.put("device_secret", it) }
        started = nc.start(cfg)
        if (started) show(visibility)
    }

    /** Re-announce visibility (mDNS/BLE) after a transfer, in case the core paused it. */
    fun reannounce() {
        if (visibility != Visibility.Hidden) cmd("visibility", "everyone" to true)
    }

    // what the core last asked of Bluetooth, to replay once permission is granted (first launch)
    private var lastListen: Triple<String, Int, ByteArray>? = null
    private var lastAdvert: ByteArray? = null

    fun permissionsChanged() {
        lastListen?.let { (uuid, port, token) -> runCatching { Bluetooth.listen(app, uuid, port, token) } }
        runCatching { Bluetooth.advertise(app, lastAdvert) }
        if (scanning) runCatching {
            Bluetooth.stopScan(app)
            Bluetooth.startScan(app) { data -> cmd("ble_seen", "data" to data.joinToString("") { "%02x".format(it) }) }
        }
    }

    fun qrHost(on: Boolean, band24: Boolean = false) {
        P2p.preferredBand = if (band24) android.net.wifi.p2p.WifiP2pConfig.GROUP_OWNER_BAND_2GHZ else android.net.wifi.p2p.WifiP2pConfig.GROUP_OWNER_BAND_5GHZ
        cmd("qr_host", "on" to on, "band" to if (band24) "2g" else "5g")
    }

    fun scan(on: Boolean) {
        if (scanning == on) return
        scanning = on
        if (!on) devices.clear()
        cmd("scan", "on" to on)
        // Quick Share adverts heard over BLE go to the core (it parses them, like on Windows)
        if (on) Bluetooth.startScan(app) { data -> cmd("ble_seen", "data" to data.joinToString("") { "%02x".format(it) }) }
        else Bluetooth.stopScan(app)
    }

    // ---------------------------------------------------------------- shares

    fun freeSpaceForDestination(): Long? {
        if (saveTree != null) return null
        val dir = when (savePreset) {
            "Download" -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            "Quick Share" -> File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Quick Share")
            else -> downloadDir
        }
        return runCatching { dir.mkdirs(); dir.usableSpace }.getOrNull()
    }

    fun respond(t: Transfer, accept: Boolean, always: Boolean = false, automatic: Boolean = false) {
        if (accept) {
            val free = freeSpaceForDestination()
            if (free != null && t.total > 0 && free < t.total + 50_000_000L) {
                if (automatic) {
                    cmd("respond", "share" to t.share, "accept" to false)
                    t.state = TState.Declined
                    Notices.remove(app, t.share)
                } else {
                    notice = Notice("Not enough space", "Need ${size(t.total)} but only ${size(free)} free in the destination.", lasting = true)
                }
                return
            }
        }
        if (accept && !VisibleService.ensure(app)) {
            if (!automatic) notice = Notice("Open DriftX to accept", "Android couldn't start background sharing.")
            return
        }
        cmd("respond", "share" to t.share, "accept" to accept)
        if (accept && always) { cmd("trust", "share" to t.share); t.trusted = true }
        t.state = if (accept) TState.Xfer else TState.Declined
        Notices.remove(app, t.share)
        VisibleService.transferChanged()
    }

    /**
     * A transfer still on Bluetooth 35 s after it started moving (and big enough to matter): say why
     * once, with the fix. Usually the phone's Wi-Fi is off (Wi-Fi Direct goes with it) or its hotspot
     * is on (this phone can't run a hotspot and a Wi-Fi Direct group at once).
     */
    private fun checkMedium(t: Transfer) {
        val m = t.medium ?: return
        if (m == "bluetooth" && t.total >= 20_000_000L && !t.warnedBt) {
            t.warnedBt = true
            t.warnedSlow = true
            notice = Notice("Using Bluetooth (slow)", "Wi-Fi Direct didn't connect. Cancel and retry after turning Wi-Fi on for both devices.", lasting = true, action = "Cancel" to { cancel(t) })
            return
        }
        if ((m == "direct" || m == "phone_hosted") && !t.warnedCoChannel) {
            val wifi = app.getSystemService(WifiManager::class.java)
            @Suppress("DEPRECATION")
            val info = runCatching { wifi?.connectionInfo }.getOrNull()
            val onWifi = wifi?.isWifiEnabled == true && info != null && info.networkId != -1 && info.ssid != null && info.ssid != "<unknown ssid>"
            if (onWifi) {
                t.warnedCoChannel = true
                notice = Notice("Phone is on Wi-Fi and Wi-Fi Direct", "Both share the radio, so speed may be halved. Disconnect from your Wi-Fi network for full speed.", lasting = true, action = "Wi-Fi settings" to { runCatching { app.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } })
            }
        }
    }

    private fun checkStuckOnBluetooth(t: Transfer) {
        if (t.warnedSlow || t.state != TState.Xfer || t.total < 4_000_000) return
        if (t.medium != null && t.medium != "bluetooth") return
        val now = System.currentTimeMillis()
        if (t.movingSince == 0L) { t.movingSince = now; return }
        if (now - t.movingSince < 35_000) return // a first Wi-Fi Direct link waits on a tap here
        t.warnedSlow = true
        val wifi = app.getSystemService(WifiManager::class.java)
        fun open(action: String) = runCatching { app.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        notice = when {
            wifi?.isWifiEnabled == false -> Notice("Wi-Fi is off", "This transfer is stuck on Bluetooth. Turn Wi-Fi on for a direct link; you don't need to join a network.",
                lasting = true, action = "Turn on" to { notice = null; open(Settings.Panel.ACTION_WIFI) })
            hotspotOn() -> Notice("Your hotspot is on", "It blocks a direct link, so this is on Bluetooth. Turn it off, or connect the PC to it.",
                lasting = true, action = "Hotspot" to { notice = null; if (open("android.settings.TETHER_SETTINGS").isFailure) open(Settings.ACTION_WIRELESS_SETTINGS) })
            else -> Notice("Still on Bluetooth", "If you're asked to connect to ${t.peer}, accept it for a direct link. Otherwise check Wi-Fi is on on both devices.", lasting = true)
        }
    }

    /**
    * A fast link that stays slow (under 8 MB/s for 10 s, on a big enough file): usually distance. On a
    * hotspot, Wi-Fi 6 mode can do it too (measured: ~3 MB/s on Wi-Fi 6, 82 MB/s on Wi-Fi 5).
    */
    private fun checkSlowLink(t: Transfer) {
        if (t.warnedWeak || t.state != TState.Xfer || t.total < 200_000_000) return
        val m = t.medium ?: return
        if (m == "bluetooth") return
        val now = System.currentTimeMillis()
        if (t.bps >= 8_000_000 || t.bps <= 0f) { t.slowSince = 0L; return }
        if (t.slowSince == 0L) { t.slowSince = now; return }
        if (now - t.slowSince < 10_000) return
        t.warnedWeak = true
        val hotspot = m == "same_hotspot" || m == "hotspot" || hotspotOn()
        notice = Notice(
            "Slow link: you may be too far from ${t.peer}",
            "Move the devices closer." + if (hotspot) " (On a hotspot, Wi-Fi 6 can slow it down too: set the hotspot to Wi-Fi 5.)" else "" + (if (p2pFreq != null && p2pFreq in 2400..2500) " Wi-Fi Direct is on 2.4 GHz; 5 GHz is faster." else ""),
            lasting = true,
            action = if (hotspot) "Hotspot" to {
                notice = null
                runCatching { app.startActivity(Intent("android.settings.TETHER_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                Unit
            } else null,
        )
    }

    /** Our hotspot is up: a Wi-Fi interface with an address that isn't a Wi-Fi network we joined. */
    private fun hotspotOn(): Boolean = runCatching {
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val joined = cm.allNetworks.filter { cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true }
            .flatMap { cm.getLinkProperties(it)?.linkAddresses.orEmpty().map { a -> a.address } }.toSet()
        java.net.NetworkInterface.getNetworkInterfaces().toList().any { ni ->
            ni.isUp && !ni.isLoopback && !ni.name.startsWith("p2p") &&
                (ni.name.startsWith("wlan") || ni.name.startsWith("ap") || ni.name.startsWith("swlan")) &&
                ni.inetAddresses.toList().any { it is java.net.Inet4Address && it !in joined }
        }
    }.getOrDefault(false)

    /**
     * Settings > Log: hand the core's log to the share sheet (email, chat, Drive...), so people can
     * report a problem without adb. It's a copy: the core keeps writing its own. The log restarts
     * when Drift does, so this is the session that just happened.
     */
    fun shareLog(ctx: Context) {
        runCatching {
            val src = File(app.filesDir, "core.log")
            val dir = File(app.cacheDir, "logs").apply { mkdirs() }
            val out = File(dir, "drift-phone.log")
            src.copyTo(out, overwrite = true)
            val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "app.driftx.logs", out)
            val send = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, "DriftX log")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(Intent.createChooser(send, "Share DriftX log").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { notice = Notice("Couldn't share the log", it.message) }
    }

    /** "0.2.10" > "0.2.9": compared number by number. */

    private fun externalDocUri(dir: File): Uri? = runCatching {
        val root = Environment.getExternalStorageDirectory().canonicalPath
        val path = dir.canonicalPath
        val rel = if (path == root) "" else path.removePrefix(root).trimStart('/')
        DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:" + rel)
    }.getOrNull()

    fun openFolderPath(ctx: Context, path: String) {
        val dir = File(path).parentFile ?: return
        val uri = externalDocUri(dir)
        if (uri != null) {
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { ctx.startActivity(intent) }.isSuccess) return
        }
        runCatching { ctx.startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun openSavedLocation(ctx: Context, t: Transfer) {
        val tree = saveTree
        val firstPath = t.savedPaths.firstOrNull { it.isNotBlank() }
        if (firstPath != null) {
            openFolderPath(ctx, firstPath)
            return
        }
        if (tree != null) {
            val rootId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull()
            if (rootId != null) {
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (runCatching { ctx.startActivity(intent) }.isSuccess) return
            }
        } else {
            val dir = when (savePreset) {
                "Download" -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                "Quick Share" -> File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Quick Share")
                else -> downloadDir
            }
            val uri = externalDocUri(dir)
            if (uri != null) {
                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (runCatching { ctx.startActivity(intent) }.isSuccess) return
            }
        }
        runCatching { ctx.startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun findSavedFile(name: String): String? {
        val base = sanitizeFileName(name.substringAfterLast('/'))
        val rel = sanitizeRelPath(name)
        val roots = listOfNotNull(
            rootDriftDir, downloadDir,
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "DriftX"),
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Quick Share"),
        ).distinctBy { it.absolutePath }
        fun walk(dir: File, depth: Int): File? {
            if (depth < 0 || !dir.isDirectory) return null
            val files = dir.listFiles() ?: return null
            for (f in files) if (f.isFile && f.name == base) return f
            if (depth == 0) return null
            for (f in files) if (f.isDirectory) walk(f, depth - 1)?.let { return it }
            return null
        }
        for (root in roots) {
            if (rel.isNotEmpty()) {
                val direct = File(root, rel)
                if (direct.isFile) return direct.absolutePath
            }
            val direct2 = File(root, base)
            if (direct2.isFile) return direct2.absolutePath
            walk(root, 6)?.let { return it.absolutePath }
        }
        return null
    }

    fun cancel(t: Transfer) = cmd("cancel", "share" to t.share)
    fun untrust(id: String) {
        if (id in trustedAliasMap) setTrustedAlias(id, "")
        cmd("untrust", "id" to id)
    }

    /**
     * Walk a folder tree from OpenDocumentTree and return every file URI plus a relative
     * path under the picked folder name (LocalSend-style: "Series/Season 1/ep01.mkv").
     */
    fun collectTree(treeUri: Uri): Pair<List<Uri>, List<String>> {
        val uris = mutableListOf<Uri>()
        val names = mutableListOf<String>()
        val cr = app.contentResolver
        val rootId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return uris to names
        val rootDoc = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
        val rootName = runCatching {
            cr.query(rootDoc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Folder"

        fun walk(docId: String, prefix: String) {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            cr.query(
                children,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                ),
                null, null, null,
            )?.use { c ->
                val iId = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val iName = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val iMime = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (c.moveToNext()) {
                    val id = c.getString(iId) ?: continue
                    val name = c.getString(iName)?.takeIf { it.isNotBlank() } ?: continue
                    if (name.startsWith(".")) continue
                    val mime = c.getString(iMime)
                    val rel = if (prefix.isEmpty()) name else "$prefix/$name"
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walk(id, rel)
                    } else {
                        uris += DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                        names += rel.replace('\\', '/')
                    }
                }
            }
        }
        walk(rootId, rootName)
        return uris to names
    }

    /** `collectTree` off the main thread (a big folder takes a while to list); `done` runs back on it. */
    fun readTree(tree: Uri, done: (List<Uri>, List<String>) -> Unit) = Thread {
        val (uris, names) = runCatching { collectTree(tree) }.getOrDefault(emptyList<Uri>() to emptyList<String>())
        main.post { done(uris, names) }
    }.start()

    /** Send what's in the outbox to a device. Content URIs become paths the core can open:
     *  a symlink named like the file, pointing at our open descriptor. */
    fun send(device: Device) {
        val box = outbox ?: return
        if (!VisibleService.ensure(app)) {
            notice = Notice("Couldn't start sharing", "Keep DriftX open and try again.")
            return
        }
        outbox = null
        val pending = PendingSend(box)
        pendingSends.addLast(pending)
        VisibleService.transferChanged()
        val dir = File(app.cacheDir, "send/${System.nanoTime()}").apply { mkdirs() }
        val paths = JSONArray()
        val names = JSONArray()
        for ((i, uri) in box.uris.withIndex()) {
            val pfd = runCatching { app.contentResolver.openFileDescriptor(uri, "r") }.getOrNull() ?: continue
            pending.fds += pfd
            val given = box.names.getOrNull(i)?.takeIf { it.isNotBlank() }
            val rel = given ?: (displayName(uri) ?: "file").replace('/', '_').replace('\\', '_')
            val safeRel = sanitizeRelPath(rel).ifBlank { "file" }
            val link = File(dir, "f$i")
            runCatching { Os.symlink("/proc/self/fd/${pfd.fd}", link.absolutePath) }.onSuccess {
                paths.put(link.absolutePath)
                names.put(safeRel)
            }
        }
        val texts = JSONArray()
        box.text?.let { texts.put(JSONObject().put("kind", if (it.startsWith("http://") || it.startsWith("https://")) "url" else "text").put("body", it)) }
        pending.texts = texts.length()
        pending.kind = box.text?.let { if (it.startsWith("http://") || it.startsWith("https://")) "url" else "text" }
        pending.dir = dir
        if (paths.length() == 0 && texts.length() == 0) {
            pendingSends.remove(pending)
            pending.release()
            VisibleService.transferChanged()
            notice = Notice("Couldn't read ${if (box.uris.size == 1) "the file" else "those files"}", "The app that shared it didn't let DriftX open it. Try sharing again, or pick it with Send.")
            return
        }
        cmd("send", "device" to device.id, "paths" to paths, "names" to names, "texts" to texts)
    }

    /** A send handed to the core, until it shows up as a transfer. Each keeps its own descriptors, closed
     *  when that send ends (one shared list closed every send's files when any one ended). */
    private class PendingSend(val box: Outbox) {
        val fds = mutableListOf<ParcelFileDescriptor>()
        var texts = 0
        var kind: String? = null
        var dir: File? = null
        fun release() {
            fds.forEach { runCatching { it.close() } }
            fds.clear()
            dir?.deleteRecursively()
        }
    }

    private val pendingSends = ArrayDeque<PendingSend>()
    private val sendsByShare = HashMap<Long, PendingSend>()
    val preparingSend get() = pendingSends.isNotEmpty()
    var savingFiles = 0
        private set

    /** "Send <this>": app name(s), or fixed-order counts Apps•Photos•Files•Folders. */
    fun outboxTitle(): String {
        val box = outbox ?: return ""
        if (box.uris.isEmpty()) {
            return when {
                box.text != null && (box.text.startsWith("http://") || box.text.startsWith("https://")) -> "a link"
                box.text != null -> "some text"
                else -> ""
            }
        }
        val kinds = if (box.kinds.size == box.uris.size) box.kinds
                    else box.uris.indices.map { i -> box.kinds.getOrNull(i) ?: "file" }
        val appEntries = LinkedHashMap<String, String>()
        for ((i, k) in kinds.withIndex()) {
            if (k.startsWith("app|")) {
                val parts = k.split("|", limit = 3)
                val pkg = parts.getOrNull(1) ?: i.toString()
                val label = parts.getOrNull(2) ?: ""
                if (pkg !in appEntries) appEntries[pkg] = label
            }
        }
        val appCount = appEntries.size
        val mediaCount = kinds.count { it == "media" }
        val fileCount = kinds.count { it == "file" || it.isEmpty() }
        val folderCount = kinds.withIndex()
            .filter { it.value == "folder" }
            .mapNotNull { (i, _) -> box.names.getOrNull(i)?.substringBefore('/')?.takeIf { r -> r.isNotBlank() } }
            .distinct().size

        if (appCount > 0 && mediaCount == 0 && fileCount == 0 && folderCount == 0) {
            return if (appCount == 1) {
                appEntries.values.first().ifBlank { "1 app" }
            } else {
                val first = appEntries.values.first()
                val rest = appCount - 1
                if (first.isNotBlank()) "$first + $rest app${if (rest == 1) "" else "s"}"
                else "$appCount apps"
            }
        }
        val parts = ArrayList<String>()
        if (appCount > 0) parts += "$appCount App${if (appCount == 1) "" else "s"}"
        if (mediaCount > 0) parts += "$mediaCount Photo${if (mediaCount == 1) "" else "s"}"
        if (fileCount > 0) parts += "$fileCount File${if (fileCount == 1) "" else "s"}"
        if (folderCount > 0) parts += "$folderCount Folder${if (folderCount == 1) "" else "s"}"
        return parts.joinToString("•")
    }

    private fun displayName(uri: Uri): String? =
        runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    // ---------------------------------------------------------------- events

    private fun find(share: Long) = transfers.firstOrNull { it.share == share }

    private fun onEvent(e: JSONObject) {
        val share = e.optLong("share", -1)
        when (e.optString("t")) {
            "ready" -> {}
            "wifi_join" -> {
                val req = e.getLong("req")
                Wifi.join(app, req, e.getString("ssid"), e.getString("password")) { net, err ->
                    cmd("wifi_joined", "req" to req, "net" to net, "error" to err)
                }
            }
            "wifi_leave" -> Wifi.leave(app, e.getLong("req"))
            "hosting" -> {
                if (e.optBoolean("on", true)) {
                    Qr.onHosting(
                        e.optString("ssid"), e.optString("password"),
                        e.optString("device_name"), e.optString("ip"),
                        e.optInt("frequency", -1),
                    )
                } else Qr.onHostingStopped()
            }
            "p2p_host" -> {
                val req = e.getLong("req")
                P2p.serve(app, req) { c, err ->
                    p2pFreq = c?.frequency
                    cmd("p2p_hosted", "req" to req, "ssid" to c?.ssid, "password" to c?.password,
                        "device_name" to c?.deviceName, "frequency" to c?.frequency, "error" to err)
                    if (err == null && c != null && c.frequency in 2400..2500 && notice == null) {
                        notice = Notice(if (P2p.preferredBand == android.net.wifi.p2p.WifiP2pConfig.GROUP_OWNER_BAND_5GHZ) "Wi-Fi Direct on 5 GHz" else "Wi-Fi Direct on 2.4 GHz", "5 GHz is faster. If speed is low, try again.", lasting = true)
                    }
                }
            }
            "p2p_unhost" -> P2p.unserve(app, e.getLong("req"))
            "wifi_connect" -> {
                val conn = e.getLong("conn")
                Wifi.connect(e.getLong("req"), e.getString("ip"), e.getInt("port")) { fd, err ->
                    cmd("wifi_connected", "conn" to conn, "fd" to fd, "error" to err)
                }
            }
            "bt_advertise" -> {
                lastAdvert = e.optString("data").takeIf { !e.isNull("data") && it.isNotEmpty() }?.let { Bluetooth.hex(it) }
                Bluetooth.advertise(app, lastAdvert)
            }
            "bt_listen" -> {
                val l = Triple(e.getString("uuid"), e.getInt("port"), Bluetooth.hex(e.getString("token")))
                lastListen = l
                Bluetooth.listen(app, l.first, l.second, l.third)
            }
            "bt_connect" -> Bluetooth.connect(app, e.getString("mac"), e.getString("uuid"), e.getInt("port"), Bluetooth.hex(e.getString("token")))
            "warning" -> {
                val text = e.optString("text")
                val detail = e.optString("detail").ifEmpty { null }
                if (Qr.hosting && (text.contains("QR", ignoreCase = true) || text.contains("Wi-Fi Direct", ignoreCase = true))) {
                    Qr.onHostingStopped()
                }
                notice = Notice(text, detail, lasting = true, action = "Share log" to { shareLog(app) })
            }
            "device_found" -> {
                val d = Device(e.getString("id"), e.optString("name"), e.optString("kind"), e.optBoolean("drift"))
                devices.removeAll { it.id == d.id }
                devices += d
                Qr.onDeviceFound(d)
            }
            "device_lost" -> devices.removeAll { it.id == e.optString("id") }
            "incoming" -> {
                val files = e.optJSONArray("files").items { FileItem(sanitizeRelPath(it.optString("name")), it.optLong("size")) }
                val t = Transfer(
                    share, true, e.optString("from", "A device"), files, e.optString("pin").ifEmpty { null },
                    drift = e.optBoolean("drift"), trusted = e.optBoolean("trusted"),
                    texts = e.optInt("texts"), textKind = e.optString("text_kind").ifEmpty { null },
                )
                transfers.add(0, t)
                // Android only lets us start a foreground service from visible UI or a user action.
                if (e.optBoolean("auto") && (DriftApp.inFront || VisibleService.running)) respond(t, true, automatic = true)
                if (t.state == TState.Request) Notices.incoming(app, t)
            }
            "waiting" -> {
                val t = find(share) ?: run {
                    val p = pendingSends.removeFirstOrNull()
                    if (p != null) sendsByShare[share] = p
                    Transfer(share, false, e.optString("name"), e.optJSONArray("files").items { FileItem(sanitizeRelPath(it.optString("name")), it.optLong("size")) }, null, texts = p?.texts ?: 0, textKind = p?.kind).also {
                        it.state = TState.Waiting
                        it.sent = p?.box
                        transfers.add(0, it)
                    }
                }
                e.optString("pin").ifEmpty { null }?.let { t.pin = it }
                VisibleService.transferChanged()
            }
            "accepted" -> find(share)?.let { it.state = TState.Xfer; VisibleService.transferChanged() }
            "medium" -> find(share)?.let { t ->
                t.medium = e.optString("medium")
                checkMedium(t)
            }
            "progress" -> find(share)?.let {
                it.done = e.optLong("done"); it.total = maxOf(it.total, e.optLong("total")); it.bps = e.optDouble("bps", 0.0).toFloat()
                if (it.state == TState.Waiting || it.state == TState.Request) it.state = TState.Xfer
                checkStuckOnBluetooth(it)
                checkSlowLink(it)
                VisibleService.transferChanged(progressOnly = true)
            }
            "text" -> find(share)?.text = e.optString("text")
            "saved" -> {
                val path = e.optString("path")
                val t = find(share)
                t?.saved?.add(path)
                val idx = t?.savedCount ?: 0
                if (t != null) t.savedCount = idx + 1
                val tree = saveTree
                val preset = savePreset
                if (tree != null) {
                    savingFiles++
                    VisibleService.transferChanged()
                    moveToTree(tree, path) { doc ->
                        if (t != null) {
                            val safeIdx = idx.coerceIn(0, (t.files.size - 1).coerceAtLeast(0))
                            if (safeIdx < t.savedUris.size) t.savedUris[safeIdx] = doc ?: Uri.EMPTY
                            if (safeIdx < t.savedPaths.size) t.savedPaths[safeIdx] = if (doc != null) "" else path
                            History.updateSaved(t)
                        }
                        savingFiles--
                        VisibleService.transferChanged()
                    }
                } else {
                    val categorize = preset == "DriftX" || preset == "Quick Share"
                    savingFiles++
                    VisibleService.transferChanged()
                    moveToPreset(preset, path, categorize) { uri, finalPath ->
                        if (t != null) {
                            val safeIdx = idx.coerceIn(0, (t.files.size - 1).coerceAtLeast(0))
                            if (safeIdx < t.savedUris.size) t.savedUris[safeIdx] = uri ?: Uri.EMPTY
                            if (safeIdx < t.savedPaths.size) t.savedPaths[safeIdx] = finalPath ?: path
                            History.updateSaved(t)
                        }
                        savingFiles--
                        VisibleService.transferChanged()
                    }
                }
            }
            // a send that ended before it reached the other device (couldn't connect): release it and say so
            "done" -> if (find(share) == null) {
                sendsByShare.remove(share)?.release() ?: pendingSends.removeFirstOrNull()?.let { p ->
                    p.release()
                    if (e.optString("outcome") == "failed") notice = Notice("Couldn't send", e.optString("error").ifEmpty { null }, lasting = true, action = "Share log" to { shareLog(app) })
                }
                VisibleService.transferChanged()
            } else find(share)?.let { t ->
                t.state = when (e.optString("outcome")) {
                    "completed" -> TState.Done
                    "declined" -> TState.Declined
                    "cancelled" -> TState.Cancelled
                    else -> TState.Failed
                }
                if (t.state == TState.Done) t.done = t.total
                t.error = e.optString("error").ifEmpty { null }
                Notices.remove(app, t.share)
                if (!t.incoming) sendsByShare.remove(t.share)?.release()
                VisibleService.transferChanged()
            }
            "trusted" -> trusted = e.optJSONArray("devices").items { TrustedDevice(it.optString("id"), it.optString("name"), it.optBoolean("auto")) }
        }
    }

    private fun <T> JSONArray?.items(f: (JSONObject) -> T): List<T> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it)?.let(f) }
}

/** Files and/or text to send, waiting for a device. */
data class Outbox(
    val uris: List<Uri>,
    val text: String?,
    val names: List<String> = emptyList(),
    val kinds: List<String> = emptyList(),
) {
    /** More items join at the end, skipping ones already here. `names`/`kinds` stay lined up with `uris`. */
    fun plus(more: List<Uri>, moreNames: List<String>? = null, moreKinds: List<String>? = null): Outbox {
        val have = uris.toHashSet()
        val fresh = more.withIndex().filter { (_, u) -> u !in have }
        val paddedNames = names + List((uris.size - names.size).coerceAtLeast(0)) { "" }
        val paddedKinds = kinds + List((uris.size - kinds.size).coerceAtLeast(0)) { "file" }
        return copy(
            uris = uris + fresh.map { it.value },
            names = paddedNames + fresh.map { moreNames?.getOrNull(it.index) ?: "" },
            kinds = paddedKinds + fresh.map { moreKinds?.getOrNull(it.index) ?: "file" },
        )
    }

    val label: String
        get() = when {
            uris.size == 1 -> "1 file"
            uris.size > 1 -> "${uris.size} files"
            text != null && (text.startsWith("http://") || text.startsWith("https://")) -> "A link"
            else -> "Some text"
        }
}


fun sanitizeFileName(name: String): String {
    val cleaned = name.map { ch ->
        if (ch.code < 32 || ch in "\\/:*?\"<>|") '_' else ch
    }.joinToString("")
    return cleaned.trim().trimEnd('.').ifBlank { "file" }
}

// Loose files keep empty rel path so categoryForName decides
fun sanitizeRelPath(name: String): String {
    val parts = name.replace('\\', '/').split('/')
        .filter { it.isNotBlank() && it != "." && it != ".." }
        .map { sanitizeFileName(it) }
    return parts.joinToString("/")
}
