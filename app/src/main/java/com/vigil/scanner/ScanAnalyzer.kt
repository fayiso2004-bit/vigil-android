package com.vigil.scanner

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.atomic.AtomicBoolean

data class Scan(val text: String, val kind: String)

/** Reads barcodes first (PDF417, QR, Code 128/39, Data Matrix, EAN, Aztec).
 *  If no barcode is in view it reads the MRZ text lines instead. An MRZ is only
 *  accepted when two frames in a row read the same text, which filters OCR mistakes.
 *  Every frame is closed exactly once, whatever fails, or the camera would freeze. */
class ScanAnalyzer(private val onScan: (Scan) -> Unit) : ImageAnalysis.Analyzer {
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
