import pathlib, re

# ---------- Qr.kt: dimmed background + near-black modules + 768px bitmap ----------
p = pathlib.Path("android/app/src/main/java/app/driftx/Qr.kt")
s = p.read_text(encoding="utf-8").replace("\r\n", "\n")

new_gen = '''    fun generateQrBitmap(text: String, size: Int = 768): ImageBitmap? = runCatching {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(size * size)
        val bg = android.graphics.Color.rgb(212, 212, 212) // dimmed gray instead of pure white
        val fg = android.graphics.Color.rgb(16, 16, 16)    // near-black modules
        for (y in 0 until size) for (x in 0 until size) {
            pixels[y * size + x] = if (matrix[x, y]) fg else bg
        }
        Bitmap.createBitmap(pixels, size, size, Bitmap.Config.RGB_565).asImageBitmap()
    }.getOrNull()'''

pat = re.compile(r'fun generateQrBitmap\(text: String, size: Int = \d+\): ImageBitmap\? = runCatching \{.*?\}\.getOrNull\(\)', re.S)
s2, n = pat.subn(new_gen, s, count=1)
if n == 0:
    raise SystemExit("generateQrBitmap block not found in Qr.kt")
p.write_text(s2, encoding="utf-8")

# ---------- Ui.kt: larger QR, dim background, no harsh white ----------
p = pathlib.Path("android/app/src/main/java/app/driftx/Ui.kt")
s = p.read_text(encoding="utf-8").replace("\r\n", "\n")

if "import androidx.compose.foundation.layout.aspectRatio" not in s:
    s = s.replace(
        "import androidx.compose.foundation.layout.fillMaxWidth\n",
        "import androidx.compose.foundation.layout.fillMaxWidth\nimport androidx.compose.foundation.layout.aspectRatio\n",
        1,
    )

new_block = '''            val qrBg = Color(0xFFD4D4D4)
            val bmp = remember(payload) { Qr.generateQrBitmap(Qr.encode(payload), 768) }
            Box(
                Modifier.fillMaxWidth(0.86f).aspectRatio(1f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(qrBg),
                contentAlignment = Alignment.Center,
            ) {
                if (bmp != null) Image(bmp, contentDescription = "QR code", modifier = Modifier.fillMaxSize())
                else T("QR unavailable", 13.sp, Color(0xFF101010))
            }'''

# Replace the old pure-white 220dp box + image
old_pat = re.compile(
    r'val bmp = remember\(payload\) \{ Qr\.generateQrBitmap\(Qr\.encode\(payload\), \d+\) \}\s*Box\(\s*Modifier\.clip\(RoundedCornerShape\([^)]+\)\)\.background\(Color\.White\)\.padding\([^)]+\)\s*\)\s*\{\s*if \(bmp != null\) Image\(bmp, contentDescription = "QR code", modifier = Modifier\.size\([^)]+\)\)\s*else T\("QR unavailable", 13\.sp, Color\.Black\)\s*\}',
    re.S,
)
s2, n = old_pat.subn(new_block, s, count=1)
if n == 0:
    raise SystemExit("QrDisplayOverlay QR box not found in Ui.kt")
p.write_text(s2, encoding="utf-8")

print("QR fixed: #D4D4D4 dimmed background, 768px bitmap, 86% width square card")