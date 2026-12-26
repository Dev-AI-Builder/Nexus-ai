package com.nexusai.server

import com.nexusai.server.network.HealthServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class HealthServerTest {

    private var server: HealthServer? = null

    @After
    fun tearDown() {
        server?.stop()
    }

    @Test
    fun `health endpoint returns 200 OK JSON on loopback`() {
        val port = 18765
        val s = HealthServer(host = "127.0.0.1", port = port, appVersion = "0.1.0")
        server = s
        assertTrue(s.start())

        val conn = URL("http://127.0.0.1:$port/health").openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        assertEquals(200, conn.responseCode)
        val body = conn.inputStream.bufferedReader().readText()
        assertTrue(body.contains("\"status\":\"ok\""))
        assertTrue(body.contains("\"version\":\"0.1.0\""))
        conn.disconnect()

        s.stop()
        assertFalse(s.isRunning)
    }

    @Test
    fun `non-loopback bind address is rejected`() {
        val s = HealthServer(host = "0.0.0.0", port = 18766, appVersion = "0.1.0")
        server = s
        assertFalse(s.start())
    }

    @Test
    fun `unknown route returns 404 and POST returns 405`() {
        val port = 18767
        val s = HealthServer(host = "127.0.0.1", port = port, appVersion = "0.1.0")
        server = s
        assertTrue(s.start())

        val notFoundConn = URL("http://127.0.0.1:$port/unknown").openConnection() as HttpURLConnection
        assertEquals(404, notFoundConn.responseCode)
        notFoundConn.disconnect()

        val postConn = URL("http://127.0.0.1:$port/health").openConnection() as HttpURLConnection
        postConn.requestMethod = "POST"
        assertEquals(405, postConn.responseCode)
        postConn.disconnect()
    }
}
