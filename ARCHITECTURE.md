# Orbit Architecture

Orbit is a zero-framework, pure Java + C++17 Android application engineered for minimal APK overhead, fast cold starts, and direct hardware control.

## High-Level Component Map

```text
┌────────────────────────────────────────────────────────────────────────────┐
│                                 Main.java                                  │
│  Material 3 DayNight UI · Hybrid Router · 10-Step ReAct Loop · Agent Hub   │
└───────┬────────────────┬──────────────────┬───────────────────┬────────────┘
        │                │                  │                   │
        ▼                ▼                  ▼                   ▼
┌──────────────┐ ┌──────────────┐ ┌───────────────────┐ ┌────────────────────┐
│  engine.cpp  │ │ CloudClient  │ │   AbilityEngine   │ │   Voice & Audio    │
│ (JNI / C++)  │ │  SSE Client  │ │  35+ Agent Tools  │ │                    │
│              │ │              │ │                   │ │ OrbitWakeWordSvc   │
│ llama.cpp +  │ │ OpenRouter   │ │ WebTools (DDG,    │ │  (Zipformer KWS +  │
│ Hexagon HTP  │ │ Anthropic    │ │  Jina, Firecrawl, │ │   AEC + ZCR gate)  │
│ Adreno OCL   │ │ OpenAI       │ │  Crawl4AI, HTTP)  │ │                    │
│ Vulkan / CPU │ │ Gemini       │ │ MemoryStore       │ │ KokoroTts (82M     │
│ Big-Core Pin │ │ Termux CLI   │ │ SkillStore        │ │  int8, streamed)   │
└──────────────┘ └──────────────┘ │ ScheduleEngine    │ │                    │
                                  │ OrbitAutomation   │ │ BluetoothAudioHelp │
                                  │  (Vision + UI)    │ │  (BLE/SCO <-> A2DP)│
                                  └───────────────────┘ └────────────────────┘
```

## Key Subsystems

### 1. Native Inference Engine (`engine.cpp`)
- **Qualcomm Hexagon HTP Turbo:** Sets `GGML_HEXAGON_HOSTBUF=0`, `GGML_HEXAGON_LIBHTP_DIR`, `GGML_HEXAGON_OPPOLL=1`, `GGML_HEXAGON_OPBATCH=2048`, `offload_kqv=true`, and `flash_attn=ON` for `Q4_0` hybrid models (`Qwen3.5`, `LFM3`).
- **Adreno 750 OpenCL:** Sets `GGML_OPENCL_Q2_0_DENSE_DP4A=0` (fixes corrupted `Q2_0` DP4A kernels on Adreno 750), `offload_kqv=true`, and `flash_attn=DISABLED` (`+78%` decode gain on `Ternary-Bonsai-2-9B`).
- **Adreno 750 Vulkan:** Sets `GGML_VK_DISABLE_DOT2=1` (prevents `mul_mat_vec_q4_k_f32_f32` shader compilation failure) and `GGML_VK_MAX_NODES_PER_SUBMIT=64` (prevents `VK_ERROR_DEVICE_LOST` GPU watchdog timeouts).
- **CPU Big-Core Affinity (`pin_big_cores`):** Reads `/sys/devices/system/cpu/cpu*/cpufreq/cpuinfo_max_freq` and pins worker threads exclusively to Cortex-X4 + Cortex-A720 cores (`cpu2..7`), avoiding barrier stalls on A520 efficiency cores.

### 2. Hybrid Router & Multi-Step ReAct Loop (`CloudClient.java`, `Main.java`)
- **Hybrid Auto-Routing:** Simple phone commands and quick questions run instantaneously on-device (Hexagon HTP NPU). Web research, multi-step UI navigation, code/math, URLs, and vision tasks escalate automatically to Cloud (or Termux Subscription CLI Bridge). Manual overrides `/cloud` and `/local` are always available.
- **Unified Streaming Client:** Supports OpenAI/OpenRouter/Gemini/Termux-Bridge `/v1/chat/completions` AND native Anthropic `/v1/messages` (`x-api-key`, `anthropic-version: 2023-06-01`, `content_block_delta`) with `max_tokens >= 8192` so reasoning models never truncate mid-thought.
- **10-Step Agentic Loop:**
  - **Information tools** (`web_search`, `web_fetch`, `http_request`, `memory_search`, `skill_read`, `file_read`, `get_device_state`, `calculate`, `clipboard_read`, `list_schedules`) automatically feed results back to the LLM without taking a screenshot.
  - **UI/Vision tools** (`see_screen`, `read_screen`, or `[[CONTINUE]]`) capture a 540px JPEG via `AccessibilityService.takeScreenshot()` plus `(x, y)` interactive bounds, prune old screenshots from history, and enforce a repeat-action loop guard.

### 3. Power-Button, Lockscreen & Bluetooth Triggers
- `OrbitAssistService` + `OrbitAssistSessionService` register Orbit as the system `VoiceInteractionService` and `android.app.role.ASSISTANT`.
- `OrbitAssistSessionService.onShow()` acquires a brief 2 s screen `WakeLock` if dozing, launches `.Main` (`launchMode="singleTask"`, `setShowWhenLocked(true)`, `setTurnScreenOn(true)`), runs a 320 ms foreground watchdog fallback, and holds the session BAL token for 1,200 ms to guarantee cold starts.
- `BluetoothAudioHelper` routes STT and optional idle wake capture to BLE Headset / HFP SCO microphones and restores hi-fi A2DP stereo immediately via `clearCommunicationDevice()`.

### 4. Ultra-Low-Power Wake Word Pipeline (`OrbitWakeWordService.java`)
- Runs `sherpa-onnx` Zipformer 3.3M int8 on 1 background thread with zero heap allocations per frame and 200 ms read chunks (3,200 samples @ 16 kHz).
- **4-Stage Energy & Echo Pipeline:**
  1. Event-driven `BroadcastReceiver` (`SCREEN_OFF`/`SCREEN_ON`/`POWER_CONNECTED`) suspends `AudioRecord` completely when screen-off on battery (0.0% idle CPU).
  2. Internal-speaker media guard (`BluetoothAudioHelper.isPlayingOnPhoneSpeaker`) + `KokoroTts.isSpeaking()` gate prevent self-triggering on videos or Orbit's own speech.
  3. Hardware `AcousticEchoCanceler` + `NoiseSuppressor` attached to `VOICE_RECOGNITION`.
  4. Adaptive ambient noise floor (`noiseFloor` EMA) + speech-band Zero-Crossing-Rate (ZCR) gate ensures steady room/fan noise never wakes the neural spotter.

### 5. Persistent Agent Files On-Device
All user-editable agent state lives under `/sdcard/Android/data/local.orbit/files/` (secrets are stored encrypted in app-private `SharedPreferences` via Android Keystore):
- `AGENT.md` — Live system playbook, tool reference, and installed app map.
- `memory/MEMORY.md` & `memory/memories.json` — Persistent long-term memories.
- `skills/<slug>/SKILL.md` — Modular procedural skills.
- `workspace/` — Sandboxed agent file workspace.
- `models/` — Cached GGUF models for 1-tap switching.
- `kokoro/` & `kws/` — Offline Kokoro-82M TTS and Zipformer KWS ONNX models.
