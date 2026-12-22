package com.worx.contracts

object PathVerb {
    const val MOVE_TO: Byte = 0
    const val LINE_TO: Byte = 1
    const val QUAD_TO: Byte = 2
    const val CUBIC_TO: Byte = 3
    const val CLOSE: Byte = 4
}

enum class ColorSpaceDto {
    SRGB,
    DISPLAY_P3,
}

enum class BlendModeDto {
    NORMAL,
    MULTIPLY,
    SCREEN,
    OVERLAY,
    DARKEN,
    LIGHTEN,
    COLOR_DODGE,
    COLOR_BURN,
    HARD_LIGHT,
    SOFT_LIGHT,
    DIFFERENCE,
    EXCLUSION,
    HUE,
    SATURATION,
    COLOR,
    LUMINOSITY,
}

enum class StrokeCapDto {
    BUTT,
    ROUND,
    SQUARE,
}

enum class StrokeJoinDto {
    MITER,
    ROUND,
    BEVEL,
}

enum class TextAlignDto {
    LEFT,
    CENTER,
    RIGHT,
    JUSTIFY,
}

data class RectDto(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
)

/**
 * Versioned binary path payload replacing ASCII SVG path strings in the live render loop.
 */
data class BinaryPathDto(
    val nodeId: Long,
    val geomRev: Long,
    val verbs: ByteArray,
    val coords: FloatArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BinaryPathDto) return false
        return nodeId == other.nodeId &&
            geomRev == other.geomRev &&
            verbs.contentEquals(other.verbs) &&
            coords.contentEquals(other.coords)
    }

    override fun hashCode(): Int {
        var result = nodeId.hashCode()
        result = 31 * result + geomRev.hashCode()
        result = 31 * result + verbs.contentHashCode()
        result = 31 * result + coords.contentHashCode()
        return result
    }
}

sealed interface LayerEffectDto {
    data class DropShadow(
        val dx: Float,
        val dy: Float,
        val blur: Float,
        val spread: Float,
        val colorArgb: Int,
    ) : LayerEffectDto

    data class InnerShadow(
        val dx: Float,
        val dy: Float,
        val blur: Float,
        val spread: Float,
        val colorArgb: Int,
    ) : LayerEffectDto

    data class GaussianBlur(val radius: Float) : LayerEffectDto
}

data class FrameRenderParamsDto(
    val viewport: RectDto,
    val zoom: Float,
    val mode: StudioMode,
    val effectQuality: Int,
    val colorSpace: ColorSpaceDto,
    val isolationRoot: Long?,
    val includeAnnotations: Boolean,
    val includeSlices: Boolean,
)

sealed interface DrawCommandDto {
    data class PushClip(
        val nodeId: Long,
        val bounds: RectDto,
        val cornerRadii: FloatArray,
        val path: BinaryPathDto?,
        val isMask: Boolean,
    ) : DrawCommandDto {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is PushClip) return false
            return nodeId == other.nodeId &&
                bounds == other.bounds &&
                cornerRadii.contentEquals(other.cornerRadii) &&
                path == other.path &&
                isMask == other.isMask
        }

        override fun hashCode(): Int {
            var result = nodeId.hashCode()
            result = 31 * result + bounds.hashCode()
            result = 31 * result + cornerRadii.contentHashCode()
            result = 31 * result + (path?.hashCode() ?: 0)
            result = 31 * result + isMask.hashCode()
            return result
        }
    }

    data object PopClip : DrawCommandDto

    data class PushLayerEffect(
        val nodeId: Long,
        val bounds: RectDto,
        val opacity: Float,
        val blendMode: BlendModeDto,
        val effects: List<LayerEffectDto>,
    ) : DrawCommandDto

    data object PopLayerEffect : DrawCommandDto

    data class FillPath(
        val nodeId: Long,
        val path: BinaryPathDto,
        val colorArgb: Int,
        val colorSpace: ColorSpaceDto,
    ) : DrawCommandDto

    data class StrokePath(
        val nodeId: Long,
        val path: BinaryPathDto,
        val colorArgb: Int,
        val width: Float,
        val cap: StrokeCapDto,
        val join: StrokeJoinDto,
        val miterLimit: Float,
        val colorSpace: ColorSpaceDto,
    ) : DrawCommandDto

    data class DrawText(
        val nodeId: Long,
        val bounds: RectDto,
        val text: String,
        val fontFamily: String,
        val fontSize: Float,
        val fontWeight: Int,
        val lineHeight: Float,
        val align: TextAlignDto,
        val colorArgb: Int,
    ) : DrawCommandDto

    data class DrawPinBadge(
        val nodeId: Long,
        val pinNumber: Int,
        val x: Float,
        val y: Float,
        val resolved: Boolean,
    ) : DrawCommandDto
}
