package com.nexusai.server.network

import com.nexusai.server.config.ServerConfig
import com.nexusai.server.logging.ServiceLogger
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class HealthServer(
    private val host: String = ServerConfig.LOOPBACK_HOST,
    private val port: Int = ServerConfig.DEFAULT_PORT,
    private val appVersion: String = "0.1.0",
    private val onError: (String) -> Unit = {}
) {
    private val running = AtomicBoolean(false)
    @Volatile
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var workerPool: ExecutorService? = null
    @Volatile
    private var startTimeMs: Long = 0L

    val isRunning: Boolean
        get() = running.get()

    @Synchronized
    fun start(): Boolean {
        if (running.get()) {
            ServiceLogger.warn("HealthServer already running on $host:$port")
            return true
        }

        return try {
            val bindAddress = InetAddress.getByName(host)
            require(bindAddress.isLoopbackAddress) {
                "Security violation: HealthServer must only bind to a loopback address."
            }

            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(bindAddress, port), 16)
            serverSocket = socket
            startTimeMs = System.currentTimeMillis()
            running.set(true)

            workerPool = Executors.newFixedThreadPool(2) { runnable ->
                Thread(runnable, "NexusHealthWorker").apply { isDaemon = true }
            }

            acceptThread = Thread({ acceptLoop(socket) }, "NexusHealthAccept").apply {
                isDaemon = true
                start()
            }

            ServiceLogger.info("Health endpoint listening on http://$host:$port/health")
            true
        } catch (e: Exception) {
            running.set(false)
            closeSocketQuietly(serverSocket)
            serverSocket = null
            val msg = "Failed to bind $host:$port - ${e.message ?: "Unknown error"}"
            ServiceLogger.error(msg)
            onError(msg)
            false
        }
    }

    @Synchronized
    fun stop() {
        if (!running.getAndSet(false)) {
            return
        }
        closeSocketQuietly(serverSocket)
        serverSocket = null
        workerPool?.shutdownNow()
        workerPool = null
        acceptThread?.interrupt()
        acceptThread = null
        ServiceLogger.info("Health endpoint stopped and socket closed.")
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running.get() && !socket.isClosed) {
            try {
                val client = socket.accept()
                val pool = workerPool
                if (pool != null && !pool.isShutdown) {
                    pool.execute { handleClient(client) }
                } else {
                    closeSocketQuietly(client)
                }
            } catch (_: SocketException) {
                // Expected when serverSocket is closed during stop()
                break
            } catch (e: Exception) {
                if (running.get()) {
                    ServiceLogger.warn("Accept warning: ${e.message}")
                }
            }
        }
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            try {
                socket.soTimeout = ServerConfig.SOCKET_TIMEOUT_MS
                val input = BufferedInputStream(socket.getInputStream())
                val requestLine = readBoundedLine(input, ServerConfig.MAX_REQUEST_LINE_BYTES)

                if (requestLine.isNullOrBlank()) {
                    writeHttpResponse(
                        socket.getOutputStream(),
                        400,
                        "Bad Request",
                        """{"status":"error","message":"Empty or malformed request"}"""
                    )
                    return
                }

                // Drain headers up to safe limit to avoid lingering connection resets
                var headerCount = 0
                while (headerCount < ServerConfig.MAX_HEADER_LINES) {
                    val line = readBoundedLine(input, ServerConfig.MAX_REQUEST_LINE_BYTES) ?: break
                    if (line.isEmpty()) break
                    headerCount++
                }

                val parts = requestLine.split(" ")
                if (parts.size < 2) {
                    writeHttpResponse(
                        socket.getOutputStream(),
                        400,
                        "Bad Request",
                        """{"status":"error","message":"Invalid HTTP request line"}"""
                    )
                    return
                }

                val method = parts[0].uppercase()
                val path = parts[1].substringBefore("?")

                when {
                    method != "GET" -> {
                        writeHttpResponse(
                            socket.getOutputStream(),
                            405,
                            "Method Not Allowed",
                            """{"status":"error","message":"Only GET is supported"}"""
                        )
                    }
                    path != "/health" -> {
                        writeHttpResponse(
                            socket.getOutputStream(),
                            404,
                            "Not Found",
                            """{"status":"error","message":"Endpoint not found"}"""
                        )
                    }
                    else -> {
                        val uptimeSec = ((System.currentTimeMillis() - startTimeMs) / 1000L).coerceAtLeast(0L)
                        val body = """{"status":"ok","service":"NEXUS AI Coordinator","version":"$appVersion","bind":"$host","uptime_seconds":$uptimeSec}"""
                        writeHttpResponse(socket.getOutputStream(), 200, "OK", body)
                    }
                }
            } catch (_: SocketTimeoutException) {
                ServiceLogger.warn("Client connection timed out on loopback.")
            } catch (_: Exception) {
                // Ignore broken client pipes safely
            }
        }
    }

    private fun readBoundedLine(input: BufferedInputStream, maxBytes: Int): String? {
        val buffer = ByteArray(maxBytes)
        var index = 0
        while (index < maxBytes) {
            val byteRead = input.read()
            if (byteRead == -1) {
                return if (index == 0) null else String(buffer, 0, index, StandardCharsets.US_ASCII).trimEnd('\r')
            }
            if (byteRead == '\n'.code) {
                return String(buffer, 0, index, StandardCharsets.US_ASCII).trimEnd('\r')
            }
            buffer[index++] = byteRead.toByte()
        }
        return null // Line exceeded maxBytes
    }

    private fun writeHttpResponse(
        output: OutputStream,
        statusCode: Int,
        statusText: String,
        jsonBody: String
    ) {
        val bodyBytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $statusCode $statusText\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Connection: close\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.US_ASCII))
        output.write(bodyBytes)
        output.flush()
    }

    private fun closeSocketQuietly(closeable: AutoCloseable?) {
        try {
            closeable?.close()
        } catch (_: Exception) {
        }
    }
}
