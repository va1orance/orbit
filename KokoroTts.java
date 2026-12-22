package local.orbit;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.util.Log;
import com.k2fsa.sherpa.onnx.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/**
 * 100% On-Device Local Kokoro-82M (int8) TTS via sherpa-onnx.
 * Sentence-streamed playback + contraction/punctuation normalization for zero OOV skips.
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
    private static volatile boolean speaking = false;

    public static boolean isSpeaking() { return speaking; }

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
        mc.setNumThreads(6);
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
        speaking = false;
        AudioTrack t = track;
        track = null;
        if (t != null) {
            try { t.pause(); t.flush(); t.stop(); } catch (Exception ignored) {}
            try { t.release(); } catch (Exception ignored) {}
        }
    }

    /** Normalize markdown, quotes, and contractions so lexicon lookup doesn't skip words. */
    private static String normalizeForLexicon(String raw) {
        String s = raw
            .replace("\u2019", "'").replace("\u2018", "'")
            .replace("\u201c", " ").replace("\u201d", " ")
            .replace("\"", " ").replace("*", " ").replace("`", " ")
            .replace("#", " ").replace("_", " ").replace("(", " ").replace(")", " ");
        String[][] repl = {
            {"(?i)\\bwhat's\\b", "what is"}, {"(?i)\\bthat's\\b", "that is"},
            {"(?i)\\bthere's\\b", "there is"}, {"(?i)\\bhere's\\b", "here is"},
            {"(?i)\\bit's\\b", "it is"}, {"(?i)\\bhe's\\b", "he is"}, {"(?i)\\bshe's\\b", "she is"},
            {"(?i)\\blet's\\b", "let us"}, {"(?i)\\bwho's\\b", "who is"},
            {"(?i)\\bi'm\\b", "I am"}, {"(?i)\\byou're\\b", "you are"},
            {"(?i)\\bwe're\\b", "we are"}, {"(?i)\\bthey're\\b", "they are"},
            {"(?i)\\bi've\\b", "I have"}, {"(?i)\\byou've\\b", "you have"},
            {"(?i)\\bwe've\\b", "we have"}, {"(?i)\\bthey've\\b", "they have"},
            {"(?i)\\bi'll\\b", "I will"}, {"(?i)\\byou'll\\b", "you will"},
            {"(?i)\\bwe'll\\b", "we will"}, {"(?i)\\bthey'll\\b", "they will"},
            {"(?i)\\bi'd\\b", "I would"}, {"(?i)\\byou'd\\b", "you would"},
            {"(?i)\\bcan't\\b", "cannot"}, {"(?i)\\bwon't\\b", "will not"},
            {"(?i)\\bdon't\\b", "do not"}, {"(?i)\\bdoesn't\\b", "does not"},
            {"(?i)\\bdidn't\\b", "did not"}, {"(?i)\\bisn't\\b", "is not"},
            {"(?i)\\baren't\\b", "are not"}, {"(?i)\\bwasn't\\b", "was not"},
            {"(?i)\\bweren't\\b", "were not"}, {"(?i)\\bhaven't\\b", "have not"},
            {"(?i)\\bhasn't\\b", "has not"}, {"(?i)\\bwouldn't\\b", "would not"},
            {"(?i)\\bcouldn't\\b", "could not"}, {"(?i)\\bshouldn't\\b", "should not"},
            {"(?i)\\b's\\b", "s"}
        };
        for (String[] pair : repl) s = s.replaceAll(pair[0], pair[1]);
        s = s.replaceAll("\\s+", " ").trim();
        return s;
    }

    private static List<String> splitSentences(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("[^.!?\\n]+[.!?]?").matcher(text);
        StringBuilder cur = new StringBuilder();
        while (m.find()) {
            String part = m.group().trim();
            if (part.isEmpty()) continue;
            if (cur.length() > 0 && cur.length() + part.length() > 120) {
                out.add(cur.toString().trim());
                cur.setLength(0);
            }
            if (cur.length() > 0) cur.append(' ');
            cur.append(part);
            if (cur.length() >= 40) {
                out.add(cur.toString().trim());
                cur.setLength(0);
            }
        }
        if (cur.length() > 0) out.add(cur.toString().trim());
        return out;
    }

    public static void speak(Context ctx, int speakerId, String text, Runnable fallback) {
        if (text == null || text.trim().isEmpty()) return;
        if (!isModelPresent(ctx)) {
            if (fallback != null) fallback.run();
            return;
        }
        stop();
        stopped = false;
        final String trimmed = text.length() > 700 ? text.substring(0, 700) : text;
        final String clean = normalizeForLexicon(trimmed);
        final int sid = Math.max(0, Math.min(speakerId, VOICE_LABELS.length - 1));
        exec.execute(() -> {
            speaking = true;
            AudioTrack at = null;
            boolean playedAny = false;
            try {
                OfflineTts tts = ensureEngine(ctx);
                if (tts == null || stopped) {
                    if (!stopped && fallback != null) fallback.run();
                    return;
                }
                List<String> chunks = splitSentences(clean);
                for (String chunk : chunks) {
                    if (stopped) break;
                    long t0 = System.currentTimeMillis();
                    GeneratedAudio audio = tts.generate(chunk, sid, 1.08f);
                    if (stopped || audio == null || audio.getSamples() == null || audio.getSamples().length == 0) {
                        continue;
                    }
                    float[] samples = audio.getSamples();
                    int sr = audio.getSampleRate();
                    Log.i("KokoroTts", "Chunk (" + chunk.length() + "c) -> " + samples.length + " samples @" + sr + "Hz in " + (System.currentTimeMillis() - t0) + "ms");
                    short[] pcm = new short[samples.length];
                    for (int i = 0; i < samples.length; i++) {
                        float v = Math.max(-1f, Math.min(1f, samples[i]));
                        pcm[i] = (short) (v * 32767f);
                    }
                    if (at == null) {
                        int minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
                        at = new AudioTrack.Builder()
                            .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build())
                            .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sr)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build())
                            .setBufferSizeInBytes(Math.max(minBuf * 4, sr))
                            .setTransferMode(AudioTrack.MODE_STREAM)
                            .build();
                        if (stopped) { at.release(); return; }
                        track = at;
                        at.play();
                    }
                    at.write(pcm, 0, pcm.length);
                    playedAny = true;
                }
                if (!playedAny && !stopped && fallback != null) {
                    Log.w("KokoroTts", "No audio chunks generated, falling back");
                    fallback.run();
                }
            } catch (Throwable ex) {
                Log.e("KokoroTts", "Kokoro synthesis error: " + ex, ex);
                if (!playedAny && !stopped && fallback != null) fallback.run();
            } finally {
                speaking = false;
                if (at != null) {
                    try { at.stop(); } catch (Exception ignored) {}
                    try { at.release(); } catch (Exception ignored) {}
                    if (track == at) track = null;
                }
            }
        });
    }
}
