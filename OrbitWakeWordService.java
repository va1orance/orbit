package local.orbit;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.*;
import android.os.*;
import android.util.Log;
import com.k2fsa.sherpa.onnx.*;
import java.io.File;

/**
 * 100% On-Device Custom English Wake Word ("Hey Orbit" / "Okay Orbit" / "Hi Orbit").
 * Uses sherpa-onnx Zipformer 3.3M int8 on 1 thread with RMS energy gating so quiet rooms skip neural inference.
 */
public class OrbitWakeWordService extends Service {
    private static final String CHANNEL_ID = "orbit_wake_channel";
    private static volatile boolean running = false;
    private static volatile boolean pausedForStt = false;
    private Thread worker;
    private KeywordSpotter kws;

    public static boolean isRunning() { return running; }
    public static void pauseForStt(boolean p) { pausedForStt = p; }

    public static File modelDir(Context ctx) {
        File ext = ctx.getExternalFilesDir("kws");
        return ext != null ? ext : new File(ctx.getFilesDir(), "kws");
    }

    public static boolean isModelPresent(Context ctx) {
        File d = modelDir(ctx);
        return new File(d, "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx").exists()
            && new File(d, "orbit_keywords.txt").exists();
    }

    public static void start(Context ctx) {
        if (!isModelPresent(ctx)) return;
        Intent i = new Intent(ctx, OrbitWakeWordService.class);
        try { ctx.startForegroundService(i); } catch (Exception ignored) {}
    }

    public static void stop(Context ctx) {
        ctx.stopService(new Intent(ctx, OrbitWakeWordService.class));
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (running) return START_STICKY;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Orbit Wake Word", NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Notification notif = new Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Orbit listening for \"Hey Orbit\"")
            .setContentText("On-device low-power English wake word")
            .setSmallIcon(getApplicationInfo().icon)
            .setOngoing(true)
            .build();
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(2026, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(2026, notif);
            }
        } catch (Throwable t) {
            stopSelf();
            return START_NOT_STICKY;
        }

        running = true;
        worker = new Thread(this::listenLoop, "orbit-kws");
        worker.start();
        return START_STICKY;
    }

    private void listenLoop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        AudioRecord rec = null;
        OnlineStream stream = null;
        try {
            File d = modelDir(this);
            OnlineTransducerModelConfig tr = new OnlineTransducerModelConfig();
            tr.setEncoder(new File(d, "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx").getAbsolutePath());
            tr.setDecoder(new File(d, "decoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx").getAbsolutePath());
            tr.setJoiner(new File(d, "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx").getAbsolutePath());

            OnlineModelConfig omc = new OnlineModelConfig();
            omc.setTransducer(tr);
            omc.setTokens(new File(d, "tokens.txt").getAbsolutePath());
            omc.setNumThreads(1);
            omc.setDebug(false);
            omc.setProvider("cpu");

            FeatureConfig fc = new FeatureConfig();
            fc.setSampleRate(16000);
            fc.setFeatureDim(80);

            KeywordSpotterConfig cfg = new KeywordSpotterConfig();
            cfg.setFeatConfig(fc);
            cfg.setModelConfig(omc);
            cfg.setKeywordsFile(new File(d, "orbit_keywords.txt").getAbsolutePath());
            cfg.setKeywordsScore(2.0f);
            cfg.setKeywordsThreshold(0.15f);

            kws = new KeywordSpotter(null, cfg);
            stream = kws.createStream("");
            Log.i("OrbitKWS", "KeywordSpotter initialized cleanly");

            int sr = 16000;
            int chunk = 1600; // 100ms
            int minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            short[] sbuf = new short[chunk];
            float[][] preRoll = new float[3][chunk];
            int preIdx = 0;
            boolean inSpeech = false;
            long activeUntil = 0;

            while (running) {
                if (pausedForStt) {
                    if (rec != null) {
                        try { rec.stop(); rec.release(); } catch (Exception ignored) {}
                        rec = null;
                    }
                    inSpeech = false;
                    Thread.sleep(200);
                    continue;
                }
                if (rec == null) {
                    rec = new AudioRecord(MediaRecorder.AudioSource.MIC, sr,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(minBuf, chunk * 4));
                    if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                        rec.release(); rec = null;
                        Thread.sleep(1000);
                        continue;
                    }
                    rec.startRecording();
                }
                int n = rec.read(sbuf, 0, chunk);
                if (n < 0) {
                    Log.w("OrbitKWS", "AudioRecord read error " + n + ", recreating mic stream");
                    try { rec.stop(); rec.release(); } catch (Exception ignored) {}
                    rec = null;
                    inSpeech = false;
                    Thread.sleep(500);
                    continue;
                }
                if (n == 0) continue;

                float[] fbuf = new float[n];
                double sumSq = 0;
                for (int i = 0; i < n; i++) {
                    float v = sbuf[i] / 32768.0f;
                    fbuf[i] = v;
                    sumSq += v * v;
                }
                double rms = Math.sqrt(sumSq / n);
                long now = System.currentTimeMillis();
                if (rms > 0.0025) {
                    if (!inSpeech) {
                        inSpeech = true;
                        kws.reset(stream);
                        // Flush 300ms pre-roll so soft initial consonants ("H" in "Hey") are never clipped
                        for (int p = 0; p < 3; p++) {
                            stream.acceptWaveform(preRoll[(preIdx + p) % 3], sr);
                        }
                    }
                    activeUntil = now + 2200;
                }
                if (!inSpeech) {
                    if (n == chunk) {
                        System.arraycopy(fbuf, 0, preRoll[preIdx], 0, chunk);
                        preIdx = (preIdx + 1) % 3;
                    }
                    continue;
                }
                if (now > activeUntil) {
                    inSpeech = false;
                    kws.reset(stream);
                    continue;
                }

                stream.acceptWaveform(fbuf, sr);
                while (kws.isReady(stream)) kws.decode(stream);
                KeywordSpotterResult r = kws.getResult(stream);
                if (r != null && r.getKeyword() != null && !r.getKeyword().isEmpty()) {
                    Log.i("OrbitKWS", "WAKE SPOTTED: " + r.getKeyword());
                    kws.reset(stream);
                    inSpeech = false;
                    // Release mic cleanly before launching Orbit STT!
                    try { rec.stop(); rec.release(); } catch (Exception ignored) {}
                    rec = null;
                    pausedForStt = true;

                    boolean launchedViaAssist = OrbitAssistService.triggerAssistSession();
                    Log.i("OrbitKWS", "Launch via VoiceInteractionSession=" + launchedViaAssist);
                    if (launchedViaAssist) {
                        Thread.sleep(320);
                    }
                    if (!launchedViaAssist || !Main.mainForeground) {
                        Intent launch = new Intent(this, Main.class);
                        launch.setAction(Intent.ACTION_ASSIST);
                        launch.putExtra("orbit_voice", true);
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                        try { startActivity(launch); } catch (Throwable ignored) {}
                    }
                    Thread.sleep(4800);
                    pausedForStt = false;
                }
            }
        } catch (Throwable t) {
            Log.e("OrbitKWS", "KWS loop error: " + t.getMessage(), t);
        } finally {
            if (rec != null) {
                try { rec.stop(); rec.release(); } catch (Exception ignored) {}
            }
            if (stream != null) {
                try { stream.release(); } catch (Exception ignored) {}
            }
            if (kws != null) {
                try { kws.release(); } catch (Exception ignored) {}
                kws = null;
            }
            running = false;
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        if (worker != null) worker.interrupt();
        super.onDestroy();
    }
}
