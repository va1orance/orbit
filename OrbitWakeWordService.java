package local.orbit;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.*;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.os.*;
import android.util.Log;
import com.k2fsa.sherpa.onnx.*;
import java.io.File;
import java.io.FileOutputStream;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * 100% On-Device Custom English Wake Word ("Hey Orbit" / "Okay Orbit") — v3.0.
 * Anti-False-Trigger & Bluetooth Upgrades:
 *  - Removed bare single-word "ORBIT" (which false-triggered on "bits", "4-bit", "qubits").
 *  - Attaches hardware AcousticEchoCanceler (AEC) + NoiseSuppressor to cancel phone speaker output.
 *  - Auto-pauses detection when media is actively playing on the phone's own internal loudspeaker
 *    (stays 100% active when audio is on Bluetooth earbuds or wired headphones!).
 *  - Supports Bluetooth headset mic wake-word capture (without degrading A2DP music playback).
 */
public class OrbitWakeWordService extends Service {
    private static final String CHANNEL_ID = "orbit_wake_channel";
    private static final String TAG = "OrbitKWS";
    private static volatile boolean running = false;
    private static volatile boolean pausedForStt = false;
    private static volatile boolean reloadRequested = false;
    private Thread worker;
    private KeywordSpotter kws;

    public static boolean isRunning() { return running; }
    public static void pauseForStt(boolean p) { pausedForStt = p; }
    public static void requestReload() { reloadRequested = true; }

    public static File modelDir(Context ctx) {
        File ext = ctx.getExternalFilesDir("kws");
        return ext != null ? ext : new File(ctx.getFilesDir(), "kws");
    }

    public static boolean isModelPresent(Context ctx) {
        File d = modelDir(ctx);
        return new File(d, "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx").exists()
            && new File(d, "tokens.txt").exists();
    }

    /** Writes strict two-word keywords (NEVER bare "ORBIT" which triggers on "bits"!). */
    public static File syncKeywordsFile(Context ctx, int sensitivity) {
        // sensitivity: 0 = Strict (0.38), 1 = Balanced (0.28), 2 = Sensitive (0.20)
        String thr = sensitivity == 0 ? "0.38" : (sensitivity == 2 ? "0.20" : "0.28");
        String okThr = sensitivity == 0 ? "0.35" : (sensitivity == 2 ? "0.18" : "0.26");
        String content =
            "▁HE Y ▁OR B IT :1.5 #" + thr + " @HEY_ORBIT\n" +
            "▁HE Y ▁O R B IT :1.5 #" + thr + " @HEY_ORBIT2\n" +
            "▁OKAY ▁OR B IT :1.5 #" + okThr + " @OKAY_ORBIT\n";
        File f = new File(modelDir(ctx), "orbit_keywords.txt");
        try {
            f.getParentFile().mkdirs();
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write(content.getBytes(UTF_8));
            }
        } catch (Exception ignored) {}
        return f;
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
        if (running) {
            reloadRequested = true;
            return START_STICKY;
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Orbit Wake Word", NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Notification notif = new Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Orbit listening for \"Hey Orbit\"")
            .setContentText("Echo-cancelled English wake word · BT ready")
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

    private KeywordSpotter initSpotter(int sensitivity) {
        File d = modelDir(this);
        File kwFile = syncKeywordsFile(this, sensitivity);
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
        cfg.setKeywordsFile(kwFile.getAbsolutePath());
        cfg.setKeywordsScore(1.5f);
        cfg.setKeywordsThreshold(sensitivity == 0 ? 0.38f : (sensitivity == 2 ? 0.20f : 0.28f));
        return new KeywordSpotter(null, cfg);
    }

    private void listenLoop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        AudioRecord rec = null;
        AcousticEchoCanceler aec = null;
        NoiseSuppressor ns = null;
        OnlineStream stream = null;
        boolean usingBtWakeMic = false;
        SharedPreferences prefs = getSharedPreferences("orbit", 0);
        int curSensitivity = prefs.getInt("wake_sensitivity", 1);

        try {
            kws = initSpotter(curSensitivity);
            stream = kws.createStream("");
            Log.i(TAG, "KeywordSpotter v3 initialized (sensitivity=" + curSensitivity + ", AEC=" + AcousticEchoCanceler.isAvailable() + ")");

            int sr = 16000;
            int chunk = 1600; // 100ms
            int minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            short[] sbuf = new short[chunk];
            float[][] preRoll = new float[3][chunk];
            int preIdx = 0;
            boolean inSpeech = false;
            long activeUntil = 0;
            long lastTriggerMs = 0;
            long lastSpeakerCheckMs = 0;
            boolean speakerBlocked = false;

            while (running) {
                if (reloadRequested) {
                    reloadRequested = false;
                    int nextSens = prefs.getInt("wake_sensitivity", 1);
                    if (nextSens != curSensitivity) {
                        curSensitivity = nextSens;
                        try { if (stream != null) stream.release(); } catch (Exception ignored) {}
                        try { if (kws != null) kws.release(); } catch (Exception ignored) {}
                        kws = initSpotter(curSensitivity);
                        stream = kws.createStream("");
                        Log.i(TAG, "Reloaded KWS sensitivity=" + curSensitivity);
                    }
                }

                boolean ignoreSpeaker = prefs.getBoolean("wake_ignore_speaker", true);
                boolean btWakePref = prefs.getBoolean("bt_wake_mic", false);
                long now = System.currentTimeMillis();

                // Check every 350ms whether phone loudspeaker is blasting media (YouTube/videos)
                if (now - lastSpeakerCheckMs > 350) {
                    lastSpeakerCheckMs = now;
                    speakerBlocked = ignoreSpeaker && BluetoothAudioHelper.isPlayingOnPhoneSpeaker(this);
                }

                if (pausedForStt || speakerBlocked || KokoroTts.isSpeaking()) {
                    if (rec != null) {
                        try { if (aec != null) aec.release(); } catch (Exception ignored) {}
                        try { if (ns != null) ns.release(); } catch (Exception ignored) {}
                        try { rec.stop(); rec.release(); } catch (Exception ignored) {}
                        aec = null; ns = null; rec = null;
                        if (usingBtWakeMic) {
                            BluetoothAudioHelper.stopBluetoothMic(this);
                            usingBtWakeMic = false;
                        }
                    }
                    if (inSpeech) {
                        inSpeech = false;
                        kws.reset(stream);
                    }
                    Thread.sleep(250);
                    continue;
                }

                if (rec == null) {
                    // Use VOICE_RECOGNITION so AEC can attach cleanly without degrading BT A2DP music
                    int src = MediaRecorder.AudioSource.VOICE_RECOGNITION;
                    AudioDeviceInfo btIn = null;
                    if (btWakePref && BluetoothAudioHelper.isBluetoothAudioConnected(this)) {
                        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                        // Only route BT SCO mic when A2DP media isn't playing, so stereo music stays hi-fi
                        if (am != null && !am.isMusicActive()) {
                            usingBtWakeMic = BluetoothAudioHelper.startBluetoothMic(this);
                            btIn = BluetoothAudioHelper.findBluetoothInputDevice(this);
                        }
                    }
                    rec = new AudioRecord(src, sr,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(minBuf, chunk * 4));
                    if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                        rec.release(); rec = null;
                        Thread.sleep(1000);
                        continue;
                    }
                    if (btIn != null) {
                        try { rec.setPreferredDevice(btIn); } catch (Throwable ignored) {}
                    }
                    int sid = rec.getAudioSessionId();
                    try {
                        if (AcousticEchoCanceler.isAvailable()) {
                            aec = AcousticEchoCanceler.create(sid);
                            if (aec != null) aec.setEnabled(true);
                        }
                        if (NoiseSuppressor.isAvailable()) {
                            ns = NoiseSuppressor.create(sid);
                            if (ns != null) ns.setEnabled(true);
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "AudioEffect attach skipped: " + t.getMessage());
                    }
                    rec.startRecording();
                }

                int n = rec.read(sbuf, 0, chunk);
                if (n < 0) {
                    Log.w(TAG, "AudioRecord read error " + n + ", recreating mic stream");
                    try { if (aec != null) aec.release(); } catch (Exception ignored) {}
                    try { if (ns != null) ns.release(); } catch (Exception ignored) {}
                    try { rec.stop(); rec.release(); } catch (Exception ignored) {}
                    aec = null; ns = null; rec = null;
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
                now = System.currentTimeMillis();
                // Slightly higher noise floor (0.0045) prevents distant background chatter / room echo
                if (rms > 0.0045) {
                    if (!inSpeech) {
                        inSpeech = true;
                        kws.reset(stream);
                        for (int p = 0; p < 3; p++) {
                            stream.acceptWaveform(preRoll[(preIdx + p) % 3], sr);
                        }
                    }
                    activeUntil = now + 2000;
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
                if (r != null && r.getKeyword() != null && !r.getKeyword().isEmpty() && (now - lastTriggerMs > 3000)) {
                    // Double-check speaker guard right at trigger time
                    if (ignoreSpeaker && BluetoothAudioHelper.isPlayingOnPhoneSpeaker(this)) {
                        Log.i(TAG, "Suppressed speaker-echo trigger: " + r.getKeyword());
                        kws.reset(stream);
                        inSpeech = false;
                        continue;
                    }
                    lastTriggerMs = now;
                    Log.i(TAG, "WAKE SPOTTED: " + r.getKeyword() + " (rms=" + String.format("%.4f", rms) + ")");
                    kws.reset(stream);
                    inSpeech = false;
                    try { if (aec != null) aec.release(); } catch (Exception ignored) {}
                    try { if (ns != null) ns.release(); } catch (Exception ignored) {}
                    try { rec.stop(); rec.release(); } catch (Exception ignored) {}
                    aec = null; ns = null; rec = null;
                    if (usingBtWakeMic) {
                        BluetoothAudioHelper.stopBluetoothMic(this);
                        usingBtWakeMic = false;
                    }
                    pausedForStt = true;

                    boolean launchedViaAssist = OrbitAssistService.triggerAssistSession();
                    Log.i(TAG, "Launch via VoiceInteractionSession=" + launchedViaAssist);
                    if (launchedViaAssist) {
                        Thread.sleep(320);
                    }
                    if (!launchedViaAssist || !Main.mainForeground) {
                        Intent launch = new Intent(this, Main.class);
                        launch.setAction(Intent.ACTION_ASSIST);
                        launch.putExtra("orbit_voice", true);
                        launch.putExtra("orbit_bt_trigger", BluetoothAudioHelper.isBluetoothAudioConnected(this));
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                            | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                        try { startActivity(launch); } catch (Throwable ignored) {}
                    }
                    Thread.sleep(4800);
                    pausedForStt = false;
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "KWS loop error: " + t.getMessage(), t);
        } finally {
            try { if (aec != null) aec.release(); } catch (Exception ignored) {}
            try { if (ns != null) ns.release(); } catch (Exception ignored) {}
            if (rec != null) {
                try { rec.stop(); rec.release(); } catch (Exception ignored) {}
            }
            if (usingBtWakeMic) BluetoothAudioHelper.stopBluetoothMic(this);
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
