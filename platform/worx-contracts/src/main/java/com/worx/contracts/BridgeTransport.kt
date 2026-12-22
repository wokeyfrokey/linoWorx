package com.worx.contracts

import kotlinx.coroutines.flow.StateFlow

enum class BridgeConnectionStatus {
    OFFLINE,
    CONNECTING,
    CONNECTED_ADB,
    CONNECTED_LAN,
    ERROR,
}

data class McpWriteRequest(
    val toolName: String,
    val baseRev: Long,
    val payloadJson: String,
    val label: String,
)

data class McpWriteResponse(
    val accepted: Boolean,
    val currentRev: Long,
    val diffJson: String?,
    val message: String,
)

interface BridgeTransport {
    val status: StateFlow<BridgeConnectionStatus>
    suspend fun pushBundle(bundle: BundleExportResultDto): Boolean
    suspend fun readResource(uri: String): String?
    suspend fun submitWrite(request: McpWriteRequest): McpWriteResponse
}
