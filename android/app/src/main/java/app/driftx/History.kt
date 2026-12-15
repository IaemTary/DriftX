package app.driftx

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// <results>
/** How one file in a transfer ended. */
object FileResult {
    const val NOT_SENT = 0
    const val OK = 1
    const val CUT_OFF = 2
}

/** Which files made it, in order (files go one after another, so the bytes moved say how far it got). */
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
// </results>

class HistoryFile(val name: String, val size: Long, val result: Int)

class HistoryItem(
    val time: Long,
    val incoming: Boolean,
    val peer: String,
    val title: String,
    /** "Done", "Failed" or "Cancelled". */
    val state: String,
    val total: Long,
    /** Files in the transfer; [files] is capped, so it can be shorter. */
    val count: Int,
    val okCount: Int,
    val files: List<HistoryFile>,
)

/** What was sent and received, kept in the app's own storage (history.json) and shown from Home. */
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

    /** A transfer ended. Waits a beat so everything else about it is filled in first. */
    fun add(t: Transfer) {
        main.post {
            if (!seen.add(t.share)) return@post
            val res = t.results()
            val files = t.files.mapIndexed { i, f -> HistoryFile(f.name, f.size, res[i]) }
            items += HistoryItem(
                System.currentTimeMillis(), t.incoming, t.peer, t.title, t.state.name,
                t.total, files.size, res.count { it == FileResult.OK }, files.take(300),
            )
            while (items.size > 200) items.removeAt(0)
            save()
        }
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
        for (f in h.files) files.put(JSONArray().put(f.name).put(f.size).put(f.result))
        return JSONObject()
            .put("time", h.time).put("in", h.incoming).put("peer", h.peer).put("title", h.title)
            .put("state", h.state).put("total", h.total).put("count", h.count).put("ok", h.okCount)
            .put("files", files)
    }

    private fun fromJson(o: JSONObject): HistoryItem {
        val a = o.optJSONArray("files") ?: JSONArray()
        val files = (0 until a.length()).map { i ->
            val r = a.getJSONArray(i)
            HistoryFile(r.getString(0), r.getLong(1), r.getInt(2))
        }
        return HistoryItem(
            o.getLong("time"), o.getBoolean("in"), o.optString("peer"), o.optString("title"), o.optString("state"),
            o.optLong("total"), o.optInt("count", files.size), o.optInt("ok"), files,
        )
    }
}
