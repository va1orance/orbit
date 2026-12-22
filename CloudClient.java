package local.orbit;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public class CloudClient {
    public interface Callback {
        void onToken(String piece, int count, float tokPerSec);
    }

    public static class Turn {
        public final String role;
        public final String content;
        public final String imageBase64;
        public Turn(String role, String content) {
            this(role, content, null);
        }
        public Turn(String role, String content, String imageBase64) {
            this.role = role;
            this.content = content;
            this.imageBase64 = imageBase64;
        }
    }

    private static final String[] COMPLEX_TERMS = {
        "explain", "analyze", "analyse", "compare", "contrast", "debug", "refactor",
        "implement", "algorithm", "architecture", "derive", "prove", "proof", "theorem",
        "calculate", "equation", "integral", "matrix", "code", "python", "java", "c++",
        "rust", "javascript", "typescript", "sql", "regex", "bash", "script", "error",
        "stack trace", "exception", "crash", "optimize", "benchmark", "research",
        "summarize", "summary", "essay", "article", "report", "strategy", "plan",
        "pros and cons", "tradeoff", "trade-off", "why does", "how does", "step by step",
        "in detail", "comprehensive", "thorough", "latest", "current", "news", "today",
        "ability", "automate", "automation", "macro", "workflow",
        "and then", "then tap", "then click", "then type", "then scroll", "on my screen", "check my screen",
        "likes list", "liked songs", "playlist", "from my ",
        "history", "based on", "recommend", "youtube", "video", "watch", "browse", "look at", "see my",
        "search the web", "look up", "find online", "weather", "price of", "stock", "scrape", "fetch",
        "remember that", "save to memory", "my memory", "skill", "schedule", "remind me", "every day",
        "briefing", "write a file", "read file", "workspace", "api", "json", "website", "webpage"
    };

    /** Returns true if the prompt should route to the cloud model in Hybrid mode. */
    public static boolean shouldUseCloud(String prompt, boolean hasLocal, boolean hasCloud) {
        if (!hasCloud) return false;
        if (!hasLocal) return true;
        String t = prompt.trim();
        String lower = t.toLowerCase(Locale.US);
        if (lower.startsWith("/cloud ") || lower.equals("/cloud")) return true;
        if (lower.startsWith("/local ") || lower.equals("/local")) return false;
        // Code blocks, URLs, or multi-line structured prompts -> Cloud
        if (t.contains("```") || t.contains("http://") || t.contains("https://") || t.contains("\n")) return true;
        // Longer / multi-sentence prompts -> Cloud
        String[] words = t.split("\\s+");
        if (t.length() > 140 || words.length > 24) return true;
        // Complex reasoning / coding / analytical keywords -> Cloud
        for (String kw : COMPLEX_TERMS) {
            if (lower.contains(kw)) return true;
        }
        return false;
    }

    public static String stripRoutePrefix(String prompt) {
        String t = prompt.trim();
        String lower = t.toLowerCase(Locale.US);
        if (lower.startsWith("/cloud ")) return t.substring(7).trim();
        if (lower.startsWith("/local ")) return t.substring(7).trim();
        return t;
    }

    private static String jsonEscape(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 16);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
        return sb.toString();
    }

    /** Parse OpenAI / OpenRouter / Anthropic / Subscription-Bridge SSE JSON chunk cleanly using org.json. */
    private static String[] parseSseChunk(String json) {
        // Returns [content, reasoning, finishReason]
        String[] out = new String[]{null, null, null};
        try {
            JSONObject root = new JSONObject(json);
            // Anthropic Messages API native SSE format
            String type = root.optString("type", "");
            if ("content_block_delta".equals(type)) {
                JSONObject d = root.optJSONObject("delta");
                if (d != null) {
                    String dt = d.optString("type", "");
                    if ("text_delta".equals(dt)) out[0] = d.optString("text", null);
                    else if ("thinking_delta".equals(dt)) out[1] = d.optString("thinking", null);
                }
                return out;
            }
            if ("message_delta".equals(type)) {
                JSONObject d = root.optJSONObject("delta");
                if (d != null && !d.isNull("stop_reason")) out[2] = d.optString("stop_reason", null);
                return out;
            }
            // Standard OpenAI / OpenRouter / Gemini / Termux CLI Bridge SSE format
            JSONArray choices = root.optJSONArray("choices");
            if (choices == null || choices.length() == 0) return out;
            JSONObject c0 = choices.getJSONObject(0);
            if (!c0.isNull("finish_reason")) out[2] = c0.optString("finish_reason", null);
            JSONObject delta = c0.optJSONObject("delta");
            if (delta == null) delta = c0.optJSONObject("message");
            if (delta == null) return out;
            if (!delta.isNull("content")) {
                String c = delta.optString("content", "");
                if (!c.isEmpty()) out[0] = c;
            }
            if (!delta.isNull("reasoning")) {
                String r = delta.optString("reasoning", "");
                if (!r.isEmpty()) out[1] = r;
            } else if (!delta.isNull("reasoning_content")) {
                String r = delta.optString("reasoning_content", "");
                if (!r.isEmpty()) out[1] = r;
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static boolean isAnthropicNative(String baseUrl) {
        String low = baseUrl.toLowerCase(Locale.US);
        return low.contains("api.anthropic.com") && !low.contains("/chat/completions");
    }

    public static String streamChat(
            String baseUrl,
            String apiKey,
            String modelId,
            List<Turn> history,
            int maxTokens,
            AtomicBoolean cancelled,
            Callback cb) {
        HttpURLConnection conn = null;
        try {
            String urlStr = baseUrl.trim();
            while (urlStr.endsWith("/")) urlStr = urlStr.substring(0, urlStr.length() - 1);
            boolean anthropic = isAnthropicNative(urlStr);
            if (anthropic) {
                if (!urlStr.endsWith("/messages")) urlStr = urlStr + "/messages";
            } else {
                if (!urlStr.endsWith("/chat/completions")) urlStr = urlStr + "/chat/completions";
            }

            int effectiveMax = Math.max(maxTokens, 8192);
            StringBuilder body = new StringBuilder();
            body.append("{\"model\":").append(jsonEscape(modelId.trim()));
            body.append(",\"stream\":true");
            body.append(",\"max_tokens\":").append(effectiveMax);
            if (anthropic) {
                String sysPrompt = "";
                for (Turn t : history) {
                    if ("system".equals(t.role)) { sysPrompt = t.content; break; }
                }
                if (!sysPrompt.isEmpty()) body.append(",\"system\":").append(jsonEscape(sysPrompt));
                body.append(",\"messages\":[");
                boolean first = true;
                for (Turn t : history) {
                    if ("system".equals(t.role)) continue;
                    if (!first) body.append(',');
                    first = false;
                    if (t.imageBase64 != null && !t.imageBase64.isEmpty()) {
                        body.append("{\"role\":").append(jsonEscape(t.role))
                            .append(",\"content\":[{\"type\":\"image\",\"source\":{\"type\":\"base64\",\"media_type\":\"image/jpeg\",\"data\":\"")
                            .append(t.imageBase64)
                            .append("\"}},{\"type\":\"text\",\"text\":").append(jsonEscape(t.content)).append("}]}");
                    } else {
                        body.append("{\"role\":").append(jsonEscape(t.role))
                            .append(",\"content\":").append(jsonEscape(t.content)).append('}');
                    }
                }
                body.append("]}");
            } else {
                body.append(",\"messages\":[");
                for (int i = 0; i < history.size(); i++) {
                    Turn t = history.get(i);
                    if (i > 0) body.append(',');
                    if (t.imageBase64 != null && !t.imageBase64.isEmpty()) {
                        body.append("{\"role\":").append(jsonEscape(t.role))
                            .append(",\"content\":[{\"type\":\"text\",\"text\":").append(jsonEscape(t.content))
                            .append("},{\"type\":\"image_url\",\"image_url\":{\"url\":\"data:image/jpeg;base64,")
                            .append(t.imageBase64).append("\"}}]}");
                    } else {
                        body.append("{\"role\":").append(jsonEscape(t.role))
                            .append(",\"content\":").append(jsonEscape(t.content)).append('}');
                    }
                }
                body.append("]}");
            }

            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(90000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "text/event-stream");
            if (apiKey != null && !apiKey.trim().isEmpty()) {
                if (anthropic) {
                    conn.setRequestProperty("x-api-key", apiKey.trim());
                    conn.setRequestProperty("anthropic-version", "2023-06-01");
                } else {
                    conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
                }
            }
            conn.setRequestProperty("HTTP-Referer", "https://orbit.local");
            conn.setRequestProperty("X-Title", "Orbit Android");

            byte[] payload = body.toString().getBytes(UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                InputStream err = conn.getErrorStream();
                String detail = "";
                if (err != null) {
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(err, UTF_8))) {
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = br.readLine()) != null && sb.length() < 400) sb.append(line);
                        detail = sb.toString();
                    }
                }
                return "Cloud HTTP " + code + (detail.isEmpty() ? "" : ": " + detail);
            }

            long startNs = System.nanoTime();
            int chunks = 0, reasonChunks = 0;
            String finishReason = "";
            StringBuilder rawFallback = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (cancelled.get()) return "Stopped";
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith(":")) continue;
                    if (!trimmed.startsWith("data:")) {
                        if (rawFallback.length() < 4000) rawFallback.append(trimmed);
                        continue;
                    }
                    String data = trimmed.substring(5).trim();
                    if (data.equals("[DONE]")) break;
                    String[] parsed = parseSseChunk(data);
                    if (parsed[2] != null) finishReason = parsed[2];
                    if (parsed[1] != null) reasonChunks++;
                    if (parsed[0] != null) {
                        chunks++;
                        float sec = Math.max(0.001f, (System.nanoTime() - startNs) / 1e9f);
                        cb.onToken(parsed[0], chunks, chunks / sec);
                    }
                }
            }
            if (chunks == 0 && rawFallback.length() > 0) {
                String[] parsed = parseSseChunk(rawFallback.toString());
                if (parsed[0] != null) {
                    chunks++;
                    cb.onToken(parsed[0], 1, 1f);
                }
            }
            if (cancelled.get()) return "Stopped";
            if (chunks == 0) {
                return "Cloud returned empty content (finish=" + (finishReason.isEmpty() ? "none" : finishReason)
                    + ", reasoning_chunks=" + reasonChunks + ")";
            }
            return "";
        } catch (Exception ex) {
            if (cancelled.get()) return "Stopped";
            return "Cloud error: " + (ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
