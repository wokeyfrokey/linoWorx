package com.worx.linoworx.state

import com.worx.contracts.BinaryPathDto
import com.worx.contracts.BlendModeDto
import com.worx.contracts.BooleanOpDto
import com.worx.contracts.BundleExportResultDto
import com.worx.contracts.ColorSpaceDto
import com.worx.contracts.CssApplyResultDto
import com.worx.contracts.CssDiagnosticDto
import com.worx.contracts.CssDiagnosticSeverity
import com.worx.contracts.DrawCommandDto
import com.worx.contracts.EngineErrorDto
import com.worx.contracts.EngineGateway
import com.worx.contracts.EngineInfoDto
import com.worx.contracts.FrameRenderParamsDto
import com.worx.contracts.HistoryRowDto
import com.worx.contracts.HistorySourceDto
import com.worx.contracts.HitTestResultDto
import com.worx.contracts.IconAssetDto
import com.worx.contracts.IconPackManifestDto
import com.worx.contracts.LayerEffectDto
import com.worx.contracts.LayerRowDto
import com.worx.contracts.McpPatchResultDto
import com.worx.contracts.RectDto
import com.worx.contracts.SnapGuideDto
import com.worx.contracts.StrokeCapDto
import com.worx.contracts.StrokeJoinDto
import com.worx.contracts.StudioMode
import com.worx.contracts.TextAlignDto
import com.worx.contracts.TokenBlastRadiusDto
import com.worx.contracts.WidthStopDto
import com.worx.linoworx.bridge.FfiBinaryPath
import com.worx.linoworx.bridge.FfiBlendMode
import com.worx.linoworx.bridge.FfiBooleanOp
import com.worx.linoworx.bridge.FfiColorSpace
import com.worx.linoworx.bridge.FfiDiagnosticSeverity
import com.worx.linoworx.bridge.FfiDrawCommand
import com.worx.linoworx.bridge.FfiEngineException
import com.worx.linoworx.bridge.FfiFrameRenderParams
import com.worx.linoworx.bridge.FfiHistorySource
import com.worx.linoworx.bridge.FfiLayerEffect
import com.worx.linoworx.bridge.FfiRect
import com.worx.linoworx.bridge.FfiStrokeCap
import com.worx.linoworx.bridge.FfiStrokeJoin
import com.worx.linoworx.bridge.FfiStrokePoint
import com.worx.linoworx.bridge.FfiTextAlign
import com.worx.linoworx.bridge.FfiTransformUpdate
import com.worx.linoworx.bridge.FfiWidthStop
import com.worx.linoworx.bridge.FfiWorkspaceMode
import com.worx.linoworx.bridge.LinoWorxEngine
import java.io.Closeable

/**
 * Typed domain exception raised by [LinoWorxEngineAdapter] so callers outside `state/` never
 * depend on `FfiEngineException`.
 */
class EngineGatewayException(
    val code: String,
    override val message: String,
    cause: Throwable? = null,
) : RuntimeException("$code: $message", cause)

/**
 * Sole adapter translating pure Kotlin `worx-contracts` DTOs to/from generated UniFFI
 * `com.worx.linoworx.bridge.*` types.
 */
class LinoWorxEngineAdapter(
    private val engine: LinoWorxEngine,
    private val onError: ((EngineErrorDto) -> Unit)? = null,
) : EngineGateway, Closeable {

    private inline fun <T> guardFfi(noinline defaultValue: (() -> T)? = null, block: () -> T): T {
        return try {
            block()
        } catch (e: FfiEngineException.Engine) {
            val dto = EngineErrorDto(
                code = e.code,
                message = e.detail,
                nodeId = null,
                line = null,
                column = null,
                timestampMs = System.currentTimeMillis(),
            )
            onError?.invoke(dto)
            if (defaultValue != null) {
                defaultValue()
            } else {
                throw EngineGatewayException(code = e.code, message = e.detail, cause = e)
            }
        }
    }

    override fun getEngineInfo(): EngineInfoDto = guardFfi {
        val info = engine.getEngineInfo()
        EngineInfoDto(
            worxPlatformVer = info.worxPlatformVer,
            engineApiVersion = info.engineApiVersion.toInt(),
            containerVersion = info.containerVersion.toInt(),
            schemaVersion = info.schemaVersion.toInt(),
            supportedTargetStacks = info.supportedTargetStacks,
            capabilities = info.capabilities,
        )
    }

    override fun currentRevision(): Long = guardFfi(defaultValue = { 0L }) {
        engine.currentRevision().toLong()
    }

    override fun createNode(
        name: String,
        kindJson: String,
        parentId: Long?,
        bounds: RectDto,
    ): Long = guardFfi(defaultValue = { 0L }) {
        engine.createNode(
            name = name,
            kindJson = kindJson,
            parentId = parentId?.toULong(),
            bounds = bounds.toFfi(),
        ).toLong()
    }

    override fun deleteNode(nodeId: Long) {
        guardFfi(defaultValue = { Unit }) {
            engine.deleteNode(nodeId.toULong())
        }
    }

    override fun reparentNode(nodeId: Long, newParentId: Long?, newIndex: Int) {
        guardFfi(defaultValue = { Unit }) {
            engine.reparentNode(
                nodeId = nodeId.toULong(),
                newParentId = newParentId?.toULong(),
                newIndex = newIndex.coerceAtLeast(0).toUInt(),
            )
        }
    }

    override fun applyCssSheet(css: String): CssApplyResultDto = guardFfi(
        defaultValue = {
            CssApplyResultDto(
                accepted = false,
                revision = currentRevision(),
                diagnostics = emptyList(),
            )
        },
    ) {
        val result = engine.applyCssSheet(css)
        CssApplyResultDto(
            accepted = result.accepted,
            revision = result.revision.toLong(),
            diagnostics = result.diagnostics.map { diag ->
                CssDiagnosticDto(
                    line = diag.line.toInt(),
                    column = diag.column.toInt(),
                    message = diag.message,
                    severity = diag.severity.toDto(),
                )
            },
        )
    }

    override fun tokenBlastRadius(tokenName: String): TokenBlastRadiusDto = guardFfi(
        defaultValue = { TokenBlastRadiusDto(tokenName = tokenName, nodeIds = emptyList(), frameCount = 0) },
    ) {
        val res = engine.tokenBlastRadius(tokenName)
        TokenBlastRadiusDto(
            tokenName = res.tokenName,
            nodeIds = res.nodeIds.map { it.toLong() },
            frameCount = res.frameCount.toInt(),
        )
    }

    override fun setWidthStop(nodeId: Long, stop: WidthStopDto, coalesceKey: Long?) {
        guardFfi(defaultValue = { Unit }) {
            engine.setWidthStop(
                nodeId = nodeId.toULong(),
                stop = FfiWidthStop(
                    t = stop.t,
                    leftWidth = stop.leftWidth,
                    rightWidth = stop.rightWidth,
                ),
                coalesceKey = coalesceKey?.toULong(),
            )
        }
    }

    override fun booleanOp(nodeA: Long, nodeB: Long, op: BooleanOpDto): Long = guardFfi(
        defaultValue = { 0L },
    ) {
        engine.booleanOp(nodeA.toULong(), nodeB.toULong(), op.toFfi()).toLong()
    }

    override fun applyTransformBatch(updates: List<Pair<Long, RectDto>>, coalesceKey: Long?) {
        guardFfi(defaultValue = { Unit }) {
            engine.applyTransformBatch(
                updates = updates.map { (id, rect) ->
                    FfiTransformUpdate(nodeId = id.toULong(), bounds = rect.toFfi())
                },
                coalesceKey = coalesceKey?.toULong(),
            )
        }
    }

    override fun addAnnotation(
        targetNodeId: Long?,
        bounds: RectDto,
        category: String,
        note: String,
        strokePoints: List<Triple<Float, Float, Float>>,
    ): Long = guardFfi(defaultValue = { 0L }) {
        engine.addAnnotation(
            targetNodeId = targetNodeId?.toULong(),
            bounds = bounds.toFfi(),
            category = category,
            note = note,
            strokePoints = strokePoints.map { (x, y, p) -> FfiStrokePoint(x = x, y = y, pressure = p) },
        ).toLong()
    }

    override fun resolveAnnotation(nodeId: Long, resolved: Boolean, summary: String?) {
        guardFfi(defaultValue = { Unit }) {
            engine.resolveAnnotation(nodeId = nodeId.toULong(), resolved = resolved, summary = summary)
        }
    }

    override fun importBundle(manifestJson: String, sceneJson: String, specCss: String): Long = guardFfi(
        defaultValue = { 0L },
    ) {
        engine.importBundle(manifestJson, sceneJson, specCss).toLong()
    }

    override fun exportOpenCodeBundle(targetStack: String, mode: String): BundleExportResultDto = guardFfi(
        defaultValue = { BundleExportResultDto(bundleId = "", files = emptyMap(), revision = currentRevision()) },
    ) {
        val result = engine.exportOpencodeBundle(targetStack = targetStack, mode = mode)
        BundleExportResultDto(
            bundleId = result.bundleId,
            files = result.files,
            revision = result.revision.toLong(),
        )
    }

    override fun hitTest(
        x: Float,
        y: Float,
        mode: StudioMode,
        zoom: Float,
        isolationRoot: Long?,
    ): HitTestResultDto? = guardFfi(defaultValue = { null }) {
        engine.hitTest(
            x = x,
            y = y,
            mode = mode.toFfi(),
            zoom = zoom,
            isolationRoot = isolationRoot?.toULong(),
        )?.let { hit ->
            HitTestResultDto(
                nodeId = hit.nodeId.toLong(),
                hitKindMask = hit.hitKindMask.toInt(),
                anchorIndex = hit.anchorIndex?.toInt(),
                widthStopIndex = hit.widthStopIndex?.toInt(),
                distance = hit.distance,
            )
        }
    }

    override fun snapCandidates(
        bounds: RectDto,
        mode: StudioMode,
        zoom: Float,
        disabled: Boolean,
    ): List<SnapGuideDto> = guardFfi(defaultValue = { emptyList() }) {
        engine.snapCandidates(
            bounds = bounds.toFfi(),
            mode = mode.toFfi(),
            zoom = zoom,
            disabled = disabled,
        ).map { guide ->
            SnapGuideDto(
                isVertical = guide.isVertical,
                position = guide.position,
                sourceLabel = guide.sourceLabel,
                start = guide.start,
                end = guide.end,
            )
        }
    }

    override fun renderFrame(params: FrameRenderParamsDto): List<DrawCommandDto> = guardFfi(
        defaultValue = { emptyList() },
    ) {
        engine.renderFrame(
            FfiFrameRenderParams(
                viewport = params.viewport.toFfi(),
                zoom = params.zoom,
                mode = params.mode.toFfi(),
                effectQuality = params.effectQuality.coerceIn(0, 2).toUByte(),
                colorSpace = params.colorSpace.toFfi(),
                isolationRoot = params.isolationRoot?.toULong(),
                includeAnnotations = params.includeAnnotations,
                includeSlices = params.includeSlices,
            ),
        ).map { it.toDto() }
    }

    override fun listLayerRows(mode: StudioMode): List<LayerRowDto> = guardFfi(
        defaultValue = { emptyList() },
    ) {
        engine.listLayerRows(mode.toFfi()).map { row ->
            LayerRowDto(
                nodeId = row.nodeId.toLong(),
                depth = row.depth.toInt(),
                isExpanded = row.isExpanded,
                hasChildren = row.hasChildren,
                kindIcon = row.kindIcon,
                name = row.name,
                cssClassChip = row.cssClassChip,
                visible = row.visible,
                locked = row.locked,
                isMask = row.isMask,
                hasMask = row.hasMask,
                hasEffects = row.hasEffects,
                modifiedStatus = row.modifiedStatus,
            )
        }
    }

    override fun listHistoryRows(): List<HistoryRowDto> = guardFfi(
        defaultValue = { emptyList() },
    ) {
        engine.listHistoryRows().map { row ->
            HistoryRowDto(
                id = row.id.toLong(),
                label = row.label,
                source = row.source.toDto(),
                timestampMs = row.timestampMs.toLong(),
                isCurrent = row.isCurrent,
                isOnActiveBranch = row.isOnActiveBranch,
                branchCount = row.branchCount.toInt(),
                activeBranchIndex = row.activeBranchIndex.toInt(),
            )
        }
    }

    override fun undo(): String? = guardFfi(defaultValue = { null }) {
        engine.undo()
    }

    override fun redo(): String? = guardFfi(defaultValue = { null }) {
        engine.redo()
    }

    override fun cycleFuture(): Long? = guardFfi(defaultValue = { null }) {
        engine.cycleFuture()?.toLong()
    }

    override fun scrubHistory(targetId: Long?) {
        guardFfi(defaultValue = { Unit }) {
            engine.scrubHistory(targetId?.toULong())
        }
    }

    override fun applyMcpBatch(baseRev: Long, opsJson: String, label: String): McpPatchResultDto = guardFfi(
        defaultValue = {
            McpPatchResultDto(
                applied = false,
                currentRevision = currentRevision(),
                conflictDiffJson = null,
                summary = "Engine error while applying MCP batch",
            )
        },
    ) {
        val res = engine.applyMcpBatch(
            baseRev = baseRev.coerceAtLeast(0L).toULong(),
            opsJson = opsJson,
            label = label,
        )
        McpPatchResultDto(
            applied = res.applied,
            currentRevision = res.currentRevision.toLong(),
            conflictDiffJson = res.conflictDiffJson,
            summary = res.summary,
        )
    }

    override fun ingestIconSvg(svgContent: String, packId: String, iconName: String): IconPackManifestDto = guardFfi(
        defaultValue = {
            IconPackManifestDto(
                schemaVersion = 1,
                packId = packId,
                displayName = packId,
                sourceType = "svg",
                icons = emptyList(),
            )
        },
    ) {
        val manifest = engine.ingestIconSvg(svgContent = svgContent, packId = packId, iconName = iconName)
        IconPackManifestDto(
            schemaVersion = manifest.schemaVersion.toInt(),
            packId = manifest.packId,
            displayName = manifest.displayName,
            sourceType = manifest.sourceType,
            icons = manifest.icons.map { icon ->
                IconAssetDto(
                    id = icon.id,
                    name = icon.name,
                    kind = icon.kind,
                    tintable = icon.tintable,
                    viewBox = icon.viewbox.toFloatArray(),
                    tags = icon.tags,
                    svgPath = icon.svgPath,
                )
            },
        )
    }

    override fun saveWorx(targetPath: String): Boolean = guardFfi(defaultValue = { false }) {
        engine.saveWorx(targetPath)
    }

    override fun loadWorx(sourcePath: String): Boolean = guardFfi(defaultValue = { false }) {
        engine.loadWorx(sourcePath)
    }

    override fun exportSvg(rootNodeId: Long?): String = guardFfi(defaultValue = { "" }) {
        engine.exportSvg(rootNodeId?.toULong())
    }

    override fun recentErrors(): List<EngineErrorDto> = guardFfi(defaultValue = { emptyList() }) {
        engine.recentErrors().map { entry ->
            EngineErrorDto(
                code = entry.code,
                message = entry.message,
                nodeId = entry.nodeId?.toLong(),
                line = entry.line?.toInt(),
                column = entry.column?.toInt(),
                timestampMs = entry.timestampMs.toLong(),
            )
        }
    }

    override fun close() {
        engine.close()
    }
}

private fun RectDto.toFfi(): FfiRect = FfiRect(x = x, y = y, width = width, height = height)

private fun FfiRect.toDto(): RectDto = RectDto(x = x, y = y, width = width, height = height)

private fun FfiBinaryPath.toDto(): BinaryPathDto = BinaryPathDto(
    nodeId = nodeId.toLong(),
    geomRev = geomRev.toLong(),
    verbs = verbs,
    coords = coords.toFloatArray(),
)

private fun StudioMode.toFfi(): FfiWorkspaceMode = when (this) {
    StudioMode.VECTOR -> FfiWorkspaceMode.VECTOR
    StudioMode.LAYOUT -> FfiWorkspaceMode.LAYOUT
    StudioMode.CODE -> FfiWorkspaceMode.CODE
    StudioMode.AUDIT -> FfiWorkspaceMode.AUDIT
    StudioMode.EXPORT -> FfiWorkspaceMode.EXPORT
}

private fun BooleanOpDto.toFfi(): FfiBooleanOp = when (this) {
    BooleanOpDto.UNION -> FfiBooleanOp.UNION
    BooleanOpDto.SUBTRACT -> FfiBooleanOp.SUBTRACT
    BooleanOpDto.INTERSECT -> FfiBooleanOp.INTERSECT
    BooleanOpDto.EXCLUDE -> FfiBooleanOp.EXCLUDE
}

private fun ColorSpaceDto.toFfi(): FfiColorSpace = when (this) {
    ColorSpaceDto.SRGB -> FfiColorSpace.SRGB
    ColorSpaceDto.DISPLAY_P3 -> FfiColorSpace.DISPLAY_P3
}

private fun FfiColorSpace.toDto(): ColorSpaceDto = when (this) {
    FfiColorSpace.SRGB -> ColorSpaceDto.SRGB
    FfiColorSpace.DISPLAY_P3 -> ColorSpaceDto.DISPLAY_P3
}

private fun FfiDiagnosticSeverity.toDto(): CssDiagnosticSeverity = when (this) {
    FfiDiagnosticSeverity.ERROR -> CssDiagnosticSeverity.ERROR
    FfiDiagnosticSeverity.WARNING -> CssDiagnosticSeverity.WARNING
}

private fun FfiHistorySource.toDto(): HistorySourceDto = when (this) {
    FfiHistorySource.USER -> HistorySourceDto.USER
    FfiHistorySource.OPEN_CODE_MCP -> HistorySourceDto.OPENCODE_MCP
    FfiHistorySource.IMPORT -> HistorySourceDto.IMPORT
}

private fun FfiBlendMode.toDto(): BlendModeDto = when (this) {
    FfiBlendMode.NORMAL -> BlendModeDto.NORMAL
    FfiBlendMode.MULTIPLY -> BlendModeDto.MULTIPLY
    FfiBlendMode.SCREEN -> BlendModeDto.SCREEN
    FfiBlendMode.OVERLAY -> BlendModeDto.OVERLAY
    FfiBlendMode.DARKEN -> BlendModeDto.DARKEN
    FfiBlendMode.LIGHTEN -> BlendModeDto.LIGHTEN
    FfiBlendMode.COLOR_DODGE -> BlendModeDto.COLOR_DODGE
    FfiBlendMode.COLOR_BURN -> BlendModeDto.COLOR_BURN
    FfiBlendMode.HARD_LIGHT -> BlendModeDto.HARD_LIGHT
    FfiBlendMode.SOFT_LIGHT -> BlendModeDto.SOFT_LIGHT
    FfiBlendMode.DIFFERENCE -> BlendModeDto.DIFFERENCE
    FfiBlendMode.EXCLUSION -> BlendModeDto.EXCLUSION
    FfiBlendMode.HUE -> BlendModeDto.HUE
    FfiBlendMode.SATURATION -> BlendModeDto.SATURATION
    FfiBlendMode.COLOR -> BlendModeDto.COLOR
    FfiBlendMode.LUMINOSITY -> BlendModeDto.LUMINOSITY
}

private fun FfiStrokeCap.toDto(): StrokeCapDto = when (this) {
    FfiStrokeCap.BUTT -> StrokeCapDto.BUTT
    FfiStrokeCap.ROUND -> StrokeCapDto.ROUND
    FfiStrokeCap.SQUARE -> StrokeCapDto.SQUARE
}

private fun FfiStrokeJoin.toDto(): StrokeJoinDto = when (this) {
    FfiStrokeJoin.MITER -> StrokeJoinDto.MITER
    FfiStrokeJoin.ROUND -> StrokeJoinDto.ROUND
    FfiStrokeJoin.BEVEL -> StrokeJoinDto.BEVEL
}

private fun FfiTextAlign.toDto(): TextAlignDto = when (this) {
    FfiTextAlign.LEFT -> TextAlignDto.LEFT
    FfiTextAlign.CENTER -> TextAlignDto.CENTER
    FfiTextAlign.RIGHT -> TextAlignDto.RIGHT
    FfiTextAlign.JUSTIFY -> TextAlignDto.JUSTIFY
}

private fun FfiLayerEffect.toDto(): LayerEffectDto = when (this) {
    is FfiLayerEffect.DropShadow -> LayerEffectDto.DropShadow(
        dx = dx,
        dy = dy,
        blur = blur,
        spread = spread,
        colorArgb = colorArgb.toInt(),
    )
    is FfiLayerEffect.InnerShadow -> LayerEffectDto.InnerShadow(
        dx = dx,
        dy = dy,
        blur = blur,
        spread = spread,
        colorArgb = colorArgb.toInt(),
    )
    is FfiLayerEffect.GaussianBlur -> LayerEffectDto.GaussianBlur(radius = radius)
}

private fun FfiDrawCommand.toDto(): DrawCommandDto = when (this) {
    is FfiDrawCommand.PushClip -> DrawCommandDto.PushClip(
        nodeId = nodeId.toLong(),
        bounds = bounds.toDto(),
        cornerRadii = cornerRadii.toFloatArray(),
        path = path?.toDto(),
        isMask = isMask,
    )
    FfiDrawCommand.PopClip -> DrawCommandDto.PopClip
    is FfiDrawCommand.PushLayerEffect -> DrawCommandDto.PushLayerEffect(
        nodeId = nodeId.toLong(),
        bounds = bounds.toDto(),
        opacity = opacity,
        blendMode = blendMode.toDto(),
        effects = effects.map { it.toDto() },
    )
    FfiDrawCommand.PopLayerEffect -> DrawCommandDto.PopLayerEffect
    is FfiDrawCommand.FillPath -> DrawCommandDto.FillPath(
        nodeId = nodeId.toLong(),
        path = path.toDto(),
        colorArgb = colorArgb.toInt(),
        colorSpace = colorSpace.toDto(),
    )
    is FfiDrawCommand.StrokePath -> DrawCommandDto.StrokePath(
        nodeId = nodeId.toLong(),
        path = path.toDto(),
        colorArgb = colorArgb.toInt(),
        width = width,
        cap = cap.toDto(),
        join = join.toDto(),
        miterLimit = miterLimit,
        colorSpace = colorSpace.toDto(),
    )
    is FfiDrawCommand.DrawText -> DrawCommandDto.DrawText(
        nodeId = nodeId.toLong(),
        bounds = bounds.toDto(),
        text = text,
        fontFamily = fontFamily,
        fontSize = fontSize,
        fontWeight = fontWeight.toInt(),
        lineHeight = lineHeight,
        align = align.toDto(),
        colorArgb = colorArgb.toInt(),
    )
    is FfiDrawCommand.DrawPinBadge -> DrawCommandDto.DrawPinBadge(
        nodeId = nodeId.toLong(),
        pinNumber = pinNumber.toInt(),
        x = x,
        y = y,
        resolved = resolved,
    )
}

/**
 * Fallback [EngineGateway] used strictly for Compose previews and JVM unit tests when
 * `liblinoworx_engine.so` is not loaded.
 */
class NoOpEngineGateway(
    private var revision: Long = 1L,
) : EngineGateway {
    override fun getEngineInfo(): EngineInfoDto = EngineInfoDto(
        worxPlatformVer = "0.1.0",
        engineApiVersion = 1,
        containerVersion = 1,
        schemaVersion = 1,
        supportedTargetStacks = listOf("compose", "qml", "godot", "web"),
        capabilities = listOf("vector", "layout", "style", "redline_audit"),
    )

    override fun currentRevision(): Long = revision

    override fun createNode(name: String, kindJson: String, parentId: Long?, bounds: RectDto): Long = ++revision

    override fun deleteNode(nodeId: Long) {
        revision++
    }

    override fun reparentNode(nodeId: Long, newParentId: Long?, newIndex: Int) {
        revision++
    }

    override fun applyCssSheet(css: String): CssApplyResultDto {
        revision++
        return CssApplyResultDto(accepted = true, revision = revision, diagnostics = emptyList())
    }

    override fun tokenBlastRadius(tokenName: String): TokenBlastRadiusDto =
        TokenBlastRadiusDto(tokenName = tokenName, nodeIds = emptyList(), frameCount = 0)

    override fun setWidthStop(nodeId: Long, stop: WidthStopDto, coalesceKey: Long?) {
        revision++
    }

    override fun booleanOp(nodeA: Long, nodeB: Long, op: BooleanOpDto): Long = ++revision

    override fun applyTransformBatch(updates: List<Pair<Long, RectDto>>, coalesceKey: Long?) {
        revision++
    }

    override fun addAnnotation(
        targetNodeId: Long?,
        bounds: RectDto,
        category: String,
        note: String,
        strokePoints: List<Triple<Float, Float, Float>>,
    ): Long = ++revision

    override fun resolveAnnotation(nodeId: Long, resolved: Boolean, summary: String?) {
        revision++
    }

    override fun importBundle(manifestJson: String, sceneJson: String, specCss: String): Long = ++revision

    override fun exportOpenCodeBundle(targetStack: String, mode: String): BundleExportResultDto =
        BundleExportResultDto(bundleId = "noop", files = emptyMap(), revision = revision)

    override fun hitTest(x: Float, y: Float, mode: StudioMode, zoom: Float, isolationRoot: Long?): HitTestResultDto? =
        null

    override fun snapCandidates(bounds: RectDto, mode: StudioMode, zoom: Float, disabled: Boolean): List<SnapGuideDto> =
        emptyList()

    override fun renderFrame(params: FrameRenderParamsDto): List<DrawCommandDto> = emptyList()

    override fun listLayerRows(mode: StudioMode): List<LayerRowDto> = emptyList()

    override fun listHistoryRows(): List<HistoryRowDto> = emptyList()

    override fun undo(): String? = null

    override fun redo(): String? = null

    override fun cycleFuture(): Long? = null

    override fun scrubHistory(targetId: Long?) = Unit

    override fun applyMcpBatch(baseRev: Long, opsJson: String, label: String): McpPatchResultDto {
        return if (baseRev == revision) {
            revision++
            McpPatchResultDto(
                applied = true,
                currentRevision = revision,
                conflictDiffJson = null,
                summary = label,
            )
        } else {
            McpPatchResultDto(
                applied = false,
                currentRevision = revision,
                conflictDiffJson = "{\"revision\":$revision}",
                summary = "Conflict: expected $baseRev, current $revision",
            )
        }
    }

    override fun ingestIconSvg(svgContent: String, packId: String, iconName: String): IconPackManifestDto =
        IconPackManifestDto(
            schemaVersion = 1,
            packId = packId,
            displayName = packId,
            sourceType = "svg",
            icons = emptyList(),
        )

    override fun saveWorx(targetPath: String): Boolean = true

    override fun loadWorx(sourcePath: String): Boolean = true

    override fun exportSvg(rootNodeId: Long?): String = "<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>"

    override fun recentErrors(): List<EngineErrorDto> = emptyList()
}

/**
 * Loads the native Rust engine when available, falling back to [NoOpEngineGateway] only when
 * running in environments without `liblinoworx_engine.so` (Compose previews / JVM tests).
 */
fun createDefaultEngineGateway(onError: ((EngineErrorDto) -> Unit)? = null): EngineGateway {
    return try {
        LinoWorxEngineAdapter(LinoWorxEngine(), onError = onError)
    } catch (_: UnsatisfiedLinkError) {
        NoOpEngineGateway()
    }
}
