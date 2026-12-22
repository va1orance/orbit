# Orbit — Mobile Agent OS for Android

**Orbit** is a fast, privacy-first, open-source Android AI voice assistant and autonomous phone-control agent built for flagship Snapdragon devices (tested and tuned on Xiaomi 14 Pro / Snapdragon 8 Gen 3).

It combines **ultra-low-power on-device NPU inference** (`llama.cpp` on Qualcomm Hexagon HTP + Adreno OpenCL), **100% offline local Kokoro-82M neural TTS**, an **echo-cancelled English `"Hey Orbit"` wake word**, **Bluetooth headset button & mic routing**, **35+ Hermes/OpenClaw-class agent tools** (web search, Markdown browser reader, persistent `MEMORY.md`, modular `SKILL.md`, autonomous `AlarmManager` cron), and **hybrid Cloud Vision / Subscription CLI escalation** — all with **zero Tasker or external automation apps**.

---

## Highlights

- **Hexagon HTP NPU Turbo + Adreno OpenCL Auto-Tuning:** Automatically locks each imported GGUF model to its fastest verified accelerator (`Qwen3.5-2B` at **30.3 tok/s decode / 1,168 tok/s prefill** on Hexagon HTP NPU; `Ternary-Bonsai-2-2B` at **38.7 tok/s** on Adreno 750 OpenCL).
- **100% Native Phone Automation & Live Screen Vision:** Zero-popup `AccessibilityService.takeScreenshot()` + `(x, y)` interactive UI tree feeds live screenshots into a 10-step Vision ReAct loop with repeat-action loop protection.
- **Hermes / OpenClaw-Class Agent Capabilities (35+ Tools):**
  - **Free Web Search & Browser Reader:** Zero-key DuckDuckGo Search + Jina Reader (`r.jina.ai` JS-to-Markdown), with optional **Firecrawl**, **SearXNG**, and **Crawl4AI** connectors.
  - **Persistent Memory (`MEMORY.md`):** Long-term user facts and preferences injected across conversations.
  - **Modular Skills (`skills/<slug>/SKILL.md`):** Progressive-disclosure procedural skills with 6 built-in starter skills (`deep-research`, `morning-briefing`, `music-dj`, `app-navigator`, `quick-capture`, `smart-scheduler`) and self-authored `skill_create`.
  - **Autonomous Cron / Scheduling:** `AlarmManager`-backed one-shot and recurring tasks (`schedule_task`, `list_schedules`, `cancel_schedule`).
- **Voice Stack:** 100% offline local **Kokoro-82M** (11 voices, sentence-streamed `AudioTrack`) + Google STT + echo-cancelled `"Hey Orbit"` / `"Okay Orbit"` wake word (`sherpa-onnx` Zipformer 3.3M int8 with adaptive noise floor, ZCR voice gate, hardware AEC, internal-speaker media guard, and screen-off battery saver).
- **Hardware Triggers:** Instant power-button hold (works from screen-off/lockscreen in ~67 ms, cold start, and background) + Bluetooth headset voice button & mic routing (with automatic hi-fi A2DP stereo restore).
- **ToS-Compliant Subscriptions (Claude Pro/Max, ChatGPT Plus/Pro, Google AI Pro/Ultra):** Supports direct API presets (OpenRouter, Anthropic Messages API, OpenAI, Google Gemini) AND a zero-dependency **Termux / Desktop CLI Bridge** (`scripts/orbit-cli-bridge.mjs`) that invokes official, unmodified vendor CLIs (`claude`, `codex`, `gemini`) using your official OAuth login.
- **Hardened Security:** Hardware-backed Android Keystore AES-256-GCM secret encryption (`SecurePrefs`), strict HTTPS-only `network_security_config.xml`, prompt-injection sanitization on untrusted web/screen outputs, SSRF/URI-scheme guards, and 256-bit IPC token authentication on `orbit_prompt`.

---

## Verified Benchmarks (Xiaomi 14 Pro — Snapdragon 8 Gen 3, 16 GB LPDDR5X)

| Model | Quant | Size | Optimal Backend (Auto-Tuned) | Decode (`tg`) | Prefill (`pp`) | Tool Calling |
|---|---|---:|---|---:|---:|:---:|
| **`Qwen3.5-2B`** *(recommended)* | `Q4_0` | 1.1 GiB | **Hexagon HTP NPU** (`KQV=1`, `FA=ON`, `OPPOLL=1`, `OPBATCH=2048`) | **28.1–31.4 tok/s** | **919–1,168 tok/s** | **4/4** |
| `LFM3-1.7B-QAD` | `Q4_0` | 0.9 GiB | **Hexagon HTP NPU** | **33.8–36.2 tok/s** | **1,156–1,693 tok/s** | 4/4 |
| `Qwen3.5-0.8B` | `Q4_0` | 484 MB | **Hexagon HTP NPU** (~95% DRAM BW ceiling) | **58.1–64.8 tok/s** | **1,516–1,817 tok/s** | 0/4 |
| `Ternary-Bonsai-2-2B` | `Q2_0` | 521 MB | **Adreno 750 OpenCL** (`DP4A=0`, `FA=DISABLED`, `KQV=ON`) | **36.6–39.3 tok/s** | **87–151 tok/s** | **4/4** |
| `Ternary-Bonsai-2-9B` | `Q2_0` | 2.3 GiB | **Adreno 750 OpenCL** (`DP4A=0`, `FA=DISABLED`, `KQV=ON`) | **12.33 tok/s** | **29.0 tok/s** | — |
| `Bonsai-8B` (Gen 1) | `Q1_0` | 1.16 GB | **Adreno 750 OpenCL** (`KQV=ON`, `FA=AUTO`) | **12.05 tok/s** | **29.2 tok/s** | — |
| `Nanbeige4.3-3B` (looped) | `Q4_K_M` | 2.79 GB | CPU 6T Big-Core (`FA=ON`) | **8.28 tok/s** | **19.0 tok/s** | — |

---

## Using Your Claude / ChatGPT / Gemini Subscriptions (ToS-Compliant)

Orbit never extracts, caches, or spoofs private OAuth tokens. To use your existing **Anthropic Claude Pro/Max**, **OpenAI ChatGPT Plus/Pro**, or **Google AI Pro/Ultra** subscription:

1. Install **Termux** (from F-Droid or GitHub Releases) on your phone — or run the bridge on your Mac/Linux box over WireGuard.
2. Install the official vendor CLI(s) and sign in with their official OAuth flow:
   ```bash
   pkg install -y nodejs-lts
   npm install -g @anthropic-ai/claude-code   # claude-cli
   npm install -g @openai/codex               # codex-cli
   npm install -g @google/gemini-cli          # gemini-cli
   ```
3. Start the loopback-only authenticated bridge:
   ```bash
   curl -fsSLO https://raw.githubusercontent.com/va1orance/orbit/main/scripts/orbit-cli-bridge.mjs
   node orbit-cli-bridge.mjs
   ```
4. In **Orbit → Settings (Tune)**, choose preset **`Termux / Subscription CLI Bridge`**, paste the printed **Bearer Token**, and set Model ID to `claude-cli`, `codex-cli`, or `gemini-cli`.

---

## Building from Source

Requires Android SDK 35 (`aapt2`, `d8`, `zipalign`, `apksigner`), Android NDK r27c (`aarch64-linux-android30-clang++`), and JDK 11+.

```bash
export SDK=/path/to/android-sdk
export NDK=/path/to/android-ndk-r27c
export PASS=your-keystore-password
./build.sh
adb install -r -g Orbit.apk
```

### Xiaomi HyperOS Recommended ADB Setup (Power Button + Lockscreen + Automation)

```bash
adb shell cmd role add-role-holder android.app.role.ASSISTANT local.orbit
adb shell settings put secure assistant local.orbit/.OrbitAssistService
adb shell settings put secure voice_interaction_service local.orbit/.OrbitAssistService
adb shell settings put system long_press_power_key launch_google_search
adb shell cmd appops set local.orbit 10008 allow   # Auto-start
adb shell cmd appops set local.orbit 10020 allow   # Show on Lock screen
adb shell cmd appops set local.orbit 10021 allow   # Display pop-up windows in background
adb shell cmd appops set local.orbit SYSTEM_ALERT_WINDOW allow
adb shell cmd appops set local.orbit SCHEDULE_EXACT_ALARM allow
adb shell cmd deviceidle whitelist +local.orbit
```

---

## Documentation

- [ARCHITECTURE.md](ARCHITECTURE.md) — System architecture, JNI engine flags, audio/wake pipeline, and tool execution loop.
- [SECURITY.md](SECURITY.md) — Threat model, Android Keystore encryption, network security policy, prompt-injection mitigations, and permission boundaries.
