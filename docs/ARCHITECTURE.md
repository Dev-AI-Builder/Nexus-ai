# NEXUS AI — System Architecture

## Module Map (`com.nexusai.server`)
1. **NEXUS Core (`core/NexusCoreContainer.kt`, `NexusApplication.kt`):** Single authoritative lifecycle owner for identity, trust registry, policies, and database.
2. **Coordinator Server (`service/CoordinatorService.kt`, `network/HealthServer.kt`):** User-initiated foreground `dataSync` service binding strictly to `127.0.0.1:8765` (`GET /health`).
3. **Local AI Engine & Model Manager (`ai/`, `model/`, `cpp/`):** Native `llama.cpp` compiled for `arm64-v8a` via Android NDK + CMake with `mmap()`, pre-flight RAM ceilings, single-model residency, and atomic token cancellation.
4. **Local Conversation Memory (`storage/NexusDatabase.kt`):** Native Android SQLite + `FTS5` virtual table for instant offline keyword search.
5. **Security & Pairing Centre (`security/`):** Hardware-backed ECDSA P-256 identity keys in `AndroidKeyStore`, 3-minute single-use pairing invites, 6-digit Short Authentication String (SAS) out-of-band verification, and per-device default-OFF permissions.
6. **Voluntary Resource Sharing (`resources/`):** Opt-in compute leasing bounded by CPU thread caps, RAM caps, battery percentage floors, charging requirements, and Android `PowerManager` thermal status checks.
7. **Distributed Single-Model Inference (`distributed/` — EXPERIMENTAL):** Contiguous transformer layer-stage pipeline planner, SHA-256 model/tokenizer matching, CRC32-verified activation tensor framing, and automatic fallback to local inference.
8. **NEXUS Device Hub (`devicehub/`):** Anti-replay signed command validator, explicit owner approval queue for sensitive actions, and standard Android Intent/Settings execution.
9. **Network Manager (`network/`):** Selectable Wi-Fi Only (default), Wi-Fi + Mobile Data (with byte caps), Mobile Data Only, and Disconnected modes, plus bounded exponential-backoff retries.
10. **Encrypted Backup & Restore (`backup/EncryptedBackupManager.kt`):** Password-derived PBKDF2-HMAC-SHA256 + AES-256-GCM local export/import excluding Android Keystore private keys.
