package app.driftx

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONObject

object Qr {
    private var savedVisibility: Visibility? = null

    data class QrPayload(
        val name: String,
        val ssid: String,
        val pass: String,
        val ip: String = "",
        val deviceName: String = "",
    )

    var hosting by mutableStateOf(false)
        private set
    var payload by mutableStateOf<QrPayload?>(null)
    var lastPayload by mutableStateOf<QrPayload?>(null)
        private set
    var scanning by mutableStateOf(false)
    var using24Ghz by mutableStateOf(false)
        private set
    var switchingBand by mutableStateOf(false)
        private set
    var pendingSendName: String? = null
    @Volatile private var qrSendDispatched = false

    fun encode(p: QrPayload): String {
        val o = JSONObject()
            .put("v", 1)
            .put("n", p.name)
            .put("s", p.ssid)
            .put("p", p.pass)
            .put("i", p.ip)
            .put("d", p.deviceName)
            .put("b", if (using24Ghz) "2.4" else "5")
        return "DRIFTX1:" + Base64.encodeToString(o.toString().toByteArray(), Base64.NO_WRAP)
    }

    fun decode(text: String): QrPayload? {
        if (!text.startsWith("DRIFTX1:")) return null
        return runCatching {
            val json = String(Base64.decode(text.removePrefix("DRIFTX1:"), Base64.NO_WRAP))
            val o = JSONObject(json)
            QrPayload(
                o.optString("n", ""), o.optString("s", ""), o.optString("p", ""),
                o.optString("i", ""), o.optString("d", ""),
            )
        }.getOrNull()?.takeIf { it.ssid.isNotEmpty() }
    }

    fun startHosting(ctx: Context, band24: Boolean = using24Ghz) {
        if (hosting && using24Ghz == band24 && payload != null) return
        if (Drift.scanning) Drift.scan(false)
        using24Ghz = band24
        hosting = true
        payload = null
        switchingBand = false
        if (savedVisibility == null) savedVisibility = Drift.visibility
        Drift.show(Visibility.Always)
        Drift.qrHost(true, band24 = band24)
    }

    fun toggleBand(ctx: Context) {
        val next24 = !using24Ghz
        using24Ghz = next24
        switchingBand = true
        hosting = true
        if (payload != null) lastPayload = payload
        if (savedVisibility == null) savedVisibility = Drift.visibility
        Drift.show(Visibility.Always)
        Drift.qrHost(false)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (hosting && switchingBand) Drift.qrHost(true, band24 = next24)
        }, 450)
    }

    fun stopHosting(ctx: Context) {
        if (!hosting && !switchingBand) return
        hosting = false
        switchingBand = false
        using24Ghz = false
        payload = null
        Drift.qrHost(false)
        savedVisibility?.let { Drift.show(it) }
        savedVisibility = null
    }

    fun onHosting(ssid: String, password: String, deviceName: String, ip: String, frequency: Int) {
        if (ssid.isBlank() || password.isBlank()) return
        hosting = true
        switchingBand = false
        // Trust the actual group frequency over what we requested: on some phones a 5 GHz
        // request silently produces a 2.4 GHz group (or vice versa).
        if (frequency > 0) using24Ghz = frequency in 2400..2500
        val shownName = Drift.name.ifBlank { deviceName.ifBlank { "DriftX" } }
        payload = QrPayload(
            name = shownName,
            ssid = ssid,
            pass = password,
            ip = ip,
            deviceName = deviceName,
        )
        lastPayload = payload
    }

    fun onHostingStopped() {
        if (switchingBand) return
        hosting = false
        payload = null
        savedVisibility?.let { Drift.show(it) }
        savedVisibility = null
    }

    private var activeJoinReq: Long? = null

    /** Called when the QR-initiated transfer ends or is abandoned: leave the joined network. */
    fun releaseJoin(ctx: Context) {
        val req = activeJoinReq ?: return
        activeJoinReq = null
        Wifi.leave(ctx, req)
    }

    fun onScanned(ctx: Context, text: String) {
        if (!scanning) return
        scanning = false
        val p = decode(text)
        if (p == null) {
            Drift.notice = Notice("Not a DriftX QR code", "Make sure you're scanning the QR shown on the receiver's screen.", lasting = false)
            return
        }
        if (Drift.outbox == null) {
            Drift.notice = Notice("Pick files first", "Choose the files you want to send, then scan the receiver's QR code.", lasting = false)
            return
        }
        pendingSendName = p.name
        Drift.notice = Notice("Joining ${p.name}…", "Connecting to the receiver's Wi-Fi.", lasting = false)
        val req = System.currentTimeMillis()
        activeJoinReq = req
        Wifi.join(ctx, req, p.ssid, p.pass, bindProcess = true) { _, err ->
            if (err != null) {
                if (activeJoinReq == req) activeJoinReq = null
                pendingSendName = null
                Drift.notice = Notice("Couldn't join receiver", "Make sure you're close enough and try again.", lasting = true)
                return@join
            }
            Drift.notice = Notice("Connected", "Looking for ${p.name}…", lasting = false)
            Drift.scan(true)
        }
    }

    fun onDeviceFound(d: Device) {
        val target = pendingSendName ?: return
        if (Drift.outbox == null) { pendingSendName = null; return }
        if (d.name.equals(target, ignoreCase = true)) {
            pendingSendName = null
            Drift.scan(false)
            Drift.send(d)
            Drift.notice = null
        }
    }

        fun generateQrBitmap(text: String, size: Int = 768): ImageBitmap? = runCatching {
        val hints = mapOf(EncodeHintType.MARGIN to 1)
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
        var minX = size; var maxX = -1; var minY = size; var maxY = -1
        for (y in 0 until size) for (x in 0 until size) {
            if (matrix[x, y]) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        if (maxX < minX || maxY < minY) return@runCatching null
        val pad = 6
        val w = maxX - minX + 1
        val h = maxY - minY + 1
        val side = maxOf(w, h) + pad * 2
        val bg = android.graphics.Color.rgb(232, 232, 232)
        val fg = android.graphics.Color.rgb(16, 16, 16)
        val pixels = IntArray(side * side) { bg }
        val offX = (side - w) / 2
        val offY = (side - h) / 2
        for (y in 0 until h) for (x in 0 until w) {
            if (matrix[minX + x, minY + y]) {
                pixels[(offY + y) * side + (offX + x)] = fg
            }
        }
        Bitmap.createBitmap(pixels, side, side, Bitmap.Config.RGB_565).asImageBitmap()
    }.getOrNull()
}

class QrAnalyzer(private val onResult: (String) -> Unit) : ImageAnalysis.Analyzer {
    private val reader = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))
    }

    override fun analyze(image: ImageProxy) {
        try {
            val yPlane = image.planes[0]
            val buffer = yPlane.buffer
            val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
            val source = PlanarYUVLuminanceSource(bytes, yPlane.rowStride, image.height, 0, 0, image.width, image.height, false)
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            val result = reader.decode(bitmap)
            onResult(result.text)
        } catch (_: ReaderException) {
        } catch (_: Exception) {
        } finally {
            image.close()
        }
    }
}
