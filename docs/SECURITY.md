# NEXUS AI — Security & Privacy Architecture

- **No Custom Cryptography:** Uses `AndroidKeyStore` (`EC` secp256r1 / `SHA256withECDSA`), `PBKDF2WithHmacSHA256` (120,000 iterations), `AES/GCM/NoPadding` (256-bit), and `SHA-256`.
- **Zero Plaintext Private Keys:** Device identity private keys never leave the Android Keystore hardware/OS boundary and are excluded from backups.
- **Anti-Replay & Expiration:** Pairing tickets expire after 3 minutes; Device Hub commands carry unique request IDs, expiration timestamps, rate limits (20/min), and ECDSA signatures.
- **Zero Hidden Execution:** Companion owners retain final authority via visible approval prompts and one-tap Emergency Disconnect controls across Resource Sharing, Device Hub, and Network Manager.
