package com.worx.contracts

enum class HistorySourceDto {
    USER,
    OPENCODE_MCP,
    IMPORT,
}

enum class CssDiagnosticSeverity {
    ERROR,
    WARNING,
}

data class CssDiagnosticDto(
    val line: Int,
    val column: Int,
    val message: String,
    val severity: CssDiagnosticSeverity,
)

data class LayerRowDto(
    val nodeId: Long,
    val depth: Int,
    val isExpanded: Boolean,
    val hasChildren: Boolean,
    val kindIcon: String,
    val name: String,
    val cssClassChip: String?,
    val visible: Boolean,
    val locked: Boolean,
    val isMask: Boolean,
    val hasMask: Boolean,
    val hasEffects: Boolean,
    val modifiedStatus: String?,
)

data class HistoryRowDto(
    val id: Long,
    val label: String,
    val source: HistorySourceDto,
    val timestampMs: Long,
    val isCurrent: Boolean,
    val isOnActiveBranch: Boolean,
    val branchCount: Int,
    val activeBranchIndex: Int,
)

data class HitTestResultDto(
    val nodeId: Long,
    val hitKindMask: Int,
    val anchorIndex: Int?,
    val widthStopIndex: Int?,
    val distance: Float,
)

data class SnapGuideDto(
    val isVertical: Boolean,
    val position: Float,
    val sourceLabel: String,
    val start: Float,
    val end: Float,
)

data class EngineInfoDto(
    val worxPlatformVer: String,
    val engineApiVersion: Int,
    val containerVersion: Int,
    val schemaVersion: Int,
    val supportedTargetStacks: List<String>,
    val capabilities: List<String>,
)

data class EngineErrorDto(
    val code: String,
    val message: String,
    val nodeId: Long?,
    val line: Int?,
    val column: Int?,
    val timestampMs: Long,
)

data class AnnotationDto(
    val nodeId: Long,
    val pinNumber: Int,
    val targetNodeId: Long?,
    val category: String,
    val note: String,
    val resolved: Boolean,
    val resolutionSummary: String?,
    val x: Float,
    val y: Float,
)

data class FlowConnectorDto(
    val id: Long,
    val fromNodeId: Long,
    val toNodeId: Long,
    val label: String,
    val style: String,
)

data class StoryboardCaptionDto(
    val nodeId: Long,
    val title: String,
    val route: String,
    val userIntent: String,
    val requiredStates: List<String>,
    val notes: String,
)

data class IconAssetDto(
    val id: String,
    val name: String,
    val kind: String,
    val tintable: Boolean,
    val viewBox: FloatArray,
    val tags: List<String>,
    val svgPath: String,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is IconAssetDto) return false
        return id == other.id &&
            name == other.name &&
            kind == other.kind &&
            tintable == other.tintable &&
            viewBox.contentEquals(other.viewBox) &&
            tags == other.tags &&
            svgPath == other.svgPath
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + kind.hashCode()
        result = 31 * result + tintable.hashCode()
        result = 31 * result + viewBox.contentHashCode()
        result = 31 * result + tags.hashCode()
        result = 31 * result + svgPath.hashCode()
        return result
    }
}

data class IconPackManifestDto(
    val schemaVersion: Int,
    val packId: String,
    val displayName: String,
    val sourceType: String,
    val icons: List<IconAssetDto>,
)

data class BundleExportResultDto(
    val bundleId: String,
    val files: Map<String, String>,
    val revision: Long,
)

data class McpPatchResultDto(
    val applied: Boolean,
    val currentRevision: Long,
    val conflictDiffJson: String?,
    val summary: String,
)

enum class BooleanOpDto {
    UNION,
    SUBTRACT,
    INTERSECT,
    EXCLUDE,
}

data class WidthStopDto(
    val t: Double,
    val leftWidth: Float,
    val rightWidth: Float,
)

data class CssApplyResultDto(
    val accepted: Boolean,
    val revision: Long,
    val diagnostics: List<CssDiagnosticDto>,
)

data class TokenBlastRadiusDto(
    val tokenName: String,
    val nodeIds: List<Long>,
    val frameCount: Int,
)

data class CameraStateDto(
    val panX: Float = 0f,
    val panY: Float = 0f,
    val zoom: Float = 1f,
    val rotationDeg: Float = 0f,
)
