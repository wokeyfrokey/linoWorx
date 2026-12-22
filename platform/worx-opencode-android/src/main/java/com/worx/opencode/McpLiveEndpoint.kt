package com.worx.opencode

import com.worx.contracts.McpWriteRequest
import com.worx.contracts.McpWriteResponse
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight local MCP endpoint validating `baseRev` on incoming writes and optional
 * `X-Worx-Token` pairing header for LAN sessions.
 */
class McpLiveEndpoint(
    private val port: Int = DEFAULT_PORT,
    private val pairingToken: String? = null,
    private val currentRevisionProvider: () -> Long,
    private val conflictDiffProvider: () -> String,
    private val onWriteAccepted: (McpWriteRequest) -> McpWriteResponse,
    private val resourceReader: (String) -> String? = { null },
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    val isRunning: Boolean get() = running.get()

    fun validateToken(headerValue: String?): Boolean {
        val expected = pairingToken?.takeIf { it.isNotBlank() } ?: return true
        return headerValue == expected
    }

    fun handleWriteRequest(
        request: McpWriteRequest,
        tokenHeader: String? = null,
    ): McpWriteResponse {
        if (!validateToken(tokenHeader)) {
            return McpWriteResponse(
                accepted = false,
                currentRev = currentRevisionProvider(),
                diffJson = null,
                message = "Unauthorized: missing or invalid $TOKEN_HEADER",
            )
        }
        val currentRev = currentRevisionProvider()
        if (request.baseRev != currentRev) {
            val freshDiff = conflictDiffProvider()
            return McpWriteResponse(
                accepted = false,
                currentRev = currentRev,
                diffJson = freshDiff,
                message = "Revision conflict: expected base_rev=${request.baseRev}, current=$currentRev",
            )
        }
        return onWriteAccepted(request)
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val socket = ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"))
        serverSocket = socket
        acceptThread = Thread({
            while (running.get()) {
                try {
                    val client = socket.accept()
                    handleClient(client)
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }, "worx-mcp-loopback").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 3000
            val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            val token = headers[TOKEN_HEADER.lowercase()]
            val writer = OutputStreamWriter(client.getOutputStream(), Charsets.UTF_8)
            if (!validateToken(token)) {
                writeHttpJson(writer, 401, "Unauthorized", """{"error":"invalid_token"}""")
                return
            }

            val parts = requestLine.split(' ')
            val method = parts.getOrNull(0) ?: ""
            val path = parts.getOrNull(1) ?: "/"

            when {
                method == "GET" && path == "/health" -> {
                    val rev = currentRevisionProvider()
                    writeHttpJson(writer, 200, "OK", """{"status":"ok","revision":$rev}""")
                }
                method == "GET" && path.startsWith("/resource") -> {
                    val uri = path.substringAfter("uri=", "")
                    val body = resourceReader(uri)
                    if (body != null) {
                        writeHttpJson(writer, 200, "OK", body)
                    } else {
                        writeHttpJson(writer, 404, "Not Found", """{"error":"not_found"}""")
                    }
                }
                else -> {
                    writeHttpJson(writer, 404, "Not Found", """{"error":"unknown_route"}""")
                }
            }
        }
    }

    private fun writeHttpJson(
        writer: OutputStreamWriter,
        code: Int,
        reason: String,
        body: String,
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        writer.write("HTTP/1.1 $code $reason\r\n")
        writer.write("Content-Type: application/json; charset=utf-8\r\n")
        writer.write("Content-Length: ${bytes.size}\r\n")
        writer.write("Connection: close\r\n\r\n")
        writer.write(body)
        writer.flush()
    }

    companion object {
        const val DEFAULT_PORT = 8765
        const val DEFAULT_ADB_URL = "http://127.0.0.1:$DEFAULT_PORT"
        const val TOKEN_HEADER = "X-Worx-Token"
    }
}
