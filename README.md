# Orbit — Hybrid On-Device & Cloud Android AI Assistant

**Orbit** is a lightweight, performance-tuned Android AI voice assistant built for Snapdragon flagship phones (tested on Xiaomi 14 Pro / Snapdragon 8 Gen 3 / HyperOS 4.0).

## Highlights
- **Hybrid Local + Cloud Routing:** Runs fast on-device GGUF models (`llama.cpp` with Adreno OpenCL `Q1_0`/`Q2_0`/`Q4_K` kernels, big-core ARM64 NEON/i8mm CPU affinity pinning, Vulkan, and Hexagon HTP) and automatically escalates complex reasoning or tool synthesis to any OpenAI-compatible / OpenRouter endpoint with SSE streaming.
- **Auto-Tuning Per Model:** Automatically selects the fastest verified backend, thread count, and Flash Attention mode when importing a GGUF.
- **Native Android Digital Assistant:** Implements `VoiceInteractionService`, `VoiceInteractionSessionService`, and `ACTION_ASSIST` so holding the power button launches Orbit directly into voice mode with on-device STT and TTS.
- **Phone Control + Self-Extending Abilities (`AGENT.md`):**
  - 12 built-in native phone tools (`play_music`, `media_control`, `set_volume`, `set_timer`, `set_alarm`, `navigate`, `open_app`, `flashlight`, `send_sms`, `call`, `web_search`, `calendar_event`).
  - Synthesizes reusable **Tasker + AutoInput `.tsk.xml`** tasks and Android Intent abilities when asked to do something new, persisting them in `abilities.json` and syncing `AGENT.md`.
- **Material Design 3 UI:** Adaptive Light & Dark tonal palette, vector icon controls, inline Markdown rendering, quick-action cards, and an in-app `AGENT.md` editor and native crash log viewer.

## Building
Requires Android SDK (API 35) + NDK r27c and `libllama.so` / `libggml*.so` in `lib/arm64-v8a/`:
```bash
PASS=your-keystore-pass ./build.sh
```

## Project Page
See [`web/index.html`](web/index.html) for the standalone `valorance.net/orbit` showcase page.
