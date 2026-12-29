# Contributing to NEXUS AI

Thank you for helping improve NEXUS AI! All contributions—bug reports, documentation improvements, unit tests, and code changes—are welcome.

## Getting Started

1. Fork the repository and clone your fork:
   ```bash
   git clone https://github.com/<your-username>/Nexus-ai.git
   cd Nexus-ai
   ```
2. Create a feature branch from `main`:
   ```bash
   git checkout -b feat/your-change
   ```
3. Review the project layout before editing:
   - `app/src/main/java/com/nexusai/server/` — Kotlin/Jetpack Compose application modules (`core`, `ai`, `model`, `distributed`, `security`, `resources`, `devicehub`, `network`, `storage`, `sync`, `backup`, `ui`).
   - `app/src/main/cpp/` — Native CMake configuration and `nexus_jni.cpp` bridge to `llama.cpp` + `ggml-rpc`.
   - `app/src/test/java/com/nexusai/server/` — JUnit unit tests.
   - `docs/` — Architecture, build, security, troubleshooting, and test documentation.

## Building and Running Tests

### Via GitHub Actions (Recommended for low-RAM machines)
Open the **Actions** tab on your fork, choose **Build NEXUS AI APK**, set `run_tests` to `true`, and run the workflow.

### Local Build (JDK 17 + Android SDK/NDK + Gradle 8.7)
```bash
git clone --depth 1 https://github.com/ggml-org/llama.cpp.git app/src/main/cpp/llama.cpp
gradle testDebugUnitTest --build-cache --parallel
gradle assembleDebug --build-cache --parallel
```

## Contribution Guidelines

- **Offline-first & privacy:** Do not add telemetry, cloud API dependencies, or default-ON network/device permissions.
- **Security:** Never commit keystores, credentials, or custom cryptography. Follow the design constraints in [SECURITY.md](./SECURITY.md) and [docs/SECURITY.md](./docs/SECURITY.md).
- **Tests:** Add or update JUnit tests under `app/src/test/java/com/nexusai/server/` when changing core logic, validation, partitioning, or policies.
- **Minimal scope:** Keep pull requests focused and explain hardware/topology details if your change affects distributed inference or memory limits.

## Reporting Bugs & Suggesting Features

Use the structured issue forms in `.github/ISSUE_TEMPLATE/` to report bugs or propose enhancements. For security vulnerabilities, follow [SECURITY.md](./SECURITY.md) instead of opening a public issue.

## Code of Conduct

By participating in this project, you agree to follow our [Code of Conduct](./CODE_OF_CONDUCT.md).
