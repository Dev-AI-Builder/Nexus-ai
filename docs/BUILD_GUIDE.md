# NEXUS AI — Build & Installation Guide

## Cloud Build via GitHub Actions (Recommended for 4 GB RAM / Termux)
1. Open `https://github.com/Dev-AI-Builder/Nexus-ai/actions`.
2. Select **Build NEXUS AI APK** $\rightarrow$ tap **Run workflow** $\rightarrow$ **Run workflow**.
3. Wait ~4–6 minutes for `llama.cpp` NDK compilation, JUnit verification (`testDebugUnitTest`), and APK packaging (`assembleDebug`).
4. Download the **`NEXUS-AI-debug`** artifact zip, extract `app-debug.apk`, and install on Android 11+ (API 30+).

## Installing Local GGUF Models
1. Download a compatible quantized GGUF model (~0.5B–1B `Q4_K_M`, ~400–700 MB, e.g., `Qwen2.5-0.5B-Instruct-Q4_K_M.gguf`).
2. Open NEXUS AI $\rightarrow$ **Models** tab $\rightarrow$ tap **Import .gguf Model** and select the downloaded `.gguf` file.
3. Tap **Load Model** and switch to **AI Chat** to chat 100% offline.
