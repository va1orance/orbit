package local.orbit;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * OpenAI-compatible Kokoro TTS client (e.g. TrueNAS GPU Kokoro at http://10.77.0.2:8880/v1).
 * Calls fallback.run() automatically if unreachable, unauthorized, or offline.
 */
public class KokoroTts {
    private static final ExecutorService exec = Executors.newSingleThreadExecutor();
    private static volatile MediaPlayer player;

    public static void stop() {
        MediaPlayer p = player;
        player = null;
        if (p != null) {
            try { if (p.isPlaying()) p.stop(); } catch (Exception ignored) {}
            try { p.release(); } catch (Exception ignored) {}
        }
    }

    public static void speak(Context ctx, String baseUrl, String apiKey, String voice, String text, Runnable fallback) {
        if (baseUrl == null || baseUrl.trim().isEmpty() || text == null || text.trim().isEmpty()) {
            if (fallback != null) fallback.run();
            return;
        }
        stop();
        exec.execute(() -> {
            HttpURLConnection conn = null;
            try {
                String u = baseUrl.trim();
                while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
                if (!u.endsWith("/audio/speech")) u = u + "/audio/speech";

                JSONObject payload = new JSONObject();
                payload.put("model", "kokoro");
                payload.put("input", text.length() > 800 ? text.substring(0, 800) : text);
                payload.put("voice", (voice == null || voice.trim().isEmpty()) ? "af_heart" : voice.trim());
                payload.put("response_format", "mp3");

                conn = (HttpURLConnection) new URL(u).openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(2500);
                conn.setReadTimeout(12000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                if (apiKey != null && !apiKey.trim().isEmpty()) {
                    conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
                }
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(payload.toString().getBytes(UTF_8));
                }
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    if (fallback != null) fallback.run();
                    return;
                }
                File mp3 = new File(ctx.getCacheDir(), "orbit_tts.mp3");
                try (InputStream in = conn.getInputStream(); FileOutputStream out = new FileOutputStream(mp3)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                }
                if (mp3.length() < 256) {
                    if (fallback != null) fallback.run();
                    return;
                }
                MediaPlayer mp = new MediaPlayer();
                mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
                mp.setDataSource(mp3.getAbsolutePath());
                mp.setOnCompletionListener(m -> {
                    try { m.release(); } catch (Exception ignored) {}
                    if (player == m) player = null;
                });
                mp.setOnErrorListener((m, w, e) -> {
                    try { m.release(); } catch (Exception ignored) {}
                    if (player == m) player = null;
                    if (fallback != null) fallback.run();
                    return true;
                });
                mp.prepare();
                player = mp;
                mp.start();
            } catch (Exception ex) {
                if (fallback != null) fallback.run();
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }
}
