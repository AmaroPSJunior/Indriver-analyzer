package com.uberanalyzer.ocr

import android.accessibilityservice.AccessibilityService
import com.uberanalyzer.service.CaptureCadence
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Display
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Engine responsável por capturar o bitmap diretamente dos pixels da tela (Screenshot)
 * e processar localmente usando Google ML Kit Text Recognition (OCR).
 * 
 * A captura respeita as permissões de Acessibilidade e as restrições de tela do Android.
 */
object MlKitScreenOcrEngine {

    private const val TAG = "MlKitScreenOcrEngine"
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val ocrExecutor: Executor = Executors.newSingleThreadExecutor()

    @Volatile
    private var isProcessing = false
    private var lastCaptureTime = 0L
    private const val CAPTURE_COOLDOWN_MS = CaptureCadence.ACTIVE_INTERVAL_MS

    interface OcrResultCallback {
        fun onOcrCompleted(
            extractedText: String,
            fullImage: Bitmap?,
            textBlocks: List<OcrBlock>,
            lines: List<OcrLine>
        )
        fun onError(error: Exception)
    }

    data class OcrLine(
        val text: String,
        val boundingBox: Rect?
    )

    data class OcrBlock(
        val text: String,
        val boundingBox: Rect?,
        val confidence: Float? = null
    )

    /**
     * Captura a tela via API nativa de Acessibilidade (Android 11+) e processa OCR com Google ML Kit.
     */
    fun captureAndProcessScreen(
        service: AccessibilityService,
        window: Rect,
        callback: OcrResultCallback
    ) {
        val now = SystemClock.elapsedRealtime()
        if (isProcessing || (now - lastCaptureTime < CAPTURE_COOLDOWN_MS)) {
            callback.onError(IllegalStateException("OCR ocupado ou em cooldown"))
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            isProcessing = true
            lastCaptureTime = now

            try {
                service.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    ocrExecutor,
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(screenshotResult: AccessibilityService.ScreenshotResult) {
                            var softwareBitmap: Bitmap? = null
                            try {
                                val hardwareBuffer = screenshotResult.hardwareBuffer
                                val colorSpace = screenshotResult.colorSpace
                                try {
                                    val hwBitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, colorSpace)
                                    try {
                                        softwareBitmap = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                                    } finally {
                                        hwBitmap?.recycle()
                                    }
                                } finally {
                                    hardwareBuffer.close()
                                }

                                if (softwareBitmap != null) {
                                    processBitmapWithMlKit(softwareBitmap, window, callback)
                                } else {
                                    isProcessing = false
                                    callback.onError(IllegalStateException("Falha ao converter bitmap da tela."))
                                }
                            } catch (e: Exception) {
                                isProcessing = false
                                Log.e(TAG, "Erro ao extrair bitmap da tela: ${e.message}", e)
                                try { softwareBitmap?.recycle() } catch (_: Exception) {}
                                callback.onError(e)
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            isProcessing = false
                            Log.e(TAG, "Falha na captura de tela por Acessibilidade. Código: $errorCode")
                            callback.onError(RuntimeException("Erro de captura de tela de Acessibilidade (Código $errorCode)"))
                        }
                    }
                )
            } catch (e: Exception) {
                isProcessing = false
                Log.e(TAG, "Exceção em takeScreenshot: ${e.message}", e)
                callback.onError(e)
            }
        } else {
            callback.onError(UnsupportedOperationException("Captura direta de tela por Acessibilidade requer Android 11 (API 30) ou superior."))
        }
    }

    /** Crop before running ML Kit; never recognize/log text from the other split-screen pane. */
    private fun processBitmapWithMlKit(
        fullBitmap: Bitmap,
        window: Rect,
        callback: OcrResultCallback
    ) {
        val clip = RideWindowCapture.Box(window.left, window.top, window.right, window.bottom)
            .clip(fullBitmap.width, fullBitmap.height)
        var region: Bitmap? = null
        fun recycle() {
            if (region !== fullBitmap) region?.recycle()
            if (!fullBitmap.isRecycled) fullBitmap.recycle()
        }
        fun screenBox(rect: Rect?): Rect? = rect?.let {
            val box = clip!!.toScreen(RideWindowCapture.Box(it.left, it.top, it.right, it.bottom))
            Rect(box.left, box.top, box.right, box.bottom)
        }
        try {
            requireNotNull(clip) { "Janela de corridas fora da captura." }
            val ocrStartedAt = SystemClock.elapsedRealtime()
            val cropped = Bitmap.createBitmap(fullBitmap, clip.left, clip.top,
                clip.right - clip.left, clip.bottom - clip.top)
            region = cropped
            recognizer.process(InputImage.fromBitmap(cropped, 0))
                .addOnSuccessListener(ocrExecutor) { visionText ->
                    try {
                        Log.d("AnalyzerTiming", "phase=ocr_model elapsed_ms=${SystemClock.elapsedRealtime() - ocrStartedAt}")
                        val blocks = visionText.textBlocks.map { OcrBlock(it.text, screenBox(it.boundingBox)) }
                        val lines = visionText.textBlocks.flatMap { block -> block.lines }
                            .map { OcrLine(it.text, screenBox(it.boundingBox)) }
                            .sortedWith(compareBy<OcrLine> { it.boundingBox?.top ?: 0 }.thenBy { it.boundingBox?.left ?: 0 })
                        callback.onOcrCompleted(lines.joinToString(" | ") { it.text }, fullBitmap, blocks, lines)
                    } catch (e: Exception) {
                        Log.e(TAG, "Erro ao processar resultado do OCR (${e.javaClass.simpleName}).")
                        callback.onError(e)
                    } finally {
                        isProcessing = false
                        recycle()
                    }
                }
                .addOnFailureListener(ocrExecutor) { e ->
                    isProcessing = false
                    recycle()
                    Log.e(TAG, "Falha do ML Kit (${e.javaClass.simpleName}).")
                    callback.onError(e)
                }
        } catch (e: Exception) {
            isProcessing = false
            recycle()
            callback.onError(e)
        }
    }
}
