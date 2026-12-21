package local.orbit;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.util.Log;
import com.k2fsa.sherpa.onnx.*;
import java.io.File;
import java.util.concurrent.*;

/**
 * 100% On-Device Local Kokoro-82M (int8) TTS via sherpa-onnx.
 * Zero network, zero API key, 4-6x faster than real-time on Snapdragon 8 Gen 3.
 * Falls back to Google TTS automatically if kokoro/ model folder is missing.
 */
public class KokoroTts {
    public static final String[] VOICE_LABELS = {
        "af (Default Female)", "af_bella (Warm Female)", "af_nicole (Soft Female)",
        "af_sarah (Clear Female)", "af_sky (Bright Female)", "am_adam (Deep Male)",
        "am_michael (Natural Male)", "bf_emma (British Female)", "bf_isabella (British Female 2)",
        "bm_george (British Male)", "bm_lewis (British Male 2)"
    };

    private static final ExecutorService exec = Executors.newSingleThreadExecutor();
    private static volatile OfflineTts engine;
    private static volatile AudioTrack track;
    private static volatile boolean stopped = false;

    public static File modelDir(Context ctx) {
        File ext = ctx.getExternalFilesDir("kokoro");
        return ext != null ? ext : new File(ctx.getFilesDir(), "kokoro");
    }

    public static boolean isModelPresent(Context ctx) {
        File d = modelDir(ctx);
        return new File(d, "model.int8.onnx").exists()
            && new File(d, "voices.bin").exists()
            && new File(d, "tokens.txt").exists();
    }

    private static synchronized OfflineTts ensureEngine(Context ctx) {
        if (engine != null) return engine;
        if (!isModelPresent(ctx)) return null;
        File d = modelDir(ctx);
        OfflineTtsKokoroModelConfig kokoro = new OfflineTtsKokoroModelConfig();
        kokoro.setModel(new File(d, "model.int8.onnx").getAbsolutePath());
        kokoro.setVoices(new File(d, "voices.bin").getAbsolutePath());
        kokoro.setTokens(new File(d, "tokens.txt").getAbsolutePath());
        File lexUs = new File(d, "lexicon-us-en.txt");
        if (lexUs.exists()) {
            kokoro.setLexicon(lexUs.getAbsolutePath());
        } else {
            kokoro.setDataDir(new File(d, "espeak-ng-data").getAbsolutePath());
            kokoro.setLang("en");
        }

        OfflineTtsModelConfig mc = new OfflineTtsModelConfig();
        mc.setKokoro(kokoro);
        mc.setNumThreads(4);
        mc.setDebug(false);
        mc.setProvider("cpu");

        OfflineTtsConfig cfg = new OfflineTtsConfig();
        cfg.setModel(mc);
        engine = new OfflineTts(null, cfg);
        Log.i("KokoroTts", "Kokoro-82M engine initialized (lexicon=" + lexUs.exists() + ")");
        return engine;
    }

    public static void stop() {
        stopped = true;
        AudioTrack t = track;
        track = null;
        if (t != null) {
            try { t.pause(); t.flush(); t.stop(); } catch (Exception ignored) {}
            try { t.release(); } catch (Exception ignored) {}
        }
    }

    public static void speak(Context ctx, int speakerId, String text, Runnable fallback) {
        if (text == null || text.trim().isEmpty()) return;
        if (!isModelPresent(ctx)) {
            if (fallback != null) fallback.run();
            return;
        }
        stop();
        stopped = false;
        final String clean = text.length() > 700 ? text.substring(0, 700) : text;
        final int sid = Math.max(0, Math.min(speakerId, VOICE_LABELS.length - 1));
        exec.execute(() -> {
            try {
                OfflineTts tts = ensureEngine(ctx);
                if (tts == null || stopped) {
                    if (!stopped && fallback != null) fallback.run();
                    return;
                }
                long t0 = System.currentTimeMillis();
                GeneratedAudio audio = tts.generate(clean, sid, 1.05f);
                if (stopped || audio == null || audio.getSamples() == null || audio.getSamples().length == 0) {
                    Log.w("KokoroTts", "Empty audio generated, falling back");
                    if (!stopped && fallback != null) fallback.run();
                    return;
                }
                float[] samples = audio.getSamples();
                int sr = audio.getSampleRate();
                Log.i("KokoroTts", "Generated " + samples.length + " samples @" + sr + "Hz in " + (System.currentTimeMillis() - t0) + "ms (sid=" + sid + ")");
                short[] pcm = new short[samples.length];
                for (int i = 0; i < samples.length; i++) {
                    float v = Math.max(-1f, Math.min(1f, samples[i]));
                    pcm[i] = (short) (v * 32767f);
                }
                int minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
                AudioTrack at = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build())
                    .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build())
                    .setBufferSizeInBytes(Math.max(minBuf, pcm.length * 2))
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build();
                if (stopped) { at.release(); return; }
                track = at;
                at.write(pcm, 0, pcm.length);
                at.play();
            } catch (Throwable ex) {
                Log.e("KokoroTts", "Kokoro synthesis error: " + ex, ex);
                if (!stopped && fallback != null) fallback.run();
            }
        });
    }
}
