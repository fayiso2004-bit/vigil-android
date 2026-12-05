package com.vigil.scanner

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

data class Scan(val text: String, val kind: String)

/** Reads barcodes first (PDF417, QR, Code 128/39, Data Matrix, EAN, Aztec).
 *  If no barcode is in view it reads the MRZ text lines instead. An MRZ is only
 *  accepted when two frames in a row read the same text, which filters OCR mistakes.
 *  Every frame is closed exactly once, whatever fails, or the camera would freeze. */
class ScanAnalyzer(
    private val onScan: (Scan) -> Unit,
    private val onPhoto: (ByteArray) -> Unit = {},
) : ImageAnalysis.Analyzer {
    /** True while the app wants a picture of the card's photo side (face check) instead of a code. */
    @Volatile var photoMode = false
    private var lastPhoto = 0L

    private val barcodes = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder().setBarcodeFormats(
            Barcode.FORMAT_PDF417, Barcode.FORMAT_QR_CODE, Barcode.FORMAT_CODE_128,
            Barcode.FORMAT_CODE_39, Barcode.FORMAT_DATA_MATRIX, Barcode.FORMAT_EAN_13,
            Barcode.FORMAT_EAN_8, Barcode.FORMAT_AZTEC, Barcode.FORMAT_ITF,
        ).build()
    )
    private val text = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private var lastOcr = 0L
    private var lastMrz: String? = null

    private fun kind(f: Int) = when (f) {
        Barcode.FORMAT_PDF417 -> "PDF417"; Barcode.FORMAT_QR_CODE -> "QR"
        Barcode.FORMAT_CODE_128 -> "CODE 128"; Barcode.FORMAT_CODE_39 -> "CODE 39"
        Barcode.FORMAT_DATA_MATRIX -> "DATA MATRIX"; Barcode.FORMAT_AZTEC -> "AZTEC"
        Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8 -> "EAN"; Barcode.FORMAT_ITF -> "ITF"
        else -> "BARCODE"
    }

    @androidx.camera.core.ExperimentalGetImage
    override fun analyze(proxy: ImageProxy) {
        val closed = AtomicBoolean(false)
        fun finish() { if (closed.compareAndSet(false, true)) try { proxy.close() } catch (e: Exception) { } }
        try {
            if (photoMode) {                      // face check: one small JPEG about every 1.2 s, no barcode reading
                val now = System.currentTimeMillis()
                if (now - lastPhoto >= 1200) { lastPhoto = now; jpeg(proxy)?.let { onPhoto(it) } }
                finish(); return
            }
            val media = proxy.image
            if (media == null) { finish(); return }
            val img = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
            barcodes.process(img)
                .addOnSuccessListener { list ->
                    try {
                        val b = list.firstOrNull { !(it.rawValue.isNullOrEmpty() && (it.rawBytes?.isEmpty() ?: true)) }
                        if (b != null) {
                            val v = b.rawValue?.takeIf { it.isNotEmpty() } ?: String(b.rawBytes!!, Charsets.ISO_8859_1)
                            onScan(Scan(v, kind(b.format)))
                            finish()
                        } else {
                            readMrz(img, ::finish)
                        }
                    } catch (e: Exception) { finish() }     // a bad frame must never stop the camera
                }
                .addOnFailureListener { finish() }
        } catch (e: Exception) { finish() }
    }

    /** The camera frame as a JPEG, upright, longest side 960 px, under 250 KB. Null if it cannot be made. */
    private fun jpeg(proxy: ImageProxy): ByteArray? = try {
        var bmp = proxy.toBitmap()
        val rot = proxy.imageInfo.rotationDegrees
        if (rot != 0) {
            val m = Matrix(); m.postRotate(rot.toFloat())
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        }
        val big = maxOf(bmp.width, bmp.height)
        if (big > 960) {
            val s = 960f / big
            bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt(), (bmp.height * s).toInt(), true)
        }
        var q = 80
        var out = ByteArray(0)
        do {
            val bo = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, q, bo)
            out = bo.toByteArray(); q -= 10
        } while (out.size > 250_000 && q >= 40)
        if (out.size > 250_000) null else out
    } catch (e: Exception) { null }

    private fun readMrz(img: InputImage, finish: () -> Unit) {
        val now = System.currentTimeMillis()
        if (now - lastOcr < 450) { finish(); return }
        lastOcr = now
        try {
            text.process(img)
                .addOnSuccessListener { t ->
                    try {
                        val m = Mrz.find(t.textBlocks.flatMap { b -> b.lines.map { it.text } })
                        if (m != null && m == lastMrz) { onScan(Scan(m, "MRZ")); lastMrz = null }
                        else { lastMrz = m }
                    } catch (e: Exception) { }
                    finish()
                }
                .addOnFailureListener { finish() }
        } catch (e: Exception) { finish() }
    }

    fun close() {
        try { barcodes.close() } catch (e: Exception) { }
        try { text.close() } catch (e: Exception) { }
    }
}
