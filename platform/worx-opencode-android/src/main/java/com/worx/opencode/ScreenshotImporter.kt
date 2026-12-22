package com.worx.opencode

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.worx.contracts.DeviceCapabilityProfile
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

data class DownsampledSize(
    val targetWidth: Int,
    val targetHeight: Int,
    val inSampleSize: Int,
)

/**
 * Computes power-of-2 downsampled decode dimensions capping the longest edge to
 * `DeviceCapabilityProfile.underlayCapPx` (4096 / 6144 / 8192) to avoid OOM spikes.
 */
object ScreenshotImporter {

    fun computeDownsampledSize(srcW: Int, srcH: Int, capPx: Int): DownsampledSize {
        if (srcW <= 0 || srcH <= 0 || capPx <= 0) {
            return DownsampledSize(targetWidth = 0, targetHeight = 0, inSampleSize = 1)
        }

        val maxDim = max(srcW, srcH)
        var inSampleSize = 1
        while ((maxDim / inSampleSize) > capPx) {
            inSampleSize *= 2
        }

        val sampledW = max(1, srcW / inSampleSize)
        val sampledH = max(1, srcH / inSampleSize)
        val sampledMax = max(sampledW, sampledH)

        return if (sampledMax <= capPx) {
            DownsampledSize(
                targetWidth = sampledW,
                targetHeight = sampledH,
                inSampleSize = inSampleSize,
            )
        } else {
            val scale = capPx.toFloat() / sampledMax.toFloat()
            DownsampledSize(
                targetWidth = max(1, (sampledW * scale).roundToInt()),
                targetHeight = max(1, (sampledH * scale).roundToInt()),
                inSampleSize = inSampleSize,
            )
        }
    }

    fun decodeUnderlay(file: File, profile: DeviceCapabilityProfile): Bitmap? {
        if (!file.exists() || !file.canRead()) return null
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
        val sizing = computeDownsampledSize(
            srcW = boundsOpts.outWidth,
            srcH = boundsOpts.outHeight,
            capPx = profile.underlayCapPx,
        )
        if (sizing.targetWidth <= 0 || sizing.targetHeight <= 0) return null

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sizing.inSampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null
        return scaleDownIfNeeded(decoded, sizing)
    }

    fun decodeUnderlay(bytes: ByteArray, profile: DeviceCapabilityProfile): Bitmap? {
        if (bytes.isEmpty()) return null
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        val sizing = computeDownsampledSize(
            srcW = boundsOpts.outWidth,
            srcH = boundsOpts.outHeight,
            capPx = profile.underlayCapPx,
        )
        if (sizing.targetWidth <= 0 || sizing.targetHeight <= 0) return null

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sizing.inSampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null
        return scaleDownIfNeeded(decoded, sizing)
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, sizing: DownsampledSize): Bitmap {
        if (bitmap.width <= sizing.targetWidth && bitmap.height <= sizing.targetHeight) {
            return bitmap
        }
        val scaled = Bitmap.createScaledBitmap(
            bitmap,
            sizing.targetWidth,
            sizing.targetHeight,
            true,
        )
        if (scaled !== bitmap) {
            bitmap.recycle()
        }
        return scaled
    }
}
