package com.nexusai.server.security

import android.graphics.Bitmap
import android.graphics.Color
import java.security.MessageDigest

/**
 * Lightweight deterministic visual matrix renderer for pairing tickets (zero external QR library bloat).
 * Used alongside the copyable NEXUS1 invite token and 6-digit Short Authentication String (SAS).
 */
object PairingCodeRenderer {
    fun renderVisualIdentityMatrix(payload: String, sizePx: Int = 240): Bitmap {
        val grid = 24
        val hash = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val cell = sizePx / grid

        for (y in 0 until grid) {
            for (x in 0 until grid) {
                val isFinder = (x < 4 && y < 4) || (x >= grid - 4 && y < 4) || (x < 4 && y >= grid - 4)
                val bitIndex = (y * grid + x) % (hash.size * 8)
                val byteVal = hash[bitIndex / 8].toInt() and 0xFF
                val bitOn = ((byteVal shr (bitIndex % 8)) and 1) == 1
                val fill = if (isFinder || bitOn) Color.parseColor("#38BDF8") else Color.parseColor("#0F172A")

                for (py in (y * cell) until ((y + 1) * cell).coerceAtMost(sizePx)) {
                    for (px in (x * cell) until ((x + 1) * cell).coerceAtMost(sizePx)) {
                        bmp.setPixel(px, py, fill)
                    }
                }
            }
        }
        return bmp
    }
}
