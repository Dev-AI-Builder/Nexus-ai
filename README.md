<div align="center">

# NEXUS AI

**Distributed Offline LLM Inference Engine for Android**

[![Android](https://img.shields.io/badge/Android-11%2B%20(API%2030%2B)-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://developer.android.com)
[![ABI](https://img.shields.io/badge/ABI-arm64--v8a-007ACC?style=for-the-badge)](https://developer.android.com/ndk/guides/abis)
[![Engine](https://img.shields.io/badge/Backend-llama.cpp%20%2B%20ggml--rpc-FF6F00?style=for-the-badge)](https://github.com/ggml-org/llama.cpp)
[![License](https://img.shields.io/badge/Privacy-100%25%20Offline%20%26%20Local-00E5A8?style=for-the-badge)](#security--privacy)

*Pool RAM and CPU across two everyday Android smartphones over Wi-Fi to run large quantized GGUF models—completely offline, with zero cloud APIs and zero root required.*

</div>

---

## Real-World Verified Benchmark

NEXUS AI automatically partitions transformer layers and `Q8_0` KV-cache across linked devices over `ggml-rpc`, allowing models far larger than a single phone's usable RAM to run without triggering Android's Low Memory Killer (LMK).

| Model | Pool Topology | Hardware | Combined RAM | Speed | Status |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **14B Quantized GGUF** | **Case 3 (Dual-Node Ratio Split)** | **Moto G37 Power** (Host) + **Moto G64** (Worker) | **4 GB + 12 GB (16 GB Pool)** | **1.1 tok/s** | Verified Stable |

---

## How Automatic Cluster Placement Works

When you tap **Load** on any `.gguf` model, NEXUS AI inspects real-time free RAM on both devices and selects the optimal execution path:

* **Solo Local / Case 1 (Host Compute + Partner Vault):** Model fits comfortably on Phone 1. Runs 100% locally on big/prime CPU cores for maximum speed while Phone 2 mirrors chat and shared memory.
* **Case 2 (Full Worker Offload):** Phone 1 is tight on RAM while Phone 2 has headroom. Offloads transformer layers and `Q8_0` KV-cache onto Phone 2 over `ggml-rpc` (`TCP 50052`).
* **Case 3 (Dual-Node Ratio Split):** Model exceeds either phone's solo memory budget (e.g., 14B on a 4 GB + 12 GB rig). Splits layers proportionally by RAM + CPU score across both devices with distributed KV-cache.

---

## Key Features

* **Native `llama.cpp` + `ggml-rpc` Engine:** Compiled for universal `arm64-v8a` (`-O3`) with big-core CPU affinity pinning, dedicated 8 MB loader stack, pre-flight TCP reachability probes, and LMK-safe RAM guards.
* **Zero-Config Wi-Fi Linking:** Built-in UDP LAN discovery (`Scan Wi-Fi`), 4-digit Desk Code sync, and 6-digit **Quick Pair** PIN with ECDSA P-256 (`AndroidKeyStore`) + 6-digit SAS verification.
* **Workstation Chat Console:** Streaming token/sec telemetry, syntax-styled code blocks with one-tap copy, multi-conversation SQLite + FTS4 history switcher, document attachment, 14 slash commands (`/help`), and Markdown export.
* **Shared Memory & Clipboard:** Pin persistent facts injected across every session on both phones and sync clipboard snippets over LAN.
* **Encrypted Local Backups:** Password-derived `PBKDF2-HMAC-SHA256` + `AES-256-GCM` conversation & configuration snapshots (hardware keys never leave `AndroidKeyStore`).

---

## Quick Start (2-Phone Setup)

1. **Install the APK** on both Android 11+ (`arm64-v8a`) phones and connect them to the same Wi-Fi network (a **5 GHz Wi-Fi hotspot** gives the lowest tensor-transfer latency).
2. **Phone 1 (Host):** Select **Start as Phone 1** $\rightarrow$ open **Models** $\rightarrow$ tap **Import .GGUF** to add your model.
3. **Phone 2 (Worker):** Select **Start as Phone 2** $\rightarrow$ open **Link & Rig** $\rightarrow$ tap **Scan Wi-Fi** (or pair via **Pair & Hub $\rightarrow$ Quick Pair**).
4. **Load & Chat:** Return to **Models** on Phone 1, tap **Load** (the live badge previews Solo / Case 1 / Case 2 / Case 3), and start chatting from either phone.

---

## Security & Privacy

* **100% Offline-First:** Zero telemetry, zero cloud accounts, and Wi-Fi-only networking by default (`Mobile Data` and `Remote Access` are strictly **OFF** by default).
* **Hardware-Backed Identity:** Device identities use `AndroidKeyStore` ECDSA P-256 keys; all per-device permissions default to **OFF** after pairing.
* **Owner Safeguards:** Thermal throttling, battery floor, and one-tap **Emergency Disconnect** controls protect companion devices at all times.

---

## Build From Source

This repository includes a zero-setup GitHub Actions workflow (`.github/workflows/build-apk.yml`) that fetches `llama.cpp`, compiles the `arm64-v8a` native library, and packages `app-debug.apk`:

1. Open the **Actions** tab $\rightarrow$ select **Build NEXUS AI APK**.
2. Click **Run workflow** (optionally enable JUnit tests).
3. Download the **`NEXUS-AI-debug`** artifact and install `app-debug.apk`.
