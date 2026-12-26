# NEXUS AI — Troubleshooting & Limitations

- **Background Service Stopped on Realme UI:** Open Android **Settings $\rightarrow$ App management $\rightarrow$ NEXUS AI $\rightarrow$ Battery usage** and enable **Allow background activity**.
- **Model Rejected for Insufficient Free RAM:** Close background apps on your 4 GB RAM phone or choose a smaller ~0.5B `Q4_K_M` GGUF model (~400 MB).
- **Distributed Inference Latency:** Over 2.4 GHz Wi-Fi, per-token network round-trips make distributed inference slower than local inference for small (<1B) models. Keep Distributed Inference OFF (default) unless testing multi-device memory pooling.
- **Unsupported Android Operations:** Without root, NEXUS AI cannot silently record screens, read other apps' private storage, or toggle system radios without user consent dialogs.
