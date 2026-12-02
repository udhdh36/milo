package com.nexusai.app.runtime

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/**
 * Lightweight, GMS-free QR code decoder backed by ZXing core.
 * Uses center viewfinder ROI + full-frame + dual binarizer (Hybrid & GlobalHistogram)
 * + inverted-luminance fallback so dense screen QR codes decode reliably under glare or dark themes.
 */
object QrCodeDecoder {

    private val decodeHints: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.CHARACTER_SET to "UTF-8",
    )

    fun decodeYuvLuma(
        yData: ByteArray,
        width: Int,
        height: Int,
        useGlobalHistogram: Boolean = false,
        tryInverted: Boolean = false,
    ): String? {
        if (width <= 0 || height <= 0 || yData.size < width * height) return null

        // 1. Center viewfinder ROI (~74% of shorter edge): faster and avoids dark laptop bezel/keyboard noise.
        val minDim = minOf(width, height)
        if (minDim >= 360) {
            val cropSide = ((minDim * 0.74f).toInt()).coerceIn(240, minDim)
            val cropLeft = (width - cropSide) / 2
            val cropTop = (height - cropSide) / 2
            val roiSource = PlanarYUVLuminanceSource(
                yData,
                width,
                height,
                cropLeft,
                cropTop,
                cropSide,
                cropSide,
                false,
            )
            decodeSource(roiSource, preferGlobal = useGlobalHistogram)?.let { return it }
            decodeSource(roiSource, preferGlobal = !useGlobalHistogram)?.let { return it }
            if (tryInverted) {
                decodeSource(roiSource.invert(), preferGlobal = false)?.let { return it }
            }
        }

        // 2. Full frame fallback (handles off-center or very close QR codes).
        val fullSource = PlanarYUVLuminanceSource(
            yData,
            width,
            height,
            0,
            0,
            width,
            height,
            false,
        )
        decodeSource(fullSource, preferGlobal = useGlobalHistogram)?.let { return it }
        decodeSource(fullSource, preferGlobal = !useGlobalHistogram)?.let { return it }
        if (tryInverted) {
            decodeSource(fullSource.invert(), preferGlobal = false)?.let { return it }
        }
        return null
    }

    fun decodeRgbPixels(pixels: IntArray, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return null
        val source = RGBLuminanceSource(width, height, pixels)
        decodeSource(source, preferGlobal = false)?.let { return it }
        decodeSource(source, preferGlobal = true)?.let { return it }
        decodeSource(source.invert(), preferGlobal = false)?.let { return it }
        if (minOf(width, height) >= 360) {
            val cropSide = (minOf(width, height) * 0.76f).toInt()
            val cropLeft = (width - cropSide) / 2
            val cropTop = (height - cropSide) / 2
            val cropped = source.crop(cropLeft, cropTop, cropSide, cropSide)
            decodeSource(cropped, preferGlobal = false)?.let { return it }
            decodeSource(cropped, preferGlobal = true)?.let { return it }
        }
        return null
    }

    fun decodeBitmap(bitmap: Bitmap): String? {
        val maxDim = 1600
        val scaled = if (bitmap.width > maxDim || bitmap.height > maxDim) {
            val scale = maxDim.toFloat() / maxOf(bitmap.width, bitmap.height).toFloat()
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            bitmap
        }
        return try {
            val w = scaled.width
            val h = scaled.height
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            decodeRgbPixels(pixels, w, h)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    private fun decodeSource(source: LuminanceSource, preferGlobal: Boolean): String? {
        val reader = QRCodeReader()
        val binarizer = if (preferGlobal) {
            GlobalHistogramBinarizer(source)
        } else {
            HybridBinarizer(source)
        }
        return try {
            reader.decode(BinaryBitmap(binarizer), decodeHints).text?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        } finally {
            reader.reset()
        }
    }
}
