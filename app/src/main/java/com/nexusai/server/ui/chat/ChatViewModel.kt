package com.nexusai.server.ui.chat

import android.app.Application
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nexusai.server.NexusApplication
import com.nexusai.server.ai.AiEngineState
import com.nexusai.server.model.InstalledModel
import com.nexusai.server.storage.ConversationSummary
import com.nexusai.server.storage.StoredMessage
import com.nexusai.server.sync.AiPersona
import com.nexusai.server.sync.DeviceAppRole
import com.nexusai.server.sync.SharedSyncState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ChatUiState(
    val conversations: List<ConversationSummary> = emptyList(),
    val activeConversationId: Long? = null,
    val messages: List<StoredMessage> = emptyList(),
    val streamingReply: String = "",
    val isGenerating: Boolean = false,
    val isCompanionConnected: Boolean = false,
    val isCompanionRole: Boolean = false,
    val searchQuery: String = "",
    val searchResults: List<StoredMessage> = emptyList(),
    val attachedFileName: String? = null,
    val attachedFileContent: String? = null,
    val statusBanner: String? = null
)

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val core = (application as NexusApplication).core
    private val db = core.database
    val modelManager = core.modelManager
    val aiEngine = core.aiEngine
    val syncEngine = core.syncEngine

    val engineState: StateFlow<AiEngineState> = aiEngine.state
    val syncState: StateFlow<SharedSyncState> = syncEngine.state
    val installedModels: StateFlow<List<InstalledModel>> = modelManager.installedModels

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    init {
        modelManager.refreshModels()
        loadInitialConversation()

        viewModelScope.launch {
            syncEngine.state.collectLatest { sync ->
                val isComp = sync.role == DeviceAppRole.COMPANION_DEVICE
                if (isComp) {
                    _uiState.update {
                        it.copy(
                            isCompanionRole = true,
                            isCompanionConnected = sync.isPeerConnected,
                            conversations = sync.syncedConversations,
                            activeConversationId = sync.syncedActiveConvId,
                            messages = sync.syncedMessages,
                            streamingReply = sync.syncedStreamingReply,
                            isGenerating = sync.syncedIsGenerating,
                            statusBanner = if (!sync.isPeerConnected) {
                                "Waiting for Main Device over Wi-Fi... Pair in Link & Node tab."
                            } else null
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isCompanionRole = false,
                            isCompanionConnected = sync.isPeerConnected,
                            conversations = sync.syncedConversations.ifEmpty { it.conversations },
                            activeConversationId = sync.syncedActiveConvId ?: it.activeConversationId,
                            messages = if (sync.syncedMessages.isNotEmpty() || sync.syncedIsGenerating) sync.syncedMessages else it.messages,
                            streamingReply = sync.syncedStreamingReply,
                            isGenerating = sync.syncedIsGenerating
                        )
                    }
                }
            }
        }
    }

    private fun loadInitialConversation() {
        viewModelScope.launch(Dispatchers.IO) {
            val convs = db.listConversations()
            val activeId = convs.firstOrNull()?.id ?: db.createConversation("New Chat")
            _uiState.update {
                it.copy(
                    conversations = db.listConversations(),
                    activeConversationId = activeId,
                    messages = db.getMessages(activeId)
                )
            }
        }
    }

    fun startNewConversation() {
        if (_uiState.value.isGenerating) return
        viewModelScope.launch(Dispatchers.IO) {
            if (syncEngine.state.value.role == DeviceAppRole.COMPANION_DEVICE) {
                syncEngine.sendCompanionAction("NEW_CHAT")
                return@launch
            }
            val newId = db.createConversation("New Chat")
            _uiState.update {
                it.copy(
                    conversations = db.listConversations(),
                    activeConversationId = newId,
                    messages = emptyList(),
                    streamingReply = "",
                    statusBanner = null
                )
            }
        }
    }

    fun selectConversation(conversationId: Long) {
        if (_uiState.value.isGenerating) return
        viewModelScope.launch(Dispatchers.IO) {
            if (syncEngine.state.value.role == DeviceAppRole.COMPANION_DEVICE) {
                syncEngine.sendCompanionAction("SELECT_CHAT", convId = conversationId)
                return@launch
            }
            _uiState.update {
                it.copy(
                    activeConversationId = conversationId,
                    messages = db.getMessages(conversationId),
                    streamingReply = "",
                    statusBanner = null
                )
            }
        }
    }

    fun clearAllHistory() {
        if (_uiState.value.isGenerating) return
        viewModelScope.launch(Dispatchers.IO) {
            db.clearAllHistory()
            val freshId = db.createConversation("New Chat")
            _uiState.update {
                it.copy(
                    conversations = db.listConversations(),
                    activeConversationId = freshId,
                    messages = emptyList(),
                    searchResults = emptyList(),
                    statusBanner = "Shared conversation history cleared."
                )
            }
        }
    }

    fun searchHistory(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        viewModelScope.launch(Dispatchers.IO) {
            val matches = if (query.isBlank()) emptyList() else db.searchMessages(query)
            _uiState.update { it.copy(searchResults = matches) }
        }
    }

    fun buildMarkdownExport(): String {
        val st = _uiState.value
        val sync = syncEngine.state.value
        return buildString {
            appendLine("# NEXUS AI Shared Cluster Conversation")
            appendLine("- Model: ${sync.activeModelName}")
            appendLine("- Persona: ${sync.activePersona.label}")
            appendLine("- Exported: ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())}")
            appendLine()
            st.messages.forEach { m ->
                appendLine("### ${if (m.role == "user") "User" else "NEXUS AI"}")
                appendLine(m.content)
                appendLine()
            }
        }
    }

    fun exportCurrentChatToDownloads(): String {
        return try {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!dir.exists()) dir.mkdirs()
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val outFile = File(dir, "nexus_chat_$stamp.md")
            outFile.writeText(buildMarkdownExport())
            val msg = "Saved to Downloads/${outFile.name}"
            _uiState.update { it.copy(statusBanner = msg) }
            msg
        } catch (e: Exception) {
            val msg = "Export error: ${e.message}"
            _uiState.update { it.copy(statusBanner = msg) }
            msg
        }
    }


    fun attachContextDocument(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val app = getApplication<Application>()
                val displayName = app.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
                } ?: uri.lastPathSegment ?: "attached_context.txt"

                val rawText = app.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                    val buf = CharArray(8192)
                    val read = reader.read(buf)
                    if (read > 0) String(buf, 0, read) else ""
                }.orEmpty().trim()

                if (rawText.isEmpty()) {
                    _uiState.update { it.copy(statusBanner = "Attached file is empty or binary.") }
                } else {
                    _uiState.update {
                        it.copy(
                            attachedFileName = displayName,
                            attachedFileContent = rawText,
                            statusBanner = "Attached $displayName (${rawText.length} chars) to next prompt."
                        )
                    }
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(statusBanner = "Failed to read file: ${e.message}") }
            }
        }
    }

    fun clearStatusBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    fun clearAttachedDocument() {
        _uiState.update { it.copy(attachedFileName = null, attachedFileContent = null) }
    }

    fun sendPrompt(userText: String) {
        val trimmed = userText.trim()
        val docName = _uiState.value.attachedFileName
        val docBody = _uiState.value.attachedFileContent
        if ((trimmed.isEmpty() && docBody.isNullOrEmpty()) || _uiState.value.isGenerating) return

        val finalPrompt = if (!docBody.isNullOrEmpty()) {
            _uiState.update { it.copy(attachedFileName = null, attachedFileContent = null) }
            buildString {
                appendLine("[ATTACHED FILE: ${docName ?: "document"}]")
                appendLine(docBody)
                appendLine("[END FILE]")
                append(trimmed.ifEmpty { "Analyze and summarize this file." })
            }
        } else {
            trimmed
        }

        // Handle built-in slash commands locally before inference
        if (trimmed.startsWith("/")) {
            handleSlashCommand(trimmed)
            return
        }

        // Auto-detect "Remember ..." phrases and pin to Shared Memory Vault
        if (trimmed.startsWith("remember ", ignoreCase = true) || trimmed.startsWith("remember that ", ignoreCase = true)) {
            val fact = trimmed.removePrefix("Remember that ").removePrefix("remember that ")
                .removePrefix("Remember ").removePrefix("remember ").trim()
            if (fact.isNotEmpty()) {
                syncEngine.addPinnedMemory(fact)
                if (syncEngine.state.value.role == DeviceAppRole.COMPANION_DEVICE) {
                    viewModelScope.launch(Dispatchers.IO) {
                        syncEngine.sendCompanionAction("SYNC", memoryNote = fact)
                    }
                }
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            if (syncEngine.state.value.role == DeviceAppRole.COMPANION_DEVICE) {
                _uiState.update { it.copy(isGenerating = true, statusBanner = null) }
                val sent = syncEngine.sendCompanionAction("SEND_PROMPT", prompt = finalPrompt)
                if (!sent) {
                    _uiState.update {
                        it.copy(
                            isGenerating = false,
                            statusBanner = "Could not reach Main Device over Wi-Fi. Check Link & Node."
                        )
                    }
                }
                return@launch
            }

            syncEngine.runUnifiedGenerationOnMain(finalPrompt)
        }
    }

    private fun handleSlashCommand(cmdLine: String) {
        val parts = cmdLine.split(" ", limit = 2)
        val cmd = parts[0].lowercase(Locale.US)
        val arg = parts.getOrNull(1)?.trim().orEmpty()

        when (cmd) {
            "/remember" -> {
                if (arg.isNotEmpty()) {
                    syncEngine.addPinnedMemory(arg)
                    if (syncEngine.state.value.role == DeviceAppRole.COMPANION_DEVICE) {
                        viewModelScope.launch(Dispatchers.IO) {
                            syncEngine.sendCompanionAction("SYNC", memoryNote = arg)
                        }
                    }
                    _uiState.update { it.copy(statusBanner = "Pinned to Shared Memory Vault: \"$arg\"") }
                }
            }
            "/forget" -> {
                val idx = arg.toIntOrNull()?.minus(1) ?: 0
                syncEngine.removePinnedMemory(idx)
                _uiState.update { it.copy(statusBanner = "Removed memory #${idx + 1}") }
            }
            "/memories" -> {
                val list = syncEngine.state.value.pinnedMemories
                val msg = if (list.isEmpty()) "No pinned memories yet." else list.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString(" | ")
                _uiState.update { it.copy(statusBanner = msg) }
            }
            "/clear" -> clearAllHistory()
            "/export" -> exportCurrentChatToDownloads()
            "/rebalance" -> {
                syncEngine.forceRebalanceLayers()
                _uiState.update { it.copy(statusBanner = "Rebalanced GGUF layers across active Wi-Fi nodes.") }
            }
            "/ping", "/stats" -> {
                viewModelScope.launch(Dispatchers.IO) {
                    val res = syncEngine.runClusterBenchmark()
                    _uiState.update { it.copy(statusBanner = res) }
                }
            }
            "/persona" -> {
                val match = AiPersona.entries.firstOrNull {
                    it.label.contains(arg, ignoreCase = true) || it.name.contains(arg, ignoreCase = true)
                }
                if (match != null) {
                    syncEngine.setPersona(match)
                    _uiState.update { it.copy(statusBanner = "Switched AI Persona to ${match.label}") }
                } else {
                    _uiState.update { it.copy(statusBanner = "Personas: ${AiPersona.entries.joinToString { p -> p.label }}") }
                }
            }
            "/summarize" -> sendPrompt("Summarize our conversation above into 5 concise bullet points.")
            "/bullet" -> sendPrompt("Convert your previous answer into clear, actionable bullet points.")
            "/explain" -> sendPrompt("Explain your previous answer simply with an everyday example.")
            "/fix" -> sendPrompt("Review the code above, identify any bugs or edge cases, and provide the corrected version.")
            "/test" -> sendPrompt("Write unit tests covering normal and edge cases for the code above.")
            "/help" -> {
                _uiState.update {
                    it.copy(
                        statusBanner = "Commands: /remember, /forget, /memories, /persona, /rebalance, /ping, /export, /summarize, /bullet, /explain, /fix, /test, /clear"
                    )
                }
            }
            else -> _uiState.update { it.copy(statusBanner = "Unknown command $cmd. Type /help for 14 slash commands.") }
        }
    }

    fun regenerateLastPrompt() {
        val lastUser = _uiState.value.messages.lastOrNull { it.role == "user" }?.content ?: return
        val clean = lastUser.replace(Regex("^\\[.*?]\\s*"), "")
        sendPrompt(clean)
    }

    fun stopGeneration() {
        if (syncEngine.state.value.role == DeviceAppRole.COMPANION_DEVICE) {
            viewModelScope.launch(Dispatchers.IO) {
                syncEngine.sendCompanionAction("STOP_GEN")
            }
        }
        aiEngine.cancelGeneration()
    }

    fun importModel(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(statusBanner = "Copying GGUF model to NEXUS storage...") }
            val res = modelManager.importModelFromUri(uri)
            res.fold(
                onSuccess = { imported ->
                    _uiState.update { it.copy(statusBanner = "Imported ${imported.fileName} (${imported.sizeMb} MB)") }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(statusBanner = "Import failed: ${err.message}") }
                }
            )
        }
    }

    fun loadModel(model: InstalledModel) {
        viewModelScope.launch {
            val res = aiEngine.loadModel(model)
            res.onSuccess {
                val mode = com.nexusai.server.ai.LlamaNativeBridge.lastPlacementCase.label
                _uiState.update { it.copy(statusBanner = "Ready: ${model.fileName} ($mode)") }
            }.onFailure { err ->
                _uiState.update { it.copy(statusBanner = err.message) }
            }
        }
    }

    fun unloadModel() {
        viewModelScope.launch { aiEngine.unloadModel() }
    }

    fun deleteModel(model: InstalledModel) {
        viewModelScope.launch {
            if (engineState.value.loadedModelPath == model.absolutePath) {
                aiEngine.unloadModel()
            }
            modelManager.deleteModel(model)
        }
    }

    override fun onCleared() {
        aiEngine.cancelGeneration()
        super.onCleared()
    }
}
