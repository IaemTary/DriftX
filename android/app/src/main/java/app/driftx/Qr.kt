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
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONObject

/**
 * QR pairing: the receiver hosts a Wi-Fi Direct group (5 GHz when available) and shows a QR with
 * the group SSID + password; the sender scans it, joins the group via Wifi.join, and the core's
 * normal mDNS discovery finds the receiver on the joined network.
 *
 * QR payload: "DRIFTX1:" + base64(JSON) — fields: n=device name, s=SSID, p=password.
 */
object Qr {
    private const val QR_REQ = Long.MIN_VALUE + 7
    private var savedVisibility: Visibility? = null

    data class QrPayload(val name: String, val ssid: String, val pass: String)

    var hosting by mutableStateOf(false)
        private set
    var payload by mutableStateOf<QrPayload?>(null)
        private set
    var scanning by mutableStateOf(false)

    fun encode(p: QrPayload): String {
        val o = JSONObject().put("v", 1).put("n", p.name).put("s", p.ssid).put("p", p.pass)
        return "DRIFTX1:" + Base64.encodeToString(o.toString().toByteArray(), Base64.NO_WRAP)
    }

    fun decode(text: String): QrPayload? {
        if (!text.startsWith("DRIFTX1:")) return null
        return runCatching {
            val json = String(Base64.decode(text.removePrefix("DRIFTX1:"), Base64.NO_WRAP))
            val o = JSONObject(json)
            QrPayload(o.optString("n", ""), o.optString("s", ""), o.optString("p", ""))
        }.getOrNull()?.takeIf { it.ssid.isNotEmpty() }
    }

    fun startHosting(ctx: Context) {
        if (hosting) return
        if (Drift.scanning) Drift.scan(false)
        hosting = true
        payload = null
        savedVisibility = Drift.visibility
        Drift.show(Visibility.Always)
        P2p.serve(ctx, QR_REQ) { creds, err ->
            if (creds == null) {
                hosting = false
                savedVisibility?.let { Drift.show(it) }
                savedVisibility = null
                Drift.notice = Notice("Couldn't start receiver", err ?: "Wi-Fi Direct isn't available right now.", lasting = true)
                return@serve
            }
            payload = QrPayload(creds.deviceName ?: Drift.name, creds.ssid, creds.password)
        }
    }

    fun stopHosting(ctx: Context) {
        if (!hosting) return
        hosting = false
        payload = null
        P2p.unserve(ctx, QR_REQ)
        savedVisibility?.let { Drift.show(it) }
        savedVisibility = null
    }

    fun onScanned(ctx: Context, text: String) {
        scanning = false
        val p = decode(text)
        if (p == null) {
            Drift.notice = Notice("Not a DriftX QR code", "Make sure you're scanning the QR shown on the receiver's screen.", lasting = false)
            return
        }
        Drift.notice = Notice("Joining ${p.name}…", "Connecting to the receiver's Wi-Fi.", lasting = false)
        val req = System.currentTimeMillis()
        Wifi.join(ctx, req, p.ssid, p.pass) { _, err ->
            if (err != null) {
                Drift.notice = Notice("Couldn't join receiver", "Make sure you're close enough and try again.", lasting = true)
                return@join
            }
            Drift.notice = Notice("Connected", "Looking for ${p.name}…", lasting = false)
            Drift.scan(true)
        }
    }

    fun generateQrBitmap(text: String, size: Int = 512): ImageBitmap? = runCatching {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(size * size)
        for (y in 0 until size) for (x in 0 until size) {
            pixels[y * size + x] = if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
        Bitmap.createBitmap(pixels, size, size, Bitmap.Config.RGB_565).asImageBitmap()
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
            // no QR in this frame
        } catch (_: Exception) {
            // ignore frame errors
        } finally {
            image.close()
        }
    }
}
