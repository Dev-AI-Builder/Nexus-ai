# Changelog

## v1.0.0 — Distributed Dual-Phone Release
* **Verified 14B Distributed Inference:** Achieved **1.1 tok/s** running a 14B quantized GGUF model across a mixed **4 GB + 12 GB** pool (Moto G37 Power + Moto G64).
* **Native `ggml-rpc` Engine Overhaul:** Direct `ggml_backend_reg_dev_get` RPC device binding, non-blocking TCP pre-flight probes, distributed `Q8_0` KV-cache (`offload_kqv = true`), big-core pinning, and universal `arm64-v8a` (`-march=armv8-a`) compatibility.
* **Memory & Stability Fixes:** Eliminated redundant 64 MB JVM shard buffers on Phone 2, unified `NexusCoreContainer` singletons across all ViewModels, and added `nativeGetLastError()` diagnostics.
* **UI & UX Polish:** Docked zero-overlap `RIG 1/2` / `RIG 2/2` HUD toggle in `TopAppBar`, added multi-chat history switcher, `adjustResize` keyboard handling, live Case 1/2/3 model placement badges, and one-tap Wi-Fi host auto-discovery.
