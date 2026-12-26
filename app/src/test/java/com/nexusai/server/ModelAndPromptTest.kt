package com.nexusai.server

import com.nexusai.server.ai.ChatTurn
import com.nexusai.server.ai.LocalAiEngine
import com.nexusai.server.model.ModelValidator
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream

class ModelAndPromptTest {

    @Test
    fun `rejects file without GGUF magic header`() {
        val tempFile = File.createTempFile("fake_model", ".gguf")
        tempFile.deleteOnExit()
        FileOutputStream(tempFile).use { out ->
            out.write(ByteArray(12 * 1024 * 1024) { 0x41 })
        }

        val result = ModelValidator.validateGgufFile(tempFile, availableRamMb = 2000L)
        assertFalse(result.isValid)
        assertTrue(result.reason.contains("GGUF header"))
    }

    @Test
    fun `blocks model exceeding safe RAM ceiling on 4GB device`() {
        val tempFile = File.createTempFile("huge_model", ".gguf")
        tempFile.deleteOnExit()
        FileOutputStream(tempFile).use { out ->
            out.write(byteArrayOf(0x47, 0x47, 0x55, 0x46)) // Valid GGUF magic
            out.write(ByteArray(12 * 1024 * 1024) { 0x00 })
        }

        // Simulate low free RAM (150 MB free) -> 12 MB + 220 MB = 232 MB > 80% of 150 MB
        val result = ModelValidator.validateGgufFile(tempFile, availableRamMb = 150L)
        assertFalse(result.isValid)
        assertTrue(result.reason.contains("Insufficient free RAM"))
    }

    @Test
    fun `builds valid ChatML prompt keeping recent context bounded`() {
        val turns = listOf(
            ChatTurn("user", "Hello NEXUS"),
            ChatTurn("assistant", "Hi there!"),
            ChatTurn("user", "Summarize offline mode.")
        )
        val prompt = LocalAiEngine.buildChatMlPrompt(turns)
        assertTrue(prompt.contains("<|im_start|>system"))
        assertTrue(prompt.contains("<|im_start|>user\nSummarize offline mode.<|im_end|>"))
        assertTrue(prompt.endsWith("<|im_start|>assistant\n"))
    }
}
