# NEXUS AI — Verification & Test Report (`1.0.0-beta.1`)

## 1. Real-Device & CI Tests Executed
- **Server 0.1.0 GitHub Actions Build & Unit Tests:** PASSED (`assembleDebug` + `HealthServerTest`).
- **Realme C15 (`sdm460`, Android 11, 4 GB RAM) Loopback Verification:** PASSED (`curl -i http://127.0.0.1:8765/health` returned `HTTP/1.1 200 OK` with valid JSON payload).

## 2. Automated JUnit Test Suite Included (Executed During Final GitHub Actions Run)
- `HealthServerTest`: Loopback `200 OK`, rejection of non-loopback `0.0.0.0`, `404`/`405` handling.
- `ModelAndPromptTest`: GGUF magic header check, 4 GB RAM safety ceiling enforcement, ChatML prompt formatting.
- `SecurityPairingTest`: Default-OFF permissions invariant, deterministic 6-digit SAS code, ECDSA signature verification.
- `ResourceSafeguardTest`: Default-OFF sharing invariant, battery floor & severe thermal throttling enforcement.
- `DistributedInferenceTest`: Contiguous non-overlapping transformer layer partitioning, binary activation tensor CRC32 integrity.
- `DeviceHubValidatorTest`: Explicit owner prompt requirement for sensitive actions, canonical signing payload format.
- `NetworkPolicyTest`: Default Wi-Fi-only routing, mobile data auto-pause at byte cap, Disconnected offline mode.
- `EncryptedBackupTest`: AES-256-GCM encryption round-trip and wrong-passphrase `AEADBadTagException` rejection.

## 3. Pending Real-Device Release Gate Checks (After Final APK Install)
- Import and run a ~0.5B `Q4_K_M` GGUF model on the Realme C15 and measure actual tokens/sec and peak RAM.
- Pair a second Android 11+ device over Wi-Fi to verify SAS pairing, Resource Sharing limits, and Device Hub approval prompts.
