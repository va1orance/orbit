# Orbit Security Model & Audit

Orbit has powerful capabilities on an Android device (screen reading, UI automation, web fetching, and cloud API credentials). This document outlines Orbit's threat model and the mitigations enforced as of **v3.1**.

## 1. Secret Storage (Hardware-Backed Encryption)
- **Implementation:** [`SecurePrefs.java`](SecurePrefs.java)
- All API keys and tokens (`cloud_key`, `firecrawl_key`, `crawl4ai_key`, `internal_ipc_token`) are encrypted at rest using **Android Keystore (`AndroidKeyStore`) AES-256-GCM** (`orbit_master_aes256_v1`) with a unique random 96-bit IV per write.
- Legacy plaintext keys from older Orbit installs are transparently migrated to AES-256-GCM on first read.
- `android:allowBackup="false"` is enforced in `AndroidManifest.xml` so encrypted preferences and local chats are never exported to cloud backups.
- Secrets are never written to `AGENT.md`, `MEMORY.md`, `orbit.log`, or `logcat`.

## 2. Network Transport Security
- **Implementation:** [`res/xml/network_security_config.xml`](res/xml/network_security_config.xml)
- Global `cleartextTrafficPermitted="false"` enforces **HTTPS-only** for all public endpoints (OpenRouter, Anthropic, OpenAI, Google Gemini, Firecrawl, Jina Reader, DuckDuckGo).
- Cleartext HTTP is permitted **only** for explicit loopback (`127.0.0.1`, `localhost` — for the local Termux Subscription CLI Bridge) and designated private LAN/WireGuard homelab hosts.

## 3. Exported Component & IPC Protection
- **Implementation:** [`Main.java`](Main.java), [`OrbitAlarmReceiver.java`](OrbitAlarmReceiver.java)
- Although `.Main` is exported to receive `ACTION_ASSIST` and `ACTION_VOICE_COMMAND` from the OS and Bluetooth headsets, programmatic prompt execution (`orbit_prompt`) requires a per-install random 256-bit `orbit_internal_token` stored in `SecurePrefs`. Third-party apps on the device cannot inject prompts or invoke Orbit tools via intents.
- `OrbitAlarmReceiver` and `OrbitWakeWordService` are `android:exported="false"`.
- `OrbitAutomationService` and `OrbitAssistService` are protected by Android system permissions (`BIND_ACCESSIBILITY_SERVICE` and `BIND_VOICE_INTERACTION`).

## 4. Prompt Injection & Tool Sandboxing
- **Implementation:** [`AbilityEngine.java`](AbilityEngine.java), [`WebTools.java`](WebTools.java)
- **Untrusted Data Sanitization:** All outputs from external sources (`web_search`, `web_fetch`, `http_request`, `clipboard_read`, `read_screen`) have Orbit control tags (`[[TOOL]]`, `[[CREATE_ABILITY]]`, `[[RUN_ABILITY]]`, `[[CONTINUE]]`) stripped and are wrapped in `<untrusted_data>` delimiters before being fed back into the LLM.
- **SSRF Protection:** `WebTools.isSafePublicOrLanUrl()` blocks non-HTTP(S) schemes and cloud metadata / unspecified addresses (`169.254.x.x`, `metadata.google.internal`, `0.0.0.0`, `[::]`).
- **Safe Intent URIs:** `browser_open` and custom `intent` abilities restrict URI schemes to an explicit allowlist (`https:`, `http:`, `spotify:`, `google.navigation:`, `tel:`, `smsto:`, `mailto:`), blocking `file://`, `javascript:`, and `content://` injection.
- **Workspace Path Traversal Protection:** `file_read` and `file_write` canonicalize target paths and verify they remain strictly inside Orbit's dedicated `workspace/` directory.
- **Removed Legacy Risk:** Legacy Tasker `.tsk.xml` export code (which used `StrictMode.setVmPolicy` bypass + `Uri.fromFile`) has been completely removed.

## 5. Subscription Bridge Security (`scripts/orbit-cli-bridge.mjs`)
- Binds strictly to `127.0.0.1` by default (never exposed to LAN/Wi-Fi unless explicitly overridden via `ORBIT_BRIDGE_HOST`).
- Requires a randomly generated 192-bit `Bearer` token on every request.
- Uses `child_process.spawn` with argument arrays (never shell string interpolation) to prevent command injection.
- Invokes official vendor CLIs without extracting, storing, or spoofing OAuth credentials.
