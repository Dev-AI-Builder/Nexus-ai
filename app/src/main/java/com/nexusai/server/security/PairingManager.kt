package com.nexusai.server.security

import android.util.Base64
import com.nexusai.server.logging.ServiceLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom

data class PairingInviteTicket(
    val coordinatorId: String,
    val coordinatorName: String,
    val coordinatorPublicKey: String,
    val coordinatorFingerprint: String,
    val challengeNonce: String,
    val lanHost: String?,
    val lanPort: Int,
    val expiresAtMs: Long,
    val encodedInviteString: String,
    val quickPin: String = ""
)

data class DiscoveredHost(
    val hostName: String,
    val hostIp: String,
    val pairPort: Int
)

data class PendingPairingRequest(
    val companionId: String,
    val companionName: String,
    val companionPublicKey: String,
    val companionFingerprint: String,
    val shortAuthString: String,
    val companionHost: String?,
    val companionPort: Int,
    val receivedAtMs: Long
)

class PairingManager(
    private val identityManager: DeviceIdentityManager,
    private val registry: TrustedDeviceRegistry
) {
    private val secureRandom = SecureRandom()
    private val usedNonces = mutableSetOf<String>()
    private var activeTicket: PairingInviteTicket? = null
    @Volatile private var activeServerSocket: ServerSocket? = null

    fun createCoordinatorInvite(lanPort: Int = 8766): PairingInviteTicket {
        val identity = identityManager.getOrCreateIdentity()
        val nonceBytes = ByteArray(16).also { secureRandom.nextBytes(it) }
        val nonce = Base64.encodeToString(nonceBytes, Base64.NO_WRAP)
        val pin = String.format("%06d", secureRandom.nextInt(1_000_000))
        val expiresAt = System.currentTimeMillis() + INVITE_TTL_MS
        val wifiIp = detectLocalWifiIpv4()

        val json = JSONObject().apply {
            put("v", 1)
            put("type", "NEXUS_PAIR_INVITE")
            put("cid", identity.deviceId)
            put("cname", identity.deviceName)
            put("cpub", identity.publicKeyBase64)
            put("nonce", nonce)
            put("host", wifiIp ?: "")
            put("port", lanPort)
            put("exp", expiresAt)
        }
        val encoded = "NEXUS1:" + Base64.encodeToString(
            json.toString().toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP
        )

        val ticket = PairingInviteTicket(
            coordinatorId = identity.deviceId,
            coordinatorName = identity.deviceName,
            coordinatorPublicKey = identity.publicKeyBase64,
            coordinatorFingerprint = identity.fingerprintHex,
            challengeNonce = nonce,
            lanHost = wifiIp,
            lanPort = lanPort,
            expiresAtMs = expiresAt,
            encodedInviteString = encoded,
            quickPin = pin
        )
        activeTicket = ticket
        ServiceLogger.info("Created 3-minute pairing session (PIN ready).")
        return ticket
    }

    /**
     * Host side: opens TCP listener on 8767 and broadcasts UDP discovery beacon on 8768
     * so nearby companion phones auto-fill the host IP without typing.
     */
    suspend fun awaitLanQuickPair(
        ticket: PairingInviteTicket,
        pairPort: Int = QUICK_PAIR_PORT
    ): Result<PendingPairingRequest> = withContext(Dispatchers.IO) {
        stopQuickPairListener()
        coroutineScope {
            val beaconJob = launch(Dispatchers.IO) {
                val payload = JSONObject().apply {
                    put("type", "NEXUS_PAIR_BEACON")
                    put("name", ticket.coordinatorName)
                    put("ip", ticket.lanHost ?: "")
                    put("port", pairPort)
                }.toString().toByteArray(Charsets.UTF_8)

                try {
                    DatagramSocket().use { udp ->
                        udp.broadcast = true
                        val targets = detectBroadcastAddresses()
                        while (isActive && activeServerSocket != null && !activeServerSocket!!.isClosed) {
                            for (addr in targets) {
                                try {
                                    udp.send(DatagramPacket(payload, payload.size, addr, DISCOVERY_UDP_PORT))
                                } catch (_: Exception) {
                                }
                            }
                            delay(1_500)
                        }
                    }
                } catch (_: Exception) {
                }
            }

            try {
                val server = ServerSocket()
                server.reuseAddress = true
                server.bind(InetSocketAddress(pairPort))
                server.soTimeout = INVITE_TTL_MS.toInt()
                activeServerSocket = server

                val client: Socket = server.accept()
                client.use { sock ->
                    sock.soTimeout = 10_000
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                    val writer = PrintWriter(OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8), true)

                    val helloLine = reader.readLine()
                        ?: return@coroutineScope Result.failure(IllegalStateException("Empty handshake from companion."))
                    val hello = JSONObject(helloLine)
                    val receivedPin = hello.optString("pin", "").trim()
                    if (receivedPin != ticket.quickPin) {
                        writer.println(JSONObject().apply {
                            put("ok", false)
                            put("error", "Incorrect 6-digit pairing PIN.")
                        }.toString())
                        return@coroutineScope Result.failure(SecurityException("Companion entered wrong 6-digit PIN."))
                    }

                    writer.println(JSONObject().apply {
                        put("ok", true)
                        put("invite", ticket.encodedInviteString)
                    }.toString())

                    val respLine = reader.readLine()
                        ?: return@coroutineScope Result.failure(IllegalStateException("Companion disconnected before sending signature."))
                    val respObj = JSONObject(respLine)
                    val encodedResp = respObj.optString("response", "")
                    val verified = verifyCompanionResponse(encodedResp)
                    verified.fold(
                        onSuccess = { pending ->
                            val remoteIp = (sock.inetAddress as? Inet4Address)?.hostAddress
                            val enriched = pending.copy(companionHost = pending.companionHost ?: remoteIp)
                            writer.println(JSONObject().apply {
                                put("ok", true)
                                put("sas", enriched.shortAuthString)
                                put("hostName", ticket.coordinatorName)
                            }.toString())
                            Result.success(enriched)
                        },
                        onFailure = { err ->
                            writer.println(JSONObject().apply {
                                put("ok", false)
                                put("error", err.message ?: "Verification failed.")
                            }.toString())
                            Result.failure(err)
                        }
                    )
                }
            } catch (e: Exception) {
                Result.failure(IllegalStateException("Quick Pair stopped: ${e.message}"))
            } finally {
                beaconJob.cancel()
                stopQuickPairListener()
            }
        }
    }

    /**
     * Companion side: listens briefly on UDP 8768 for active NEXUS Quick Pair hosts on the same LAN.
     */
    suspend fun scanForQuickPairHosts(timeoutMs: Int = 3_000): List<DiscoveredHost> = withContext(Dispatchers.IO) {
        val found = linkedMapOf<String, DiscoveredHost>()
        val myIp = detectLocalWifiIpv4()
        try {
            DatagramSocket(null).use { sock ->
                sock.reuseAddress = true
                sock.bind(InetSocketAddress(DISCOVERY_UDP_PORT))
                sock.soTimeout = 600
                val buf = ByteArray(512)
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        sock.receive(pkt)
                        val senderIp = pkt.address?.hostAddress ?: continue
                        if (senderIp == myIp) continue
                        val obj = JSONObject(String(pkt.data, 0, pkt.length, Charsets.UTF_8))
                        if (obj.optString("type") == "NEXUS_PAIR_BEACON") {
                            val advertisedIp = obj.optString("ip", "").ifBlank { senderIp }
                            val name = obj.optString("name", "NEXUS Host").take(36)
                            val port = obj.optInt("port", QUICK_PAIR_PORT)
                            found[advertisedIp] = DiscoveredHost(name, advertisedIp, port)
                        }
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }
        found.values.toList()
    }

    /**
     * Companion side: connects directly to Host IP + 6-digit PIN and completes ECDSA handshake in one step.
     */
    suspend fun connectLanQuickPair(
        hostIp: String,
        pin: String,
        pairPort: Int = QUICK_PAIR_PORT
    ): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        val cleanHost = hostIp.trim()
        val cleanPin = pin.trim().replace(" ", "")
        if (cleanHost.isEmpty() || cleanPin.length != 6) {
            return@withContext Result.failure(IllegalArgumentException("Enter Host IP and 6-digit PIN."))
        }
        try {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(cleanHost, pairPort), 6_000)
                sock.soTimeout = 10_000
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                val writer = PrintWriter(OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8), true)

                writer.println(JSONObject().apply { put("pin", cleanPin) }.toString())
                val challengeLine = reader.readLine()
                    ?: return@withContext Result.failure(IllegalStateException("No response from host."))
                val challengeObj = JSONObject(challengeLine)
                if (!challengeObj.optBoolean("ok", false)) {
                    return@withContext Result.failure(SecurityException(challengeObj.optString("error", "PIN rejected.")))
                }

                val inviteStr = challengeObj.getString("invite")
                val signedRes = acceptInviteAsCompanion(inviteStr).getOrElse {
                    return@withContext Result.failure(it)
                }

                writer.println(JSONObject().apply { put("response", signedRes.first) }.toString())
                val ackLine = reader.readLine()
                    ?: return@withContext Result.failure(IllegalStateException("Host closed connection before confirming."))
                val ackObj = JSONObject(ackLine)
                if (!ackObj.optBoolean("ok", false)) {
                    return@withContext Result.failure(SecurityException(ackObj.optString("error", "Host rejected handshake.")))
                }

                val hostName = ackObj.optString("hostName", cleanHost)
                val sas = ackObj.optString("sas", signedRes.second)
                Result.success(hostName to sas)
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Could not reach $cleanHost:$pairPort (${e.message})"))
        }
    }

    fun stopQuickPairListener() {
        try {
            activeServerSocket?.close()
        } catch (_: Exception) {
        } finally {
            activeServerSocket = null
        }
    }

    fun acceptInviteAsCompanion(
        encodedInvite: String,
        companionPort: Int = 8766
    ): Result<Pair<String, String>> {
        return try {
            val rawB64 = encodedInvite.trim().removePrefix("NEXUS1:")
            val jsonStr = String(Base64.decode(rawB64, Base64.NO_WRAP), Charsets.UTF_8)
            val obj = JSONObject(jsonStr)
            if (obj.optString("type") != "NEXUS_PAIR_INVITE") {
                return Result.failure(IllegalArgumentException("Invalid pairing invite format."))
            }

            val exp = obj.getLong("exp")
            if (System.currentTimeMillis() > exp) {
                return Result.failure(IllegalStateException("Pairing invite has expired. Generate a new code."))
            }

            val coordPub = obj.getString("cpub")
            val coordFp = DeviceIdentityManager.computeFingerprintFromPublicKey(coordPub)
            val nonce = obj.getString("nonce")
            val compIdentity = identityManager.getOrCreateIdentity()
            val compHost = detectLocalWifiIpv4() ?: ""

            val sas = DeviceIdentityManager.computeShortAuthString(
                coordinatorFingerprint = coordFp,
                companionFingerprint = compIdentity.fingerprintHex,
                challengeNonce = nonce
            )

            val signedMaterial = "${compIdentity.deviceId}:$nonce:$coordFp".toByteArray(Charsets.UTF_8)
            val signature = identityManager.signPayload(signedMaterial)

            val responseJson = JSONObject().apply {
                put("v", 1)
                put("type", "NEXUS_PAIR_RESPONSE")
                put("did", compIdentity.deviceId)
                put("dname", compIdentity.deviceName)
                put("dpub", compIdentity.publicKeyBase64)
                put("nonce", nonce)
                put("host", compHost)
                put("port", companionPort)
                put("sig", signature)
            }
            val encodedResponse = "NEXUSRESP1:" + Base64.encodeToString(
                responseJson.toString().toByteArray(Charsets.UTF_8),
                Base64.NO_WRAP
            )
            Result.success(encodedResponse to sas)
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("Failed to parse pairing invite: ${e.message}"))
        }
    }

    fun verifyCompanionResponse(encodedResponse: String): Result<PendingPairingRequest> {
        val ticket = activeTicket
            ?: return Result.failure(IllegalStateException("No active pairing session. Start Quick Pair first."))

        if (System.currentTimeMillis() > ticket.expiresAtMs) {
            activeTicket = null
            return Result.failure(IllegalStateException("Pairing invite expired."))
        }

        return try {
            val rawB64 = encodedResponse.trim().removePrefix("NEXUSRESP1:")
            val jsonStr = String(Base64.decode(rawB64, Base64.NO_WRAP), Charsets.UTF_8)
            val obj = JSONObject(jsonStr)
            if (obj.optString("type") != "NEXUS_PAIR_RESPONSE") {
                return Result.failure(IllegalArgumentException("Invalid pairing response payload."))
            }

            val nonce = obj.getString("nonce")
            if (nonce != ticket.challengeNonce || usedNonces.contains(nonce)) {
                return Result.failure(SecurityException("Invalid or replayed pairing nonce."))
            }

            val compId = obj.getString("did")
            val compName = obj.getString("dname").take(48)
            val compPub = obj.getString("dpub")
            val signature = obj.getString("sig")
            val compHost = obj.optString("host", "").ifBlank { null }
            val compPort = obj.optInt("port", 8766)

            val signedMaterial = "$compId:$nonce:${ticket.coordinatorFingerprint}".toByteArray(Charsets.UTF_8)
            val validSig = DeviceIdentityManager.verifyRemoteSignature(compPub, signedMaterial, signature)
            if (!validSig) {
                ServiceLogger.warn("Rejected pairing response with invalid ECDSA signature from $compName")
                return Result.failure(SecurityException("Cryptographic signature verification failed."))
            }

            val compFp = DeviceIdentityManager.computeFingerprintFromPublicKey(compPub)
            val sas = DeviceIdentityManager.computeShortAuthString(
                coordinatorFingerprint = ticket.coordinatorFingerprint,
                companionFingerprint = compFp,
                challengeNonce = nonce
            )

            usedNonces.add(nonce)
            activeTicket = null

            Result.success(
                PendingPairingRequest(
                    companionId = compId,
                    companionName = compName,
                    companionPublicKey = compPub,
                    companionFingerprint = compFp,
                    shortAuthString = sas,
                    companionHost = compHost,
                    companionPort = compPort,
                    receivedAtMs = System.currentTimeMillis()
                )
            )
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("Malformed pairing response: ${e.message}"))
        }
    }

    fun approvePendingPairing(pending: PendingPairingRequest) {
        val now = System.currentTimeMillis()
        registry.registerApprovedDevice(
            TrustedDevice(
                deviceId = pending.companionId,
                deviceName = pending.companionName,
                role = DeviceRole.COMPANION,
                publicKeyBase64 = pending.companionPublicKey,
                fingerprintHex = pending.companionFingerprint,
                pairedAtMs = now,
                lastSeenMs = now,
                lastKnownHost = pending.companionHost,
                lastKnownPort = pending.companionPort,
                isRevoked = false,
                permissions = DevicePermissions()
            )
        )
        ServiceLogger.info("Owner approved paired device '${pending.companionName}' (all permissions OFF by default).")
    }

    fun detectLocalWifiIpv4(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                val name = intf.name.lowercase()
                if (!name.startsWith("wlan") && !name.startsWith("ap")) continue
                for (addr in intf.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        return addr.hostAddress
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun detectBroadcastAddresses(): List<InetAddress> {
        val list = mutableListOf<InetAddress>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            if (interfaces != null) {
                for (intf in interfaces) {
                    if (!intf.isUp || intf.isLoopback) continue
                    for (ifAddr in intf.interfaceAddresses) {
                        if (ifAddr.address is Inet4Address && ifAddr.broadcast != null) {
                            list.add(ifAddr.broadcast)
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        if (list.isEmpty()) {
            try {
                list.add(InetAddress.getByName("255.255.255.255"))
            } catch (_: Exception) {
            }
        }
        return list
    }

    companion object {
        private const val INVITE_TTL_MS = 3L * 60L * 1000L
        const val QUICK_PAIR_PORT = 8767
        const val DISCOVERY_UDP_PORT = 8768
    }
}
