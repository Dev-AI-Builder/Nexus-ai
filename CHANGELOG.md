# Changelog

All notable changes to NEXUS AI are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.0.0] — 2026-12-26

### Added
- **Verified 14B Distributed Inference:** Achieved **1.1 tok/s** running a 14B quantized GGUF model across a mixed **4 GB + 12 GB** pool (Moto G37 Power + Moto G64).
- **Native `ggml-rpc` Engine:** Direct `ggml_backend_reg_dev_get` RPC device binding, non-blocking TCP pre-flight probes, distributed `Q8_0` KV-cache (`offload_kqv = true`), big-core CPU affinity pinning, and universal `arm64-v8a` (`-march=armv8-a`) compatibility.
- **Zero-Config Wi-Fi Linking & Security:** UDP LAN discovery, Desk Code sync, 6-digit Quick Pair PIN with `AndroidKeyStore` ECDSA P-256 identity keys, 6-digit SAS verification, and default-OFF permissions.
- **Workstation Chat Console:** Streaming token/sec telemetry, multi-conversation SQLite + FTS history switcher, document attachment, 14 slash commands (`/help`), and Markdown export.
- **Shared Memory & Encrypted Backups:** Pinned facts synced across devices plus `PBKDF2-HMAC-SHA256` + `AES-256-GCM` local backup export/import.
- **UI & UX Polish:** Docked zero-overlap `RIG 1/2` / `RIG 2/2` HUD toggle in `TopAppBar`, `adjustResize` keyboard handling, live Case 1/2/3 model placement badges, and one-tap Wi-Fi host auto-discovery.

### Fixed
- **Memory & Stability:** Eliminated redundant 64 MB JVM shard buffers on Phone 2, unified `NexusCoreContainer` singletons across ViewModels, and added `nativeGetLastError()` diagnostics.
