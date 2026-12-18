package app.driftx

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object FileResult {
    const val NOT_SENT = 0
    const val OK = 1
    const val CUT_OFF = 2
}

fun Transfer.results(): List<Int> {
    if (state == TState.Done) return files.map { FileResult.OK }
    var left = done
    var broken = false
    return files.map { f ->
        when {
            !broken && left >= f.size -> { left -= f.size; FileResult.OK }
            !broken && left > 0 -> { broken = true; left = 0; FileResult.CUT_OFF }
            else -> { broken = true; FileResult.NOT_SENT }
        }
    }
}

class HistoryFile(
    val name: String,
    val size: Long,
    val result: Int,
    val path: String? = null,
    val uri: String? = null,
)

class HistoryItem(
    val time: Long,
    val incoming: Boolean,
    val peer: String,
    val title: String,
    val state: String,
    val total: Long,
    val count: Int,
    val okCount: Int,
    val files: List<HistoryFile>,
    val dir: String? = null,
    val share: Long = 0,
)

object History {
    val items = mutableStateListOf<HistoryItem>()
    private var file: File? = null
    private val seen = HashSet<Long>()
    private val main = Handler(Looper.getMainLooper())

    fun init(ctx: Context) {
        val f = File(ctx.filesDir, "history.json")
        file = f
        runCatching {
            if (!f.exists()) return@runCatching
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) items += fromJson(arr.getJSONObject(i))
        }
    }

    fun add(t: Transfer) {
        main.post {
            if (!seen.add(t.share)) return@post
            val res = t.results()
            var savedIdx = 0
            val files = t.files.mapIndexed { i, f ->
                val r = res.getOrElse(i) { FileResult.NOT_SENT }
                var path: String? = null
                var uri: String? = null
                if (t.incoming && r == FileResult.OK) {
                    val p = t.savedPaths.getOrNull(savedIdx)
                    val u = t.savedUris.getOrNull(savedIdx)
                    if (!p.isNullOrBlank()) path = p
                    if (u != null && u != Uri.EMPTY) uri = u.toString()
                    savedIdx++
                }
                HistoryFile(f.name, f.size, r, path, uri)
            }
            val dir = files.firstOrNull { it.result == FileResult.OK && !it.path.isNullOrBlank() }?.path?.let { File(it).parent }
            items += HistoryItem(
                System.currentTimeMillis(), t.incoming, t.peer, t.title, t.state.name,
                t.total, files.size, res.count { it == FileResult.OK }, files.take(300), dir, t.share,
            )
            while (items.size > 200) items.removeAt(0)
            save()
        }
    }

    fun updateSaved(t: Transfer) {
        main.post {
            val idx = items.indexOfFirst { it.share == t.share }
            if (idx < 0) return@post
            val item = items[idx]
            val res = t.results()
            var savedIdx = 0
            val files = t.files.mapIndexed { i, f ->
                val r = res.getOrElse(i) { FileResult.NOT_SENT }
                var path: String? = null
                var uri: String? = null
                if (t.incoming && r == FileResult.OK) {
                    val p = t.savedPaths.getOrNull(savedIdx)
                    val u = t.savedUris.getOrNull(savedIdx)
                    if (!p.isNullOrBlank()) path = p
                    if (u != null && u != Uri.EMPTY) uri = u.toString()
                    savedIdx++
                }
                val old = item.files.getOrNull(i)
                HistoryFile(f.name, f.size, r, path ?: old?.path, uri ?: old?.uri)
            }
            val dir = files.firstOrNull { it.result == FileResult.OK && !it.path.isNullOrBlank() }?.path?.let { File(it).parent } ?: item.dir
            items[idx] = item.copy(files = files.take(300), dir = dir, okCount = res.count { it == FileResult.OK })
            save()
        }
    }

    fun remove(item: HistoryItem) {
        items.remove(item)
        save()
    }

    fun clear() {
        items.clear()
        save()
    }

    private fun save() {
        val f = file ?: return
        val snapshot = items.toList()
        Thread {
            runCatching {
                val arr = JSONArray()
                for (h in snapshot) arr.put(toJson(h))
                synchronized(this) { f.writeText(arr.toString()) }
            }
        }.start()
    }

    private fun toJson(h: HistoryItem): JSONObject {
        val files = JSONArray()
        for (f in h.files) files.put(JSONArray().put(f.name).put(f.size).put(f.result).put(f.path ?: JSONObject.NULL).put(f.uri ?: JSONObject.NULL))
        return JSONObject()
            .put("time", h.time).put("in", h.incoming).put("peer", h.peer).put("title", h.title)
            .put("state", h.state).put("total", h.total).put("count", h.count).put("ok", h.okCount)
            .put("files", files).put("dir", h.dir ?: JSONObject.NULL).put("share", h.share)
    }

    private fun fromJson(o: JSONObject): HistoryItem {
        val a = o.optJSONArray("files") ?: JSONArray()
        val files = (0 until a.length()).map { i ->
            val r = a.getJSONArray(i)
            val path = if (r.length() > 3 && !r.isNull(3)) r.optString(3) else null
            val uri = if (r.length() > 4 && !r.isNull(4)) r.optString(4) else null
            HistoryFile(r.getString(0), r.getLong(1), r.getInt(2), path, uri)
        }
        val dir = if (o.has("dir") && !o.isNull("dir")) o.optString("dir") else null
        return HistoryItem(
            o.getLong("time"), o.getBoolean("in"), o.optString("peer"), o.optString("title"), o.optString("state"),
            o.optLong("total"), o.optInt("count", files.size), o.optInt("ok"), files, dir, o.optLong("share", 0),
        )
    }
}
