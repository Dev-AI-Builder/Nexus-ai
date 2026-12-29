# Security Policy

## Supported Versions

| Version | Supported |
| ------- | --------- |
| 1.0.x   | Yes       |

## Reporting a Vulnerability

Please **do not** disclose security vulnerabilities in public GitHub issues or pull requests.

Report vulnerabilities privately using GitHub Private Vulnerability Reporting (**Security → Advisories → Report a vulnerability**). Include:

- A clear description of the issue and affected component/file
- Reproduction steps (Android version, device role, and network mode)
- Potential security or privacy impact

We aim to acknowledge valid reports within 72 hours.

## Security Design Summary

- **Offline-first defaults:** Zero telemetry, zero cloud accounts, and Wi-Fi-only networking by default (`Mobile Data` and `Remote Access` default to **OFF**).
- **Hardware-backed identity:** Device identity keys use `AndroidKeyStore` ECDSA P-256 (`SHA256withECDSA`) and never leave the Keystore boundary.
- **Standard cryptography only:** Local backups use `PBKDF2WithHmacSHA256` (120,000 iterations) + `AES/GCM/NoPadding` (256-bit).
- **Owner authority:** Per-device permissions default to **OFF** after pairing, with explicit approval prompts and one-tap Emergency Disconnect controls.

See [docs/SECURITY.md](./docs/SECURITY.md) for full architecture notes.
