package com.worx.opencode

import com.worx.contracts.BridgeConnectionStatus
import com.worx.contracts.BridgeTransport
import com.worx.contracts.BundleExportResultDto
import com.worx.contracts.McpWriteRequest
import com.worx.contracts.McpWriteResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Implements [BridgeTransport] over `adb reverse` (`http://127.0.0.1:8765`) or an optional
 * LAN host with `X-Worx-Token` pairing header.
 */
class LocalBridgeClient(
    private val baseUrl: String = McpLiveEndpoint.DEFAULT_ADB_URL,
    private val pairingToken: String? = null,
    private val localEndpoint: McpLiveEndpoint? = null,
    private val timeoutMs: Int = 2500,
) : BridgeTransport {

    private val _status = MutableStateFlow(BridgeConnectionStatus.OFFLINE)
    override val status: StateFlow<BridgeConnectionStatus> = _status.asStateFlow()

    private val isLoopback: Boolean
        get() = baseUrl.contains("127.0.0.1") || baseUrl.contains("localhost")

    suspend fun probeHealth(): Boolean = withContext(Dispatchers.IO) {
        _status.value = BridgeConnectionStatus.CONNECTING
        val ok = runCatching {
            val conn = openConnection("$baseUrl/health", "GET")
            try {
                conn.responseCode in 200..299
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(false)

        _status.value = when {
            ok && isLoopback -> BridgeConnectionStatus.CONNECTED_ADB
            ok -> BridgeConnectionStatus.CONNECTED_LAN
            else -> BridgeConnectionStatus.OFFLINE
        }
        ok
    }

    override suspend fun pushBundle(bundle: BundleExportResultDto): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val payload = buildBundlePayloadJson(bundle)
                val conn = openConnection("$baseUrl/bundle", "POST")
                try {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload) }
                    val ok = conn.responseCode in 200..299
                    if (ok) {
                        _status.value = if (isLoopback) {
                            BridgeConnectionStatus.CONNECTED_ADB
                        } else {
                            BridgeConnectionStatus.CONNECTED_LAN
                        }
                    }
                    ok
                } finally {
                    conn.disconnect()
                }
            }.getOrElse {
                _status.value = BridgeConnectionStatus.ERROR
                false
            }
        }

    override suspend fun readResource(uri: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val encoded = URLEncoder.encode(uri, Charsets.UTF_8.name())
            val conn = openConnection("$baseUrl/resource?uri=$encoded", "GET")
            try {
                if (conn.responseCode !in 200..299) return@runCatching null
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    override suspend fun submitWrite(request: McpWriteRequest): McpWriteResponse =
        withContext(Dispatchers.IO) {
            localEndpoint?.let { endpoint ->
                return@withContext endpoint.handleWriteRequest(request, pairingToken)
            }
            McpWriteResponse(
                accepted = false,
                currentRev = request.baseRev,
                diffJson = null,
                message = "No active local MCP endpoint bound",
            )
        }

    private fun openConnection(urlStr: String, method: String): HttpURLConnection {
        return (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            if (!pairingToken.isNullOrBlank()) {
                setRequestProperty(McpLiveEndpoint.TOKEN_HEADER, pairingToken)
            }
        }
    }

    private fun buildBundlePayloadJson(bundle: BundleExportResultDto): String {
        val sb = StringBuilder()
        sb.append('{')
        sb.append("\"bundleId\":\"").append(escapeJson(bundle.bundleId)).append("\",")
        sb.append("\"revision\":").append(bundle.revision).append(',')
        sb.append("\"files\":{")
        bundle.files.entries.sortedBy { it.key }.forEachIndexed { idx, (k, v) ->
            if (idx > 0) sb.append(',')
            sb.append('"').append(escapeJson(k)).append("\":\"").append(escapeJson(v)).append('"')
        }
        sb.append("}}")
        return sb.toString()
    }

    private fun escapeJson(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }
}
