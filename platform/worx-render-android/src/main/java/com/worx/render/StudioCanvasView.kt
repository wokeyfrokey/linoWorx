package com.worx.render

import android.content.Context
import android.graphics.BlendMode
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Typeface
import android.os.Build
import android.util.AttributeSet
import android.util.SparseArray
import android.view.View
import androidx.annotation.RequiresApi
import com.worx.contracts.BlendModeDto
import com.worx.contracts.CameraStateDto
import com.worx.contracts.DeviceCapabilityProfile
import com.worx.contracts.DrawCommandDto
import com.worx.contracts.LayerEffectDto
import com.worx.contracts.RectDto
import com.worx.contracts.StrokeCapDto
import com.worx.contracts.StrokeJoinDto
import com.worx.contracts.TextAlignDto
import java.util.LinkedHashMap
import kotlin.math.roundToInt

/**
 * Hardware-accelerated vector & UI canvas view executing flat [DrawCommandDto] lists.
 *
 * Key invariants:
 * - Zero heap allocations inside [onDraw].
 * - Per-Artboard `RenderNode` cache on API 29+ bounded by `DeviceCapabilityProfile.renderNodeBudget`,
 *   with direct `Canvas` fallback on API 28.
 * - Tightly node-bounded `saveLayer(bounds, paint)` calls (never full-screen `null` bounds).
 * - API 29+ `BlendMode` support with API 28 `PorterDuff.Mode` fallback.
 */
class StudioCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var capabilityProfile: DeviceCapabilityProfile = DeviceCapabilityProfiler.profile(context)
    private var frameRateCoordinator: FrameRateCoordinator? = null

    val binaryPathCache: BinaryPathCache = BinaryPathCache()
    val underlayLayer: ReferenceUnderlayLayer = ReferenceUnderlayLayer()

    var colorLensMode: ColorLensMode = ColorLensMode.NONE
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var camera: CameraStateDto = CameraStateDto()
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var effectQuality: Int = capabilityProfile.defaultEffectQuality
        set(value) {
            val clamped = value.coerceIn(0, 2)
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }

    var canvasBackgroundColor: Int = DEFAULT_PASTEBOARD_COLOR
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    // Active artboard entries stored in insertion/access order for LRU eviction.
    private val artboards = LinkedHashMap<Long, ArtboardEntry>(16, 0.75f, true)
    private val artboardDrawOrder = ArrayList<ArtboardEntry>(16)

    // Pre-allocated drawing state to guarantee zero allocations inside onDraw().
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val badgeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = BADGE_TEXT_COLOR
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val layerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lensPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tempRect = RectF()
    private val effectRect = RectF()
    private val lensBoundsRect = RectF()
    private val cornerRadiiScratch = FloatArray(8)
    private val tempClipPath = Path()

    private val layerPushedStack = BooleanArray(MAX_NESTING_DEPTH)
    private var layerStackTop = 0
    private val clipPushedStack = BooleanArray(MAX_NESTING_DEPTH)
    private var clipStackTop = 0

    private val porterDuffXfermodes = Array(BlendModeDto.entries.size) { idx ->
        PorterDuffXfermode(mapPorterDuffFallback(BlendModeDto.entries[idx]))
    }
    private val blurFilterCache = SparseArray<BlurMaskFilter>()
    private val pinNumberLabels = Array(100) { it.toString() }

    private var underlayBoundsLeft = 0f
    private var underlayBoundsTop = 0f
    private var underlayBoundsRight = 0f
    private var underlayBoundsBottom = 0f
    private var hasUnderlayBounds = false

    fun setCapabilityProfile(profile: DeviceCapabilityProfile) {
        capabilityProfile = profile
        effectQuality = profile.defaultEffectQuality
        trimArtboardCacheToBudget()
        invalidate()
    }

    fun getCapabilityProfile(): DeviceCapabilityProfile = capabilityProfile

    fun attachFrameRateCoordinator(coordinator: FrameRateCoordinator?) {
        frameRateCoordinator = coordinator
    }

    fun setUnderlayWorldBounds(bounds: RectDto?) {
        if (bounds == null) {
            hasUnderlayBounds = false
        } else {
            hasUnderlayBounds = true
            underlayBoundsLeft = bounds.x
            underlayBoundsTop = bounds.y
            underlayBoundsRight = bounds.x + bounds.width
            underlayBoundsBottom = bounds.y + bounds.height
        }
        invalidate()
    }

    /**
     * Submits a flat frame command list under the default artboard bucket.
     */
    fun submitFrame(
        commands: List<DrawCommandDto>,
        camera: CameraStateDto = this.camera,
        effectQuality: Int = this.effectQuality,
        sceneRevision: Long = -1L,
    ) {
        this.camera = camera
        this.effectQuality = effectQuality
        submitArtboard(
            artboardId = DEFAULT_ARTBOARD_ID,
            contentRevision = sceneRevision,
            bounds = null,
            commands = commands,
        )
    }

    /**
     * Submits or updates a single artboard's commands. On API 29+, unchanged `contentRevision`
     * reuses the recorded `RenderNode` directly during pan/zoom without re-recording commands.
     */
    fun submitArtboard(
        artboardId: Long,
        contentRevision: Long,
        bounds: RectDto?,
        commands: List<DrawCommandDto>,
    ) {
        val activeQuality = frameRateCoordinator?.effectiveQuality() ?: effectQuality
        val existing = artboards[artboardId]
        val needsRecord = existing == null ||
            contentRevision < 0L ||
            existing.contentRevision != contentRevision ||
            existing.recordedQuality != activeQuality

        val entry = existing ?: ArtboardEntry(artboardId).also { artboards[artboardId] = it }
        entry.bounds = bounds
        entry.commands = commands
        entry.contentRevision = contentRevision

        if (needsRecord && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            recordArtboardNode(entry, activeQuality)
        }

        trimArtboardCacheToBudget()
        rebuildArtboardDrawOrder()
        invalidate()
    }

    fun removeArtboard(artboardId: Long) {
        val removed = artboards.remove(artboardId) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            removed.renderNode?.let { RenderNodeApi29.discard(it) }
        }
        removed.renderNode = null
        rebuildArtboardDrawOrder()
        invalidate()
    }

    /**
     * Evicts cached paths, blur filters, and `RenderNode` backing surfaces on memory pressure.
     */
    fun onTrimMemory(@Suppress("UNUSED_PARAMETER") level: Int) {
        binaryPathCache.evictAll()
        blurFilterCache.clear()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            for (i in 0 until artboardDrawOrder.size) {
                artboardDrawOrder[i].renderNode?.let { RenderNodeApi29.discard(it) }
                artboardDrawOrder[i].renderNode = null
                artboardDrawOrder[i].recordedQuality = -1
            }
        }
    }

    fun release() {
        binaryPathCache.evictAll()
        blurFilterCache.clear()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            for (i in 0 until artboardDrawOrder.size) {
                artboardDrawOrder[i].renderNode?.let { RenderNodeApi29.discard(it) }
                artboardDrawOrder[i].renderNode = null
            }
        }
        artboards.clear()
        artboardDrawOrder.clear()
    }

    override fun onDraw(canvas: Canvas) {
        val viewW = width.toFloat()
        val viewH = height.toFloat()
        if (viewW <= 0f || viewH <= 0f) return

        val effectiveQuality = frameRateCoordinator?.effectiveQuality() ?: effectQuality
        val lensFilter = ColorLensFilter.getFilter(colorLensMode)
        var lensSaveCount = -1

        if (lensFilter != null) {
            // Strictly view-bounded layer, never null full-screen bounds.
            lensBoundsRect.set(0f, 0f, viewW, viewH)
            lensPaint.colorFilter = lensFilter
            lensSaveCount = canvas.saveLayer(lensBoundsRect, lensPaint)
        }

        canvas.drawColor(canvasBackgroundColor)

        val cam = camera
        val safeZoom = if (cam.zoom.isFinite() && cam.zoom > 0f) cam.zoom else 1f
        val diffStrategy = ReferenceUnderlayLayer.resolveDifferenceStrategy(
            enabled = underlayLayer.state.differenceModeEnabled,
            sdkInt = Build.VERSION.SDK_INT,
        )

        val worldSave = canvas.save()
        canvas.translate(cam.panX, cam.panY)
        canvas.scale(safeZoom, safeZoom)
        if (cam.rotationDeg != 0f && cam.rotationDeg.isFinite()) {
            canvas.rotate(cam.rotationDeg)
        }

        // Draw non-difference underlay beneath live artwork.
        if (diffStrategy == DifferenceBlendStrategy.DISABLED) {
            drawUnderlayBounds(canvas, viewW, cam.panX, safeZoom)
        }

        // Draw zoom-scaled dot/pixel grid in visible world space.
        if (underlayLayer.state.gridEnabled) {
            val invZoom = 1f / safeZoom
            val vLeft = -cam.panX * invZoom
            val vTop = -cam.panY * invZoom
            underlayLayer.drawGrid(
                canvas = canvas,
                viewportLeft = vLeft,
                viewportTop = vTop,
                viewportRight = vLeft + viewW * invZoom,
                viewportBottom = vTop + viewH * invZoom,
                zoom = safeZoom,
            )
        }

        // Draw live artboards via RenderNode cache (API 29+) or direct Canvas fallback (API 28).
        for (i in 0 until artboardDrawOrder.size) {
            val entry = artboardDrawOrder[i]
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                if (entry.renderNode == null || entry.recordedQuality != effectiveQuality) {
                    recordArtboardNode(entry, effectiveQuality)
                }
                val node = entry.renderNode
                if (node != null) {
                    RenderNodeApi29.draw(canvas, node)
                    continue
                }
            }
            drawCommandList(canvas, entry.commands, effectiveQuality)
        }

        // Draw difference/comparison underlay on top so matching edges cancel to black (API 29+).
        if (diffStrategy != DifferenceBlendStrategy.DISABLED) {
            drawUnderlayBounds(canvas, viewW, cam.panX, safeZoom)
        }

        canvas.restoreToCount(worldSave)

        // Screen-space Split-Curtain divider bar.
        underlayLayer.drawSplitCurtainDivider(canvas, viewW, viewH)

        if (lensSaveCount >= 0) {
            canvas.restoreToCount(lensSaveCount)
        }
    }

    private fun drawUnderlayBounds(canvas: Canvas, viewW: Float, panX: Float, zoom: Float) {
        val left = if (hasUnderlayBounds) underlayBoundsLeft else 0f
        val top = if (hasUnderlayBounds) underlayBoundsTop else 0f
        val right = if (hasUnderlayBounds) underlayBoundsRight else viewW / zoom
        val bottom = if (hasUnderlayBounds) underlayBoundsBottom else height.toFloat() / zoom
        val worldSplitX = if (underlayLayer.state.splitCurtainEnabled) {
            val screenSplit = ReferenceUnderlayLayer.computeSplitCurtainX(
                viewW,
                underlayLayer.state.splitRatio,
            )
            (screenSplit - panX) / zoom
        } else {
            null
        }
        underlayLayer.drawUnderlayInWorld(canvas, left, top, right, bottom, worldSplitX)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun recordArtboardNode(
        entry: ArtboardEntry,
        quality: Int = effectQuality,
    ) {
        val bounds = entry.bounds
        val left: Int
        val top: Int
        val right: Int
        val bottom: Int
        val hasExplicitBounds: Boolean
        if (bounds != null && bounds.width > 0f && bounds.height > 0f) {
            left = bounds.x.toInt()
            top = bounds.y.toInt()
            right = (bounds.x + bounds.width).toInt().coerceAtLeast(left + 1)
            bottom = (bounds.y + bounds.height).toInt().coerceAtLeast(top + 1)
            hasExplicitBounds = true
        } else {
            left = 0
            top = 0
            right = width.coerceAtLeast(1)
            bottom = height.coerceAtLeast(1)
            hasExplicitBounds = false
        }

        val node = RenderNodeApi29.obtainOrCreate(entry.renderNode, entry.artboardId)
        val recordingCanvas = RenderNodeApi29.begin(node, left, top, right, bottom, hasExplicitBounds)
        try {
            if (hasExplicitBounds) {
                recordingCanvas.translate(-left.toFloat(), -top.toFloat())
            }
            drawCommandList(recordingCanvas, entry.commands, quality)
        } finally {
            RenderNodeApi29.end(node)
        }
        entry.renderNode = node
        entry.recordedQuality = quality
    }

    private fun drawCommandList(
        canvas: Canvas,
        commands: List<DrawCommandDto>,
        effectiveQuality: Int,
    ) {
        layerStackTop = 0
        clipStackTop = 0

        for (i in commands.indices) {
            when (val cmd = commands[i]) {
                is DrawCommandDto.PushClip -> handlePushClip(canvas, cmd)
                DrawCommandDto.PopClip -> handlePopClip(canvas)
                is DrawCommandDto.PushLayerEffect -> handlePushLayerEffect(canvas, cmd, effectiveQuality)
                DrawCommandDto.PopLayerEffect -> handlePopLayerEffect(canvas)
                is DrawCommandDto.FillPath -> handleFillPath(canvas, cmd)
                is DrawCommandDto.StrokePath -> handleStrokePath(canvas, cmd)
                is DrawCommandDto.DrawText -> handleDrawText(canvas, cmd)
                is DrawCommandDto.DrawPinBadge -> handleDrawPinBadge(canvas, cmd)
            }
        }

        // Balance any unclosed stack frames safely.
        while (layerStackTop > 0) handlePopLayerEffect(canvas)
        while (clipStackTop > 0) handlePopClip(canvas)
    }

    private fun handlePushClip(canvas: Canvas, cmd: DrawCommandDto.PushClip) {
        if (clipStackTop >= MAX_NESTING_DEPTH) return
        canvas.save()
        clipPushedStack[clipStackTop++] = true

        val clipPath = cmd.path
        if (clipPath != null) {
            canvas.clipPath(binaryPathCache.getOrDecode(clipPath))
            return
        }

        tempRect.set(
            cmd.bounds.x,
            cmd.bounds.y,
            cmd.bounds.x + cmd.bounds.width,
            cmd.bounds.y + cmd.bounds.height,
        )
        val radii = cmd.cornerRadii
        if (populateCornerRadii(radii)) {
            tempClipPath.rewind()
            tempClipPath.addRoundRect(tempRect, cornerRadiiScratch, Path.Direction.CW)
            canvas.clipPath(tempClipPath)
        } else {
            canvas.clipRect(tempRect)
        }
    }

    private fun handlePopClip(canvas: Canvas) {
        if (clipStackTop <= 0) return
        clipStackTop--
        if (clipPushedStack[clipStackTop]) {
            canvas.restore()
            clipPushedStack[clipStackTop] = false
        }
    }

    private fun handlePushLayerEffect(
        canvas: Canvas,
        cmd: DrawCommandDto.PushLayerEffect,
        effectiveQuality: Int,
    ) {
        if (layerStackTop >= MAX_NESTING_DEPTH) return

        val opacity = cmd.opacity.coerceIn(0f, 1f)
        val needsLayer = opacity < 0.999f ||
            cmd.blendMode != BlendModeDto.NORMAL ||
            (effectiveQuality > 0 && cmd.effects.isNotEmpty())

        if (!needsLayer) {
            layerPushedStack[layerStackTop++] = false
            return
        }

        val blurExpand = if (effectiveQuality > 0) maxEffectExpansion(cmd.effects) else 0f
        effectRect.set(
            cmd.bounds.x - blurExpand,
            cmd.bounds.y - blurExpand,
            cmd.bounds.x + cmd.bounds.width + blurExpand,
            cmd.bounds.y + cmd.bounds.height + blurExpand,
        )
        if (effectRect.isEmpty) {
            layerPushedStack[layerStackTop++] = false
            return
        }

        layerPaint.reset()
        layerPaint.isAntiAlias = true
        layerPaint.alpha = (opacity * 255f).roundToInt().coerceIn(0, 255)
        applyBlendMode(layerPaint, cmd.blendMode)

        if (effectiveQuality > 0) {
            val blurRadius = findBlurRadius(cmd.effects)
            if (blurRadius > 0.25f) {
                layerPaint.maskFilter = obtainBlurFilter(blurRadius)
            }
        }

        // Always pass tight node-scoped bounds; never pass null full-screen bounds.
        canvas.saveLayer(effectRect, layerPaint)
        layerPushedStack[layerStackTop++] = true
    }

    private fun handlePopLayerEffect(canvas: Canvas) {
        if (layerStackTop <= 0) return
        layerStackTop--
        if (layerPushedStack[layerStackTop]) {
            canvas.restore()
            layerPushedStack[layerStackTop] = false
        }
    }

    private fun handleFillPath(canvas: Canvas, cmd: DrawCommandDto.FillPath) {
        fillPaint.color = cmd.colorArgb
        canvas.drawPath(binaryPathCache.getOrDecode(cmd.path), fillPaint)
    }

    private fun handleStrokePath(canvas: Canvas, cmd: DrawCommandDto.StrokePath) {
        strokePaint.color = cmd.colorArgb
        strokePaint.strokeWidth = cmd.width.coerceAtLeast(0f)
        strokePaint.strokeCap = when (cmd.cap) {
            StrokeCapDto.BUTT -> Paint.Cap.BUTT
            StrokeCapDto.ROUND -> Paint.Cap.ROUND
            StrokeCapDto.SQUARE -> Paint.Cap.SQUARE
        }
        strokePaint.strokeJoin = when (cmd.join) {
            StrokeJoinDto.MITER -> Paint.Join.MITER
            StrokeJoinDto.ROUND -> Paint.Join.ROUND
            StrokeJoinDto.BEVEL -> Paint.Join.BEVEL
        }
        strokePaint.strokeMiter = cmd.miterLimit.coerceAtLeast(1f)
        canvas.drawPath(binaryPathCache.getOrDecode(cmd.path), strokePaint)
    }

    private fun handleDrawText(canvas: Canvas, cmd: DrawCommandDto.DrawText) {
        textPaint.color = cmd.colorArgb
        textPaint.textSize = cmd.fontSize.coerceAtLeast(1f)
        textPaint.typeface = if (cmd.fontWeight >= 600) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        textPaint.textAlign = when (cmd.align) {
            TextAlignDto.LEFT, TextAlignDto.JUSTIFY -> Paint.Align.LEFT
            TextAlignDto.CENTER -> Paint.Align.CENTER
            TextAlignDto.RIGHT -> Paint.Align.RIGHT
        }
        val anchorX = when (cmd.align) {
            TextAlignDto.LEFT, TextAlignDto.JUSTIFY -> cmd.bounds.x
            TextAlignDto.CENTER -> cmd.bounds.x + cmd.bounds.width * 0.5f
            TextAlignDto.RIGHT -> cmd.bounds.x + cmd.bounds.width
        }
        val baselineY = cmd.bounds.y - textPaint.ascent()
        canvas.drawText(cmd.text, anchorX, baselineY, textPaint)
    }

    private fun handleDrawPinBadge(canvas: Canvas, cmd: DrawCommandDto.DrawPinBadge) {
        badgeFillPaint.color = if (cmd.resolved) BADGE_RESOLVED_COLOR else BADGE_OPEN_COLOR
        canvas.drawCircle(cmd.x, cmd.y, BADGE_RADIUS_PX, badgeFillPaint)
        badgeTextPaint.textSize = BADGE_TEXT_SIZE_PX
        val label = if (cmd.pinNumber in pinNumberLabels.indices) {
            pinNumberLabels[cmd.pinNumber]
        } else {
            cmd.pinNumber.toString()
        }
        val textBaseline = cmd.y - (badgeTextPaint.descent() + badgeTextPaint.ascent()) * 0.5f
        canvas.drawText(label, cmd.x, textBaseline, badgeTextPaint)
    }

    private fun applyBlendMode(paint: Paint, mode: BlendModeDto) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            BlendModeApi29.apply(paint, mode)
        } else {
            paint.xfermode = porterDuffXfermodes[mode.ordinal]
        }
    }

    private fun populateCornerRadii(radii: FloatArray): Boolean {
        var hasPositive = false
        when {
            radii.isEmpty() -> return false
            radii.size == 1 -> {
                val r = radii[0].coerceAtLeast(0f)
                if (r <= 0f) return false
                for (i in 0 until 8) cornerRadiiScratch[i] = r
                return true
            }
            radii.size == 4 -> {
                for (i in 0 until 4) {
                    val r = radii[i].coerceAtLeast(0f)
                    if (r > 0f) hasPositive = true
                    cornerRadiiScratch[i * 2] = r
                    cornerRadiiScratch[i * 2 + 1] = r
                }
                return hasPositive
            }
            else -> {
                val count = radii.size.coerceAtMost(8)
                for (i in 0 until 8) {
                    val r = if (i < count) radii[i].coerceAtLeast(0f) else 0f
                    if (r > 0f) hasPositive = true
                    cornerRadiiScratch[i] = r
                }
                return hasPositive
            }
        }
    }

    private fun obtainBlurFilter(radius: Float): BlurMaskFilter {
        val key = (radius * 2f).roundToInt().coerceAtLeast(1)
        blurFilterCache.get(key)?.let { return it }
        val filter = BlurMaskFilter(key * 0.5f, BlurMaskFilter.Blur.NORMAL)
        if (blurFilterCache.size() < MAX_BLUR_FILTER_CACHE) {
            blurFilterCache.put(key, filter)
        }
        return filter
    }

    private fun maxEffectExpansion(effects: List<LayerEffectDto>): Float {
        var expand = 0f
        for (i in effects.indices) {
            val e = when (val fx = effects[i]) {
                is LayerEffectDto.DropShadow -> fx.blur.coerceAtLeast(0f) * 2f + fx.spread.coerceAtLeast(0f)
                is LayerEffectDto.GaussianBlur -> fx.radius.coerceAtLeast(0f) * 2f
                is LayerEffectDto.InnerShadow -> 0f
            }
            if (e > expand) expand = e
        }
        return expand
    }

    private fun findBlurRadius(effects: List<LayerEffectDto>): Float {
        var maxBlur = 0f
        for (i in effects.indices) {
            val fx = effects[i]
            if (fx is LayerEffectDto.GaussianBlur && fx.radius > maxBlur) {
                maxBlur = fx.radius
            }
        }
        return maxBlur
    }

    private fun trimArtboardCacheToBudget() {
        val budget = capabilityProfile.renderNodeBudget.coerceAtLeast(1)
        if (artboards.size <= budget) return
        val iterator = artboards.entries.iterator()
        while (artboards.size > budget && iterator.hasNext()) {
            val entry = iterator.next().value
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                entry.renderNode?.let { RenderNodeApi29.discard(it) }
            }
            entry.renderNode = null
            iterator.remove()
        }
    }

    private fun rebuildArtboardDrawOrder() {
        artboardDrawOrder.clear()
        for (entry in artboards.values) {
            artboardDrawOrder.add(entry)
        }
    }

    private class ArtboardEntry(
        val artboardId: Long,
        var bounds: RectDto? = null,
        var commands: List<DrawCommandDto> = emptyList(),
        var contentRevision: Long = -1L,
        var recordedQuality: Int = -1,
        var renderNode: Any? = null,
    )

    @RequiresApi(Build.VERSION_CODES.Q)
    private object RenderNodeApi29 {
        fun obtainOrCreate(existing: Any?, artboardId: Long): RenderNode =
            (existing as? RenderNode) ?: RenderNode("artboard_$artboardId")

        fun begin(
            node: RenderNode,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
            clipToBounds: Boolean,
        ): Canvas {
            node.setPosition(left, top, right, bottom)
            node.clipToBounds = clipToBounds
            return node.beginRecording(right - left, bottom - top)
        }

        fun end(node: RenderNode) {
            node.endRecording()
        }

        fun draw(canvas: Canvas, node: Any) {
            val rn = node as? RenderNode ?: return
            canvas.drawRenderNode(rn)
        }

        fun discard(node: Any) {
            val rn = node as? RenderNode ?: return
            rn.discardDisplayList()
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private object BlendModeApi29 {
        fun apply(paint: Paint, mode: BlendModeDto) {
            paint.blendMode = when (mode) {
                BlendModeDto.NORMAL -> BlendMode.SRC_OVER
                BlendModeDto.MULTIPLY -> BlendMode.MULTIPLY
                BlendModeDto.SCREEN -> BlendMode.SCREEN
                BlendModeDto.OVERLAY -> BlendMode.OVERLAY
                BlendModeDto.DARKEN -> BlendMode.DARKEN
                BlendModeDto.LIGHTEN -> BlendMode.LIGHTEN
                BlendModeDto.COLOR_DODGE -> BlendMode.COLOR_DODGE
                BlendModeDto.COLOR_BURN -> BlendMode.COLOR_BURN
                BlendModeDto.HARD_LIGHT -> BlendMode.HARD_LIGHT
                BlendModeDto.SOFT_LIGHT -> BlendMode.SOFT_LIGHT
                BlendModeDto.DIFFERENCE -> BlendMode.DIFFERENCE
                BlendModeDto.EXCLUSION -> BlendMode.EXCLUSION
                BlendModeDto.HUE -> BlendMode.HUE
                BlendModeDto.SATURATION -> BlendMode.SATURATION
                BlendModeDto.COLOR -> BlendMode.COLOR
                BlendModeDto.LUMINOSITY -> BlendMode.LUMINOSITY
            }
        }
    }

    companion object {
        const val DEFAULT_ARTBOARD_ID: Long = 0L
        private const val MAX_NESTING_DEPTH = 64
        private const val MAX_BLUR_FILTER_CACHE = 32
        private const val DEFAULT_PASTEBOARD_COLOR = 0xFF14161A.toInt()
        private const val BADGE_OPEN_COLOR = 0xFFE5484D.toInt()
        private const val BADGE_RESOLVED_COLOR = 0xFF30A46C.toInt()
        private const val BADGE_TEXT_COLOR = 0xFFFFFFFF.toInt()
        private const val BADGE_RADIUS_PX = 14f
        private const val BADGE_TEXT_SIZE_PX = 13f

        /**
         * API 28 `PorterDuff.Mode` fallback mapping; advanced blend modes degrade to `SRC_OVER`.
         */
        internal fun mapPorterDuffFallback(mode: BlendModeDto): PorterDuff.Mode = when (mode) {
            BlendModeDto.NORMAL -> PorterDuff.Mode.SRC_OVER
            BlendModeDto.MULTIPLY -> PorterDuff.Mode.MULTIPLY
            BlendModeDto.SCREEN -> PorterDuff.Mode.SCREEN
            BlendModeDto.OVERLAY -> PorterDuff.Mode.OVERLAY
            BlendModeDto.DARKEN -> PorterDuff.Mode.DARKEN
            BlendModeDto.LIGHTEN -> PorterDuff.Mode.LIGHTEN
            BlendModeDto.COLOR_DODGE,
            BlendModeDto.COLOR_BURN,
            BlendModeDto.HARD_LIGHT,
            BlendModeDto.SOFT_LIGHT,
            BlendModeDto.DIFFERENCE,
            BlendModeDto.EXCLUSION,
            BlendModeDto.HUE,
            BlendModeDto.SATURATION,
            BlendModeDto.COLOR,
            BlendModeDto.LUMINOSITY,
            -> PorterDuff.Mode.SRC_OVER
        }
    }
}
