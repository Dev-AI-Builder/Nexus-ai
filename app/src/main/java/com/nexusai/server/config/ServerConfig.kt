package com.nexusai.server.config

object ServerConfig {
    // Strictly bound to loopback only; never 0.0.0.0 or LAN interfaces in Server 0.1
    const val LOOPBACK_HOST = "127.0.0.1"
    const val DEFAULT_PORT = 8765
    const val SOCKET_TIMEOUT_MS = 3000
    const val MAX_REQUEST_LINE_BYTES = 1024
    const val MAX_HEADER_LINES = 24
    const val MAX_LOG_ENTRIES = 100
}
