package com.worx.contracts

/**
 * Pure Kotlin contract fronting the Rust engine gateway (implemented solely by LinoWorxViewModel / bridge adapter).
 */
interface EngineGateway {
    fun getEngineInfo(): EngineInfoDto
    fun currentRevision(): Long
    fun createNode(
        name: String,
        kindJson: String,
        parentId: Long?,
        bounds: RectDto,
    ): Long

    fun deleteNode(nodeId: Long)
    fun reparentNode(nodeId: Long, newParentId: Long?, newIndex: Int)
    fun applyCssSheet(css: String): CssApplyResultDto
    fun tokenBlastRadius(tokenName: String): TokenBlastRadiusDto
    fun setWidthStop(nodeId: Long, stop: WidthStopDto, coalesceKey: Long? = null)
    fun booleanOp(nodeA: Long, nodeB: Long, op: BooleanOpDto): Long
    fun applyTransformBatch(updates: List<Pair<Long, RectDto>>, coalesceKey: Long? = null)
    fun addAnnotation(
        targetNodeId: Long?,
        bounds: RectDto,
        category: String,
        note: String,
        strokePoints: List<Triple<Float, Float, Float>> = emptyList(),
    ): Long

    fun resolveAnnotation(nodeId: Long, resolved: Boolean, summary: String?)
    fun importBundle(manifestJson: String, sceneJson: String, specCss: String): Long
    fun exportOpenCodeBundle(targetStack: String, mode: String): BundleExportResultDto
    fun hitTest(x: Float, y: Float, mode: StudioMode, zoom: Float, isolationRoot: Long?): HitTestResultDto?
    fun snapCandidates(bounds: RectDto, mode: StudioMode, zoom: Float, disabled: Boolean): List<SnapGuideDto>
    fun renderFrame(params: FrameRenderParamsDto): List<DrawCommandDto>
    fun listLayerRows(mode: StudioMode): List<LayerRowDto>
    fun listHistoryRows(): List<HistoryRowDto>
    fun undo(): String?
    fun redo(): String?
    fun cycleFuture(): Long?
    fun scrubHistory(targetId: Long?)
    fun applyMcpBatch(baseRev: Long, opsJson: String, label: String): McpPatchResultDto
    fun ingestIconSvg(svgContent: String, packId: String, iconName: String): IconPackManifestDto
    fun saveWorx(targetPath: String): Boolean
    fun loadWorx(sourcePath: String): Boolean
    fun exportSvg(rootNodeId: Long?): String
    fun recentErrors(): List<EngineErrorDto>
}
