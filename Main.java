package local.orbit;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.speech.*;
import android.speech.tts.TextToSpeech;
import android.text.*;
import android.text.style.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static java.nio.charset.StandardCharsets.UTF_8;

public class Main extends Activity {
    static { System.loadLibrary("orbit"); }
    native void stopNative();
    native String runNative(String dir, String dataDir, String path, byte[] prompt,
                            int mode, int threads, int context, int limit,
                            int gpuLayers, boolean flashAttn, boolean kvQ8,
                            boolean offloadKqv, boolean vkFp16, boolean specNgram, boolean test);

    static final ExecutorService worker = Executors.newSingleThreadExecutor();

    // Material Design 3 adaptive tonal palette (Light & Dark)
    boolean isDark;
    int cSurface, cSurfaceContainer, cSurfaceHigh, cCard, cPrimary, cOnPrimary;
    int cPrimaryContainer, cOnPrimaryContainer, cSecondaryContainer, cOnSurface, cOnSurfaceVar, cOutline;
    int cErrorBg, cOnError, cRipple, cCodeBg;

    final String[] modes = {"CPU", "Vulkan", "OpenCL", "Hexagon"};
    final String[] routeLabels = {"Hybrid (Auto)", "Local only", "Cloud only"};
    final String[] layerLabels = {"All", "24", "16", "8", "4"};
    final String[] wakeSensLabels = {"Strict (fewest false triggers)", "Balanced (recommended)", "Sensitive"};
    final String[] providerPresets = {
        "Keep current",
        "OpenRouter (API Key)",
        "Anthropic Direct (Claude API)",
        "OpenAI Direct (API Key)",
        "Google Gemini (API Key)",
        "Termux / Subscription CLI Bridge (Claude / Codex / Gemini)"
    };
    final int[] layerValues = {-1, 24, 16, 8, 4};

    SharedPreferences prefs;
    LinearLayout chat, root;
    ScrollView scroll;
    TextView status, model, routePill, answer, answerMeta;
    ImageView sendBtn, micBtn, settingsBtn;
    EditText input;
    int mode, threads, window, limit, gpuLayers, routeMode, kokoroSpeaker, wakeSensitivity;
    String history = "", path = "", name = "", crashedMode = "", currentChatId = UUID.randomUUID().toString(), pendingSpeech = "";
    String cloudUrl = "https://openrouter.ai/api/v1", cloudKey = "", cloudModel = "google/gemini-2.5-flash";
    String firecrawlKey = "", searxUrl = "", crawl4aiUrl = "", crawl4aiKey = "";
    List<CloudClient.Turn> turns = new ArrayList<>();
    AtomicBoolean cloudCancel = new AtomicBoolean(false);
    public static volatile boolean mainForeground = false;
    boolean busy, thinking, flashAttn, kvQ8, offloadKqv, vkFp16, specNgram, speakReplies, localWakeWord, xiaoaiBridge, wakeIgnoreSpeaker, wakeScreenOffSaver, btVoiceMic, btWakeMic, listening, voiceTurn, activeCloud, pendingVoiceLaunch;
    SpeechRecognizer recognizer;
    TextToSpeech tts;
    boolean ttsReady;
    volatile boolean stopped;
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    long last;
    float rate, ppRate;
    int tokens;

    void initPalette() {
        isDark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (isDark) {
            cSurface = 0xff0d1310;
            cSurfaceContainer = 0xff17201c;
            cSurfaceHigh = 0xff212c27;
            cCard = 0xff141b18;
            cPrimary = 0xff7cdab3;
            cOnPrimary = 0xff003827;
            cPrimaryContainer = 0xff0e4f3b;
            cOnPrimaryContainer = 0xffb8f0d4;
            cSecondaryContainer = 0xff1f312a;
            cOnSurface = 0xffe4eee9;
            cOnSurfaceVar = 0xff9bb0a6;
            cOutline = 0xff2d3d36;
            cErrorBg = 0xff4c1816;
            cOnError = 0xffffdad6;
            cRipple = 0x337cdab3;
            cCodeBg = 0xff22302a;
        } else {
            cSurface = 0xfff5faf7;
            cSurfaceContainer = 0xffe9f2ec;
            cSurfaceHigh = 0xffdce8e0;
            cCard = 0xffffffff;
            cPrimary = 0xff14684d;
            cOnPrimary = 0xffffffff;
            cPrimaryContainer = 0xffbdf0d7;
            cOnPrimaryContainer = 0xff042117;
            cSecondaryContainer = 0xffd5ebe0;
            cOnSurface = 0xff141d19;
            cOnSurfaceVar = 0xff4a5f56;
            cOutline = 0xffcddcd2;
            cErrorBg = 0xfffce8e6;
            cOnError = 0xff8c1d18;
            cRipple = 0x2214684d;
            cCodeBg = 0xffe5efe8;
        }
    }

    int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    Drawable shape(int fill, int stroke, int radiusDp, boolean ripple) {
        GradientDrawable b = new GradientDrawable();
        b.setColor(fill);
        b.setCornerRadius(dp(radiusDp));
        if (stroke != 0) b.setStroke(dp(1), stroke);
        if (!ripple) return b;
        return new RippleDrawable(ColorStateList.valueOf(cRipple), b, b);
    }

    GradientDrawable bubbleShape(int fill, int stroke, boolean user) {
        GradientDrawable b = new GradientDrawable();
        b.setColor(fill);
        float r = dp(22), tail = dp(6);
        b.setCornerRadii(user
            ? new float[]{r, r, r, r, tail, tail, r, r}
            : new float[]{r, r, r, r, r, r, tail, tail});
        if (stroke != 0) b.setStroke(dp(1), stroke);
        return b;
    }

    LinearLayout line(boolean row) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(row ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        l.setGravity(row ? Gravity.CENTER_VERTICAL : Gravity.START);
        return l;
    }

    TextView text(String label, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        t.setLineSpacing(dp(3), 1.08f);
        return t;
    }

    int resId(String name) {
        return getResources().getIdentifier(name, "drawable", getPackageName());
    }

    ImageView iconBtn(String iconName, int bgColor, int tintColor, int sizeDp, Runnable action) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(resId(iconName));
        iv.setColorFilter(tintColor, PorterDuff.Mode.SRC_IN);
        iv.setBackground(shape(bgColor, 0, sizeDp / 2, true));
        int pad = dp(sizeDp / 4);
        iv.setPadding(pad, pad, pad, pad);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        iv.setOnClickListener(v -> { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); action.run(); });
        return iv;
    }

    void animateIn(View v) {
        v.setAlpha(0f);
        v.setTranslationY(dp(8));
        v.animate().alpha(1f).translationY(0f).setDuration(190).start();
    }

    TextView chip(String label, int fill, int fg, int stroke, Runnable action) {
        TextView t = text(label, 13, fg, true);
        t.setBackground(shape(fill, stroke, 20, true));
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(15), dp(9), dp(15), dp(9));
        t.setMinHeight(dp(40));
        t.setOnClickListener(v -> { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); action.run(); });
        return t;
    }

    LinearLayout actionCard(String title, String subtitle, Runnable action) {
        LinearLayout c = line(false);
        c.setBackground(shape(cCard, cOutline, 18, true));
        c.setPadding(dp(14), dp(12), dp(14), dp(12));
        c.setElevation(dp(1));
        c.addView(text(title, 14, cOnSurface, true));
        gap(c, 3);
        c.addView(text(subtitle, 12, cOnSurfaceVar, false));
        c.setOnClickListener(v -> { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); action.run(); });
        return c;
    }

    /** Lightweight Markdown renderer for bold, inline code, headings, and bullets. */
    CharSequence renderMarkdown(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        SpannableStringBuilder sb = new SpannableStringBuilder();
        String[] lines = raw.split("\n", -1);
        for (int li = 0; li < lines.length; li++) {
            String ln = lines[li];
            boolean isHeading = false;
            if (ln.startsWith("### ")) { ln = ln.substring(4); isHeading = true; }
            else if (ln.startsWith("## ")) { ln = ln.substring(3); isHeading = true; }
            else if (ln.startsWith("# ")) { ln = ln.substring(2); isHeading = true; }
            else if (ln.startsWith("- ") || ln.startsWith("* ")) { ln = "•  " + ln.substring(2); }

            int lineStart = sb.length();
            int i = 0;
            while (i < ln.length()) {
                if (i + 1 < ln.length() && ln.charAt(i) == '*' && ln.charAt(i + 1) == '*') {
                    int end = ln.indexOf("**", i + 2);
                    if (end > i + 2) {
                        int s = sb.length();
                        sb.append(ln.substring(i + 2, end));
                        sb.setSpan(new StyleSpan(Typeface.BOLD), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        i = end + 2;
                        continue;
                    }
                }
                if (ln.charAt(i) == '`') {
                    int end = ln.indexOf('`', i + 1);
                    if (end > i + 1) {
                        int s = sb.length();
                        sb.append(ln.substring(i + 1, end));
                        sb.setSpan(new TypefaceSpan("monospace"), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        sb.setSpan(new BackgroundColorSpan(cCodeBg), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        i = end + 1;
                        continue;
                    }
                }
                sb.append(ln.charAt(i++));
            }
            if (isHeading) {
                sb.setSpan(new StyleSpan(Typeface.BOLD), lineStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new RelativeSizeSpan(1.08f), lineStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (li + 1 < lines.length) sb.append('\n');
        }
        return sb;
    }

    void gap(LinearLayout l, int n) { l.addView(new View(this), dp(n), dp(n)); }
    void fill(LinearLayout row, View v) { row.addView(v, new LinearLayout.LayoutParams(0, -2, 1)); }
    void bottom() { scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN)); }
    void note(String msg) { Toast.makeText(this, msg, Toast.LENGTH_LONG).show(); }

    /** Automatically selects the fastest verified backend & flags for each model family. */
    String autoOptimizeForModel(String label) {
        String low = label == null ? "" : label.toLowerCase(Locale.US);
        if (low.contains("bonsai") || low.contains("q1_0") || low.contains("q2_0")) {
            mode = 2; // OpenCL (DP4A=0 + FA=OFF: 38.7 tok/s on 2B, 12.3 tok/s on 9B)
            gpuLayers = -1;
            threads = 6;
            flashAttn = false;
            offloadKqv = true;
            thinking = false;
        } else if ((low.contains("lfm3") || low.contains("qwen3.5") || low.contains("qwen35")) && low.contains("q4_0")) {
            mode = 3; // Hexagon HTP NPU turbo (36.2 tok/s LFM3-1.7B, 30.3 tok/s Qwen3.5-2B, 1000+ tok/s prefill, ultra-low power!)
            gpuLayers = -1;
            threads = 6;
            flashAttn = true;
            offloadKqv = true;
            thinking = false;
        } else if (low.contains("lfm")) {
            mode = 0; // CPU 6T (LFM2.5 hybrid conv)
            gpuLayers = -1;
            threads = 6;
            flashAttn = false;
            offloadKqv = false;
            thinking = false;
        } else if (low.contains("nanbeige")) {
            mode = 0;
            gpuLayers = -1;
            threads = 6;
            flashAttn = true;
            offloadKqv = false;
            thinking = false;
        } else {
            mode = 0;
            gpuLayers = -1;
            threads = 6;
            flashAttn = true;
            offloadKqv = false;
            thinking = false;
        }
        prefs.edit()
            .putInt("mode", mode)
            .putInt("ngl", gpuLayers)
            .putInt("threads", threads)
            .putBoolean("fa", flashAttn)
            .putBoolean("kqv", offloadKqv)
            .putBoolean("think", thinking)
            .apply();
        return "Auto-tuned: " + modes[mode] + " · " + threads + "T" + (flashAttn ? " · FA" : "");
    }

    @Override public void onCreate(Bundle state) {
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(state);
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        initPalette();
        prefs = getSharedPreferences("orbit", 0);
        path = prefs.getString("file", "");
        name = prefs.getString("name", "");
        mode = prefs.getInt("mode", 2);
        threads = prefs.getInt("threads", 6);
        window = prefs.getInt("ctx", 4096);
        limit = prefs.getInt("limit", 512);
        gpuLayers = prefs.getInt("ngl", -1);
        routeMode = prefs.getInt("route", 0);
        cloudUrl = prefs.getString("cloud_url", "https://openrouter.ai/api/v1");
        cloudKey = SecurePrefs.getSecret(prefs, "cloud_key");
        cloudModel = prefs.getString("cloud_model", "google/gemini-2.5-flash");
        firecrawlKey = SecurePrefs.getSecret(prefs, "firecrawl_key");
        searxUrl = prefs.getString("searx_url", "");
        crawl4aiUrl = prefs.getString("crawl4ai_url", "");
        crawl4aiKey = SecurePrefs.getSecret(prefs, "crawl4ai_key");
        kokoroSpeaker = prefs.getInt("kokoro_speaker", 1); // af_bella
        wakeSensitivity = prefs.getInt("wake_sensitivity", 1);
        thinking = prefs.getBoolean("think", false);
        flashAttn = prefs.getBoolean("fa", false);
        kvQ8 = prefs.getBoolean("kvq8", false);
        offloadKqv = prefs.getBoolean("kqv", true);
        vkFp16 = prefs.getBoolean("vkfp16", false);
        specNgram = prefs.getBoolean("spec_ngram", false);
        speakReplies = prefs.getBoolean("tts", true);
        localWakeWord = prefs.getBoolean("local_wake_word", true);
        xiaoaiBridge = prefs.getBoolean("xiaoai_bridge", false);
        wakeIgnoreSpeaker = prefs.getBoolean("wake_ignore_speaker", true);
        wakeScreenOffSaver = prefs.getBoolean("wake_screen_off_saver", true);
        btVoiceMic = prefs.getBoolean("bt_voice_mic", true);
        btWakeMic = prefs.getBoolean("bt_wake_mic", false);
        if (localWakeWord && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            OrbitWakeWordService.start(this);
        }
        tts = new TextToSpeech(this, st -> {
            ttsReady = (st == TextToSpeech.SUCCESS);
            if (ttsReady) {
                tts.setLanguage(Locale.getDefault());
                if (!pendingSpeech.isEmpty()) {
                    String s = pendingSpeech;
                    pendingSpeech = "";
                    tts.speak(s, TextToSpeech.QUEUE_FLUSH, null, "orbit");
                }
            }
        });
        worker.execute(() -> AbilityEngine.syncAgentMd(this));

        if (path.isEmpty()) {
            File[] cachedModels = listCachedModels();
            if (cachedModels.length > 0) {
                File first = cachedModels[0];
                path = first.getAbsolutePath();
                name = first.getName();
                prefs.edit().putString("file", path).putString("name", name).apply();
                autoOptimizeForModel(name);
            }
        }
        if (prefs.getBoolean("running", false)) {
            int prev = prefs.getInt("mode", 0);
            crashedMode = modes[prev >= 0 && prev < modes.length ? prev : 0];
            mode = 0;
            prefs.edit().putInt("mode", 0).putBoolean("running", false).apply();
        }

        getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        root = line(false);
        root.setBackgroundColor(cSurface);
        root.setOnApplyWindowInsetsListener((v, i) -> {
            Insets a = i.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout());
            v.setPadding(a.left + dp(16), a.top + dp(10), a.right + dp(16), a.bottom + dp(12));
            return i;
        });

        // Material 3 Expressive Top App Bar with crisp vector icon buttons
        LinearLayout head = line(true);
        ImageView logo = new ImageView(this);
        logo.setImageResource(getApplicationInfo().icon);
        head.addView(logo, dp(36), dp(36));
        gap(head, 10);

        LinearLayout titleBox = line(false);
        titleBox.addView(text("Orbit", 22, cOnSurface, true));
        routePill = text("", 11, cPrimary, true);
        titleBox.addView(routePill);
        fill(head, titleBox);

        head.addView(iconBtn("ic_history", cSurfaceContainer, cOnSurface, 40, this::showHistory));
        gap(head, 6);
        head.addView(iconBtn("ic_bolt", cSurfaceContainer, cPrimary, 40, this::showAbilities));
        gap(head, 6);
        head.addView(iconBtn("ic_add", cSurfaceContainer, cOnSurface, 40, () -> { if (!busy) reset(); }));
        gap(head, 6);
        settingsBtn = iconBtn("ic_tune", cPrimaryContainer, cOnPrimaryContainer, 40, this::tune);
        head.addView(settingsBtn);
        root.addView(head);
        gap(root, 12);

        // Material 3 Outlined Model Selector Card
        model = text("", 13, cOnSurface, true);
        model.setSingleLine();
        model.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        model.setBackground(shape(cCard, cOutline, 16, true));
        model.setPadding(dp(16), dp(11), dp(16), dp(11));
        model.setElevation(dp(1));
        model.setOnClickListener(v -> pick());
        root.addView(model, -1, -2);
        gap(root, 4);

        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        chat = line(false);
        chat.setPadding(0, dp(4), 0, dp(8));
        scroll.addView(chat, -1, -2);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        status = text("", 12, cOnSurfaceVar, true);
        status.setPadding(dp(8), dp(2), dp(8), dp(6));
        root.addView(status);

        // Material 3 Floating Pill Composer Bar with Vector Mic & Send/Stop Icons
        LinearLayout bar = line(true);
        bar.setBackground(shape(cSurfaceContainer, cOutline, 28, false));
        bar.setPadding(dp(16), dp(6), dp(6), dp(6));
        bar.setElevation(dp(3));
        // Prevent Bitwarden / Android Autofill from hijacking focus on the composer box!
        root.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        root.setFocusable(true);
        root.setFocusableInTouchMode(true);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        input = new EditText(this);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setAutofillHints((String[]) null);
        input.setBackground(null);
        input.setTextColor(cOnSurface);
        input.setHintTextColor(cOnSurfaceVar);
        input.setTextSize(16);
        input.setHint("Ask Orbit or control your phone…");
        input.setMaxLines(5);
        input.setPadding(dp(2), dp(6), dp(6), dp(6));
        fill(bar, input);

        micBtn = iconBtn("ic_mic", cSurfaceHigh, cOnSurface, 42, this::toggleVoice);
        bar.addView(micBtn);
        gap(bar, 6);

        sendBtn = iconBtn("ic_send", cPrimary, cOnPrimary, 42, () -> {
            if (busy) {
                stopped = true;
                cloudCancel.set(true);
                stopNative();
                status.setText("Stopping…");
            } else {
                start(false);
            }
        });
        bar.addView(sendBtn);
        root.addView(bar);

        setContentView(root);
        root.requestFocus();
        if (!isDark) {
            getWindow().getInsetsController().setSystemBarsAppearance(
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        } else {
            getWindow().getInsetsController().setSystemBarsAppearance(
                0,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        }
        reset();
        handleAssistIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleAssistIntent(intent);
    }

    @Override protected void onResume() {
        super.onResume();
        mainForeground = true;
        if (pendingVoiceLaunch && !busy && !listening) {
            root.postDelayed(() -> {
                if (pendingVoiceLaunch && !busy && !listening) {
                    pendingVoiceLaunch = false;
                    startVoice();
                }
            }, 260);
        }
    }

    @Override protected void onPause() {
        mainForeground = false;
        super.onPause();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && pendingVoiceLaunch && !busy && !listening) {
            pendingVoiceLaunch = false;
            root.postDelayed(() -> {
                if (!busy && !listening) startVoice();
            }, 120);
        }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int kc = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_DOWN
            && (kc == KeyEvent.KEYCODE_VOICE_ASSIST || kc == KeyEvent.KEYCODE_HEADSETHOOK)) {
            if (!listening) {
                if (busy) { stopped = true; cloudCancel.set(true); stopNative(); }
                root.postDelayed(this::startVoice, 120);
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    void handleAssistIntent(Intent intent) {
        if (intent == null) return;
        String autoPrompt = intent.getStringExtra("orbit_prompt");
        if (autoPrompt != null && !autoPrompt.trim().isEmpty()) {
            // Security: require Orbit's internal 256-bit IPC token so third-party apps cannot inject prompts
            String tok = intent.getStringExtra("orbit_internal_token");
            String expected = SecurePrefs.getInternalToken(this);
            intent.removeExtra("orbit_prompt");
            intent.removeExtra("orbit_cloud");
            intent.removeExtra("orbit_internal_token");
            if (tok == null || !tok.equals(expected)) {
                return;
            }
            boolean forceCloud = intent.getBooleanExtra("orbit_cloud", false);
            final String fp = autoPrompt.trim();
            root.postDelayed(() -> {
                if (!busy) startWithPrompt(false, fp, forceCloud);
            }, 250);
            return;
        }
        String act = intent.getAction();
        boolean assist = Intent.ACTION_ASSIST.equals(act)
            || Intent.ACTION_VOICE_COMMAND.equals(act)
            || "android.speech.action.VOICE_SEARCH_HANDS_FREE".equals(act)
            || intent.getBooleanExtra("orbit_voice", false);
        if (assist) {
            intent.removeExtra("orbit_voice");
            if (busy) {
                stopped = true;
                cloudCancel.set(true);
                stopNative();
            }
            if (hasWindowFocus() || mainForeground) {
                root.postDelayed(() -> {
                    if (!listening) startVoice();
                }, 140);
            } else {
                pendingVoiceLaunch = true;
            }
        }
    }

    void toggleVoice() {
        if (busy) return;
        if (listening) stopVoice();
        else startVoice();
    }

    void stopVoice() {
        listening = false;
        BluetoothAudioHelper.stopBluetoothMic(this);
        OrbitWakeWordService.pauseForStt(false);
        if (recognizer != null) {
            try { recognizer.stopListening(); recognizer.cancel(); } catch (Exception ignored) {}
        }
        if (micBtn != null) {
            micBtn.setBackground(shape(cSurfaceHigh, 0, 21, true));
            micBtn.setColorFilter(cOnSurface, PorterDuff.Mode.SRC_IN);
        }
        status.setText(profile());
    }

    void destroyRecognizer() {
        if (recognizer != null) {
            try { recognizer.cancel(); recognizer.destroy(); } catch (Exception ignored) {}
            recognizer = null;
        }
    }

    void launchVoiceActivityFallback() {
        try {
            Intent ri = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            ri.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            ri.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag());
            ri.putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to Orbit…");
            startActivityForResult(ri, 3);
        } catch (Exception ex) {
            note("Voice input unavailable: " + ex.getMessage());
        }
    }

    void speakOut(String text) {
        String spoken = cleanForSpeech(text);
        if (spoken.isEmpty()) return;
        Runnable googleFallback = () -> runOnUiThread(() -> {
            if (ttsReady && tts != null) {
                tts.speak(spoken, TextToSpeech.QUEUE_FLUSH, null, "orbit");
            } else {
                pendingSpeech = spoken;
            }
        });
        if (KokoroTts.isModelPresent(this)) {
            KokoroTts.speak(this, kokoroSpeaker, spoken, googleFallback);
        } else {
            googleFallback.run();
        }
    }

    void startVoice() {
        if (path.isEmpty() && !hasCloud()) { note("Import a GGUF model or configure Cloud in Tune"); return; }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 2);
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            launchVoiceActivityFallback();
            return;
        }
        if (tts != null) tts.stop();
        KokoroTts.stop();
        OrbitWakeWordService.pauseForStt(true);
        boolean btUsed = false;
        if (btVoiceMic && BluetoothAudioHelper.isBluetoothAudioConnected(this)) {
            btUsed = BluetoothAudioHelper.startBluetoothMic(this);
        }
        destroyRecognizer();
        ComponentName googleStt = new ComponentName(
            "com.google.android.tts",
            "com.google.android.apps.speech.tts.googletts.service.GoogleTTSRecognitionService");
        try {
            getPackageManager().getServiceInfo(googleStt, 0);
            recognizer = SpeechRecognizer.createSpeechRecognizer(this, googleStt);
        } catch (Exception ignored) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
        }
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle params) { status.setText("Listening…"); }
            @Override public void onBeginningOfSpeech() {}
            @Override public void onRmsChanged(float rmsdB) {
                if (!listening) return;
                int bars = rmsdB > 7 ? 4 : rmsdB > 4 ? 3 : rmsdB > 1.5f ? 2 : 1;
                String dots = bars == 4 ? "●●●●" : bars == 3 ? "●●●○" : bars == 2 ? "●●○○" : "●○○○";
                status.setText("Listening  " + dots);
            }
            @Override public void onBufferReceived(byte[] buffer) {}
            @Override public void onEndOfSpeech() { status.setText("Transcribing…"); }
            @Override public void onError(int error) {
                stopVoice();
                destroyRecognizer();
                if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) return;
                if (error == SpeechRecognizer.ERROR_CLIENT
                    || error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
                    || error == SpeechRecognizer.ERROR_SERVER_DISCONNECTED
                    || error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    launchVoiceActivityFallback();
                    return;
                }
                String msg = error == SpeechRecognizer.ERROR_AUDIO ? "Mic busy or unavailable"
                    : error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ? "Voice network error — check connection or offline speech pack"
                    : "Voice error (" + error + ")";
                status.setText(msg);
                note(msg);
            }
            @Override public void onResults(Bundle results) {
                stopVoice();
                destroyRecognizer();
                ArrayList<String> list = results != null ? results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) : null;
                if (list != null && !list.isEmpty() && !list.get(0).trim().isEmpty()) {
                    input.setText(list.get(0).trim());
                    voiceTurn = true;
                    start(false);
                }
            }
            @Override public void onPartialResults(Bundle partial) {
                ArrayList<String> list = partial != null ? partial.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) : null;
                if (list != null && !list.isEmpty()) input.setText(list.get(0));
            }
            @Override public void onEvent(int eventType, Bundle params) {}
        });
        listening = true;
        micBtn.setBackground(shape(cPrimary, 0, 21, true));
        micBtn.setColorFilter(cOnPrimary, PorterDuff.Mode.SRC_IN);
        status.setText(btUsed ? "Listening (Bluetooth)  ●○○○" : "Listening  ●○○○");
        Intent ri = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        ri.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        ri.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        ri.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag());
        ri.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        try {
            recognizer.startListening(ri);
        } catch (Exception ex) {
            stopVoice();
            destroyRecognizer();
            launchVoiceActivityFallback();
        }
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == 2 && res.length > 0 && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) startVoice();
    }

    String layerTag() {
        if (mode == 0) return "";
        return " (" + (gpuLayers < 0 ? "all" : gpuLayers + "L") + ")";
    }

    boolean hasCloud() {
        return !cloudUrl.trim().isEmpty() && !cloudKey.trim().isEmpty() && !cloudModel.trim().isEmpty();
    }

    String shortCloudModel() {
        int slash = cloudModel.lastIndexOf('/');
        return slash >= 0 && slash + 1 < cloudModel.length() ? cloudModel.substring(slash + 1) : cloudModel;
    }

    String profile() {
        String r = routeMode == 2 ? ("Cloud · " + shortCloudModel())
                 : (routeMode == 0 && hasCloud() ? "Hybrid · " + modes[mode] + layerTag() : modes[mode] + layerTag());
        if (routeMode == 2) return r;
        return r + " · " + threads + "T · " + window + " ctx" + (flashAttn ? " · FA" : "") + (kvQ8 ? " · Q8" : "");
    }

    void refreshChrome() {
        model.setText(path.isEmpty() ? "+  Import a GGUF model" : name + "   ▾");
        String btTag = BluetoothAudioHelper.isBluetoothAudioConnected(this) ? "  ·  BT" : "";
        routePill.setText((routeMode == 2 ? "CLOUD AGENT  ·  v3.1" : (hasCloud() && routeMode == 0 ? "HYBRID AGENT OS  ·  v3.1" : "ON-DEVICE AGENT  ·  v3.1")) + btTag);
        status.setText(profile());
    }

    void reset() {
        history = "";
        turns.clear();
        currentChatId = UUID.randomUUID().toString();
        chat.removeAllViews();
        gap(chat, 14);
        refreshChrome();
        if (!OrbitAutomationService.isRunning()) {
            LinearLayout warn = line(false);
            warn.setBackground(shape(cErrorBg, 0, 18, false));
            warn.setPadding(dp(14), dp(12), dp(14), dp(12));
            warn.addView(text("Native Automation paused — screen watching & UI taps disabled.", 13, cOnError, true));
            gap(warn, 6);
            warn.addView(chip("Re-enable in Accessibility", cCard, cOnError, 0, () ->
                startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))));
            chat.addView(warn, -1, -2);
            gap(chat, 12);
        }

        if (!crashedMode.isEmpty()) {
            LinearLayout banner = line(false);
            banner.setBackground(shape(cErrorBg, 0, 18, false));
            banner.setPadding(dp(16), dp(14), dp(16), dp(14));
            banner.addView(text(crashedMode + " crashed on the last run. Returned to CPU.", 14, cOnError, true));
            gap(banner, 8);
            banner.addView(chip("View crash log", cCard, cOnError, 0, this::showLog));
            chat.addView(banner, -1, -2);
            gap(chat, 16);
        }

        // Material 3 Expressive Hero
        LinearLayout hero = line(false);
        hero.setPadding(dp(4), dp(6), dp(4), dp(4));
        hero.addView(text((path.isEmpty() && !hasCloud()) ? "Your model.\nYour phone." : "Orbit Agent OS", 32, cOnSurface, true));
        gap(hero, 6);
        hero.addView(text((path.isEmpty() && !hasCloud())
            ? "Import a local GGUF model or connect OpenRouter in Tune to start."
            : "Web research, browser reading, persistent memory, modular skills, schedules, and live screen automation.", 14, cOnSurfaceVar, false));
        chat.addView(hero, -1, -2);
        gap(chat, 16);

        if (path.isEmpty() && !hasCloud()) {
            LinearLayout row = line(true);
            row.addView(chip("Choose model", cPrimaryContainer, cOnPrimaryContainer, 0, this::pick));
            gap(row, 10);
            row.addView(chip("Cloud setup", cCard, cOnSurface, cOutline, this::tune));
            chat.addView(row);
        } else {
            // 2x2 Material 3 Quick-Action Card Grid (Hermes / OpenClaw for Android)
            LinearLayout g1 = line(true);
            fill(g1, actionCard("Web Research", "Search & read pages as MD", () -> {
                input.setText("Research the latest ");
                input.setSelection(input.length());
                input.requestFocus();
            }));
            gap(g1, 10);
            fill(g1, actionCard("Morning Brief", "Time, battery, weather & news", () -> {
                input.setText("Give me my morning briefing");
                start(false);
            }));
            chat.addView(g1, -1, -2);
            gap(chat, 10);

            LinearLayout g2 = line(true);
            fill(g2, actionCard("Play Music", "Spotify Liked Songs & tracks", () -> {
                input.setText("Play a song from my liked songs");
                start(false);
            }));
            gap(g2, 10);
            fill(g2, actionCard("Teach Skill", "Create SKILL.md or macro", () -> {
                input.setText("Create a new skill to ");
                input.setSelection(input.length());
                input.requestFocus();
            }));
            chat.addView(g2, -1, -2);
            gap(chat, 14);

            LinearLayout pills = line(true);
            pills.addView(chip("Agent Hub", cPrimaryContainer, cOnPrimaryContainer, 0, this::showAbilities));
            gap(pills, 8);
            pills.addView(chip("History (" + ChatStore.listAll(this).size() + ")", cSecondaryContainer, cOnPrimaryContainer, 0, this::showHistory));
            gap(pills, 8);
            pills.addView(chip("AGENT.md", cSurfaceContainer, cOnSurface, cOutline, this::showAgentMd));
            chat.addView(pills);
        }
    }

    void showAgentMd() {
        AbilityEngine.syncAgentMd(this);
        String content = AbilityEngine.readAgentMd(this);
        EditText et = new EditText(this);
        et.setText(content);
        et.setTextSize(12);
        et.setTextColor(cOnSurface);
        et.setTypeface(Typeface.MONOSPACE);
        et.setPadding(dp(16), dp(12), dp(16), dp(12));
        ScrollView sv = new ScrollView(this);
        sv.addView(et);
        new AlertDialog.Builder(this)
            .setTitle("AGENT.md Playbook")
            .setView(sv)
            .setPositiveButton("Save", (a, b) -> {
                try (FileOutputStream fos = new FileOutputStream(AbilityEngine.agentMdFile(this))) {
                    fos.write(et.getText().toString().getBytes(UTF_8));
                    note("Saved AGENT.md");
                } catch (Exception ex) { note("Save failed: " + ex.getMessage()); }
            })
            .setNeutralButton("Refresh", (a, b) -> {
                AbilityEngine.syncAgentMd(this);
                note("Refreshed AGENT.md from installed apps & abilities");
            })
            .setNegativeButton("Close", null)
            .show();
    }

    File logFile() {
        File ext = getExternalFilesDir(null);
        return new File(ext != null ? ext : getFilesDir(), "orbit.log");
    }

    String readLog() {
        File f = logFile();
        if (!f.exists() || f.length() == 0) return "No engine log recorded yet.";
        try {
            long len = f.length();
            long skip = Math.max(0, len - 24000);
            try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
                raf.seek(skip);
                byte[] buf = new byte[(int) (len - skip)];
                raf.readFully(buf);
                return (skip > 0 ? "… (truncated)\n" : "") + new String(buf, UTF_8);
            }
        } catch (Exception ex) {
            return "Failed to read log: " + ex.getMessage();
        }
    }

    void showLog() {
        String content = readLog();
        TextView tv = new TextView(this);
        tv.setText(content);
        tv.setTextSize(11);
        tv.setTextColor(cOnSurface);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(16), dp(12), dp(16), dp(12));
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this)
            .setTitle("Engine Log")
            .setView(sv)
            .setPositiveButton("Copy", (a, b) -> {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("Orbit Log", content));
                    note("Log copied to clipboard");
                }
            })
            .setNegativeButton("Close", null)
            .show();
    }

    void lock(boolean b) {
        busy = b;
        sendBtn.setImageResource(resId(b ? "ic_stop" : "ic_send"));
        sendBtn.setBackground(shape(b ? cErrorBg : cPrimary, 0, 21, true));
        sendBtn.setColorFilter(b ? cOnError : cOnPrimary, PorterDuff.Mode.SRC_IN);
        if (micBtn != null) micBtn.setEnabled(!b);
        model.setEnabled(!b);
        settingsBtn.setEnabled(!b);
        root.setKeepScreenOn(b);
    }

    File modelsDir() {
        File ext = getExternalFilesDir("models");
        File d = ext != null ? ext : new File(getFilesDir(), "models");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    File[] listCachedModels() {
        File[] files = modelsDir().listFiles((dir, n) -> n.toLowerCase(Locale.US).endsWith(".gguf"));
        if (files == null) return new File[0];
        Arrays.sort(files, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return files;
    }

    String cleanForSpeech(String s) {
        if (s == null) return "";
        return s.replaceAll("(?s)<think>.*?</think>", "")
                .replaceAll("[*`#_~>]+", "")
                .replaceAll("https?://\\S+", "")
                .replaceAll("\\s+", " ")
                .trim();
    }

    void importGgufFromPicker() {
        if (!busy) startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 1);
    }

    void pick() {
        if (busy) return;
        File[] cached = listCachedModels();
        if (cached.length == 0) {
            importGgufFromPicker();
            return;
        }
        LinearLayout l = line(false);
        l.setPadding(dp(20), dp(12), dp(20), dp(12));
        l.addView(text("Cached models (" + cached.length + ") — tap to switch & auto-tune instantly:", 12, cOnSurfaceVar, false));
        gap(l, 10);
        final AlertDialog[] holder = new AlertDialog[1];
        for (File f : cached) {
            boolean active = f.getAbsolutePath().equals(path);
            LinearLayout card = line(false);
            card.setBackground(shape(active ? cSecondaryContainer : cSurfaceContainer, active ? cPrimary : cOutline, 16, true));
            card.setPadding(dp(14), dp(12), dp(14), dp(12));
            String sz = String.format(Locale.US, "%.2f GB", f.length() / (1024.0 * 1024.0 * 1024.0));
            card.addView(text((active ? "✓  " : "") + f.getName(), 14, active ? cOnPrimaryContainer : cOnSurface, true));
            card.addView(text(sz + (active ? "  ·  Active" : "  ·  Tap to activate"), 12, cOnSurfaceVar, false));
            card.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                path = f.getAbsolutePath();
                name = f.getName();
                prefs.edit().putString("file", path).putString("name", name).apply();
                String tuned = autoOptimizeForModel(name);
                if (holder[0] != null) holder[0].dismiss();
                reset();
                note(tuned);
            });
            if (!active) {
                gap(card, 6);
                LinearLayout row = line(true);
                row.addView(chip("Delete", cErrorBg, cOnError, 0, () -> {
                    f.delete();
                    if (holder[0] != null) holder[0].dismiss();
                    note("Removed " + f.getName());
                    pick();
                }));
                card.addView(row);
            }
            l.addView(card, -1, -2);
            gap(l, 8);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(l);
        holder[0] = new AlertDialog.Builder(this)
            .setTitle("Model Library")
            .setView(sv)
            .setPositiveButton("+ Import GGUF", (a, b) -> importGgufFromPicker())
            .setNegativeButton("Close", null)
            .show();
    }

    void showHistory() {
        List<ChatStore.ChatRecord> list = ChatStore.listAll(this);
        LinearLayout l = line(false);
        l.setPadding(dp(20), dp(12), dp(20), dp(12));
        final AlertDialog[] holder = new AlertDialog[1];
        if (list.isEmpty()) {
            l.addView(text("No past conversations yet.\nYour prompts and replies are saved here automatically.", 14, cOnSurfaceVar, false));
        } else {
            for (ChatStore.ChatRecord r : list) {
                LinearLayout card = line(false);
                card.setBackground(shape(cSurfaceContainer, cOutline, 16, true));
                card.setPadding(dp(14), dp(12), dp(14), dp(12));
                card.addView(text(r.title, 14, cOnSurface, true));
                card.addView(text(r.turns.size() + " messages  ·  " + ChatStore.relativeTime(r.updatedAt), 12, cOnSurfaceVar, false));
                card.setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    if (holder[0] != null) holder[0].dismiss();
                    loadConversation(r);
                });
                gap(card, 6);
                LinearLayout acts = line(true);
                acts.addView(chip("Resume", cPrimaryContainer, cOnPrimaryContainer, 0, () -> {
                    if (holder[0] != null) holder[0].dismiss();
                    loadConversation(r);
                }));
                gap(acts, 6);
                acts.addView(chip("Delete", cErrorBg, cOnError, 0, () -> {
                    ChatStore.delete(this, r.id);
                    if (holder[0] != null) holder[0].dismiss();
                    showHistory();
                }));
                card.addView(acts);
                l.addView(card, -1, -2);
                gap(l, 8);
            }
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(l);
        holder[0] = new AlertDialog.Builder(this)
            .setTitle("Chat History (" + list.size() + ")")
            .setView(sv)
            .setPositiveButton("New Chat", (a, b) -> { if (!busy) reset(); })
            .setNegativeButton("Close", null)
            .show();
    }

    void loadConversation(ChatStore.ChatRecord r) {
        if (busy || r == null) return;
        currentChatId = r.id;
        turns.clear();
        turns.addAll(r.turns);
        chat.removeAllViews();
        StringBuilder h = new StringBuilder();
        h.append("<|im_start|>system\n").append(AbilityEngine.systemPrompt(this, true)).append("<|im_end|>\n");
        for (CloudClient.Turn t : r.turns) {
            if ("user".equals(t.role)) {
                userBubble(t.content);
                h.append("<|im_start|>user\n").append(t.content).append("<|im_end|>\n");
            } else {
                String clean = AbilityEngine.stripBlocks(t.content);
                TextView tv = assistantBubble("Saved", "");
                tv.setText(renderMarkdown(clean.isEmpty() ? t.content : clean));
                h.append("<|im_start|>assistant\n<think>\n\n</think>\n\n").append(t.content).append("<|im_end|>\n");
            }
        }
        history = h.toString();
        bottom();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 3 && result == RESULT_OK && data != null) {
            ArrayList<String> list = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (list != null && !list.isEmpty() && !list.get(0).trim().isEmpty()) {
                input.setText(list.get(0).trim());
                voiceTurn = true;
                start(false);
            }
            return;
        }
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        stopped = false;
        lock(true);
        status.setText("Checking GGUF…");
        worker.execute(() -> {
            File f = null;
            try {
                String title = "model-" + (System.currentTimeMillis() % 10000) + ".gguf";
                try (android.database.Cursor c = getContentResolver().query(uri, new String[]{"_display_name"}, null, null, null)) {
                    if (c != null && c.moveToFirst() && c.getString(0) != null && !c.getString(0).trim().isEmpty()) {
                        title = c.getString(0).trim();
                    }
                }
                String safeName = title.replaceAll("[^a-zA-Z0-9._-]", "_");
                if (!safeName.toLowerCase(Locale.US).endsWith(".gguf")) safeName += ".gguf";
                f = new File(modelsDir(), safeName);
                try (InputStream in = getContentResolver().openInputStream(uri); FileOutputStream out = new FileOutputStream(f)) {
                    if (in == null || in.read() != 71 || in.read() != 71 || in.read() != 85 || in.read() != 70)
                        throw new IOException("Choose a valid GGUF file");
                    out.write(new byte[]{71, 71, 85, 70});
                    byte[] buf = new byte[1024 * 1024];
                    long total = 0, mark = 0;
                    for (int n; (n = in.read(buf)) != -1; ) {
                        if (stopped) throw new IOException("Import stopped");
                        out.write(buf, 0, n);
                        total += n;
                        if (total - mark >= 33554432) {
                            mark = total;
                            String msg = "Caching  ·  " + (total >> 20) + " MB";
                            runOnUiThread(() -> status.setText(msg));
                        }
                    }
                }
                final File saved = f;
                final String label = title;
                runOnUiThread(() -> {
                    path = saved.getAbsolutePath();
                    name = label;
                    prefs.edit().putString("file", path).putString("name", name).apply();
                    String tuned = autoOptimizeForModel(label);
                    lock(false);
                    reset();
                    note("Cached & tuned: " + tuned);
                });
            } catch (Exception ex) {
                if (f != null) f.delete();
                runOnUiThread(() -> {
                    lock(false);
                    status.setText("Import failed");
                    note(ex.getMessage());
                });
            }
        });
    }

    Spinner options(LinearLayout l, String title, String[] values, String active) {
        l.addView(text(title, 12, cOnSurfaceVar, true));
        Spinner s = new Spinner(this);
        s.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, values));
        int idx = Arrays.asList(values).indexOf(active);
        s.setSelection(Math.max(0, idx));
        l.addView(s, -1, dp(44));
        return s;
    }

    EditText field(LinearLayout l, String title, String value, String hint, boolean secret) {
        l.addView(text(title, 12, cOnSurfaceVar, true));
        EditText et = new EditText(this);
        et.setText(value);
        et.setHint(hint);
        et.setSingleLine();
        et.setTextSize(14);
        et.setTextColor(cOnSurface);
        et.setHintTextColor(cOnSurfaceVar);
        if (secret) et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        l.addView(et, -1, dp(46));
        return et;
    }

    void sectionHeader(LinearLayout l, String title) {
        gap(l, 10);
        TextView h = text(title, 12, cPrimary, true);
        h.setLetterSpacing(0.08f);
        l.addView(h);
        gap(l, 4);
    }

    void tune() {
        if (busy) return;
        LinearLayout l = line(false);
        l.setPadding(dp(22), dp(8), dp(22), dp(8));

        sectionHeader(l, "HYBRID CLOUD & SUBSCRIPTION BRIDGE");
        Spinner rm = options(l, "Routing mode", routeLabels, routeLabels[routeMode]);
        Spinner presetSp = options(l, "Quick Provider Preset (optional)", providerPresets, providerPresets[0]);
        EditText cu = field(l, "API / Subscription Bridge Base URL", cloudUrl, "https://openrouter.ai/api/v1", false);
        EditText ck = field(l, "API Key / Bridge Token (Keystore AES-256 encrypted)", cloudKey, "sk-...", true);
        EditText cm = field(l, "Model ID (e.g. claude-cli, codex-cli, gemini-cli)", cloudModel, "google/gemini-2.5-flash", false);
        presetSp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (pos == 1) { cu.setText("https://openrouter.ai/api/v1"); cm.setText("google/gemini-2.5-flash"); }
                else if (pos == 2) { cu.setText("https://api.anthropic.com/v1"); cm.setText("claude-sonnet-4-20250514"); }
                else if (pos == 3) { cu.setText("https://api.openai.com/v1"); cm.setText("gpt-4.1-mini"); }
                else if (pos == 4) { cu.setText("https://generativelanguage.googleapis.com/v1beta/openai"); cm.setText("gemini-2.5-flash"); }
                else if (pos == 5) { cu.setText("http://127.0.0.1:8787/v1"); cm.setText("claude-cli"); }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        gap(l, 4);
        l.addView(chip("Copy Termux Subscription Bridge Cmd", cSecondaryContainer, cOnPrimaryContainer, 0, () -> {
            String cmd = "pkg install -y nodejs-lts && curl -fsSLO https://raw.githubusercontent.com/va1orance/orbit/main/scripts/orbit-cli-bridge.mjs && node orbit-cli-bridge.mjs";
            android.content.ClipboardManager cbm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cbm != null) cbm.setPrimaryClip(ClipData.newPlainText("Orbit Bridge", cmd));
            note("Copied Termux bridge command! Paste in Termux, then paste its Bearer Token here.");
        }));

        sectionHeader(l, "WEB, BROWSER & RESEARCH APIS (FREE DEFAULTS BUILT IN)");
        l.addView(text("DuckDuckGo Search + Jina Reader (JS→Markdown) work free with zero keys. Add Firecrawl or your self-hosted SearXNG/Crawl4AI below if desired:", 12, cOnSurfaceVar, false));
        gap(l, 4);
        EditText fcKey = field(l, "Firecrawl API Key (optional, free tier)", firecrawlKey, "fc-...", true);
        EditText sxUrl = field(l, "SearXNG Base URL (optional)", searxUrl, "http://10.77.0.2:8080", false);
        EditText c4Url = field(l, "Crawl4AI Base URL (optional)", crawl4aiUrl, "http://10.77.0.2:11235", false);
        EditText c4Key = field(l, "Crawl4AI Bearer Token (optional)", crawl4aiKey, "token...", true);

        sectionHeader(l, "LOCAL KOKORO VOICE, WAKE WORD & BLUETOOTH");
        l.addView(text("Local Kokoro-82M: " + (KokoroTts.isModelPresent(this) ? "READY ✓ (100% offline)" : "Not found in files/kokoro/"), 12, KokoroTts.isModelPresent(this) ? cPrimary : cOnSurfaceVar, true));
        String btName = BluetoothAudioHelper.connectedHeadsetName(this);
        l.addView(text("Bluetooth Audio: " + (btName.isEmpty() ? "Not connected" : (btName + " ✓ (button & mic ready)")), 12, btName.isEmpty() ? cOnSurfaceVar : cPrimary, true));
        gap(l, 4);
        Spinner kvSpk = options(l, "Kokoro Voice", KokoroTts.VOICE_LABELS, KokoroTts.VOICE_LABELS[Math.max(0, Math.min(kokoroSpeaker, KokoroTts.VOICE_LABELS.length - 1))]);
        Spinner wsSp = options(l, "\"Hey Orbit\" Wake Sensitivity", wakeSensLabels, wakeSensLabels[Math.max(0, Math.min(wakeSensitivity, 2))]);
        gap(l, 6);
        l.addView(chip("Test Kokoro Voice ▶", cSecondaryContainer, cOnPrimaryContainer, 0, () ->
            KokoroTts.speak(this, kvSpk.getSelectedItemPosition(), "Hey! Orbit local Kokoro voice is online and running completely on your phone.", () -> note("Kokoro fallback triggered"))));

        sectionHeader(l, "ON-DEVICE ENGINE");
        Spinner d = options(l, "Compute backend", modes, modes[mode]);
        String curLayer = "All";
        for (int i = 0; i < layerValues.length; i++) if (layerValues[i] == gpuLayers) curLayer = layerLabels[i];
        Spinner ng = options(l, "Offload layers", layerLabels, curLayer);
        Spinner t = options(l, "CPU big-core threads", new String[]{"2", "4", "5", "6", "7", "8"}, "" + threads);
        Spinner c = options(l, "Context tokens", new String[]{"2048", "4096", "8192"}, "" + window);
        Spinner n = options(l, "Reply limit", new String[]{"128", "256", "512", "1024", "2048"}, "" + limit);
        Spinner kv = options(l, "KV cache type", new String[]{"F16", "Q8_0"}, kvQ8 ? "Q8_0" : "F16");

        CheckBox fa = new CheckBox(this);
        fa.setText("Flash Attention");
        fa.setChecked(flashAttn);
        l.addView(fa);

        CheckBox kqv = new CheckBox(this);
        kqv.setText("Offload KV cache to accelerator");
        kqv.setChecked(offloadKqv);
        l.addView(kqv);

        CheckBox vfp16 = new CheckBox(this);
        vfp16.setText("Vulkan FP16 (experimental)");
        vfp16.setChecked(vkFp16);
        l.addView(vfp16);

        CheckBox think = new CheckBox(this);
        think.setText("Thinking trace (<think>)");
        think.setChecked(thinking);
        l.addView(think);

        CheckBox spec = new CheckBox(this);
        spec.setText("N-gram speculative decoding (zero-RAM speedup)");
        spec.setChecked(specNgram);
        l.addView(spec);

        CheckBox spk = new CheckBox(this);
        spk.setText("Speak replies aloud on voice prompts (Local Kokoro-82M)");
        spk.setChecked(speakReplies);
        l.addView(spk);

        CheckBox lww = new CheckBox(this);
        lww.setText("Custom \"Hey Orbit\" / \"Okay Orbit\" wake word (echo-cancelled)");
        lww.setChecked(localWakeWord);
        l.addView(lww);

        CheckBox wis = new CheckBox(this);
        wis.setText("Ignore phone speaker media (prevents video false triggers)");
        wis.setChecked(wakeIgnoreSpeaker);
        l.addView(wis);

        CheckBox wsos = new CheckBox(this);
        wsos.setText("Pause wake word when screen is off on battery (0% idle drain; Power/BT still wakes)");
        wsos.setChecked(wakeScreenOffSaver);
        l.addView(wsos);

        CheckBox bvm = new CheckBox(this);
        bvm.setText("Use Bluetooth headset mic for voice input & BT button");
        bvm.setChecked(btVoiceMic);
        l.addView(bvm);

        CheckBox bwm = new CheckBox(this);
        bwm.setText("Use Bluetooth headset mic for \"Hey Orbit\" wake (when idle)");
        bwm.setChecked(btWakeMic);
        l.addView(bwm);

        CheckBox xb = new CheckBox(this);
        xb.setText("Mi AI DSP wake handoff (Xiaomi wake word → Orbit)");
        xb.setChecked(xiaoaiBridge);
        l.addView(xb);

        gap(l, 10);
        LinearLayout toolsRow = line(true);
        toolsRow.addView(chip("Agent Hub", cPrimaryContainer, cOnPrimaryContainer, 0, this::showAbilities));
        gap(toolsRow, 8);
        toolsRow.addView(chip("AGENT.md", cSecondaryContainer, cOnPrimaryContainer, 0, this::showAgentMd));
        gap(toolsRow, 8);
        toolsRow.addView(chip("Log", cSurfaceContainer, cOnSurface, cOutline, this::showLog));
        l.addView(toolsRow);
        gap(l, 12);
        l.addView(text(prefs.getString("scores", "No speed tests yet"), 12, cOnSurfaceVar, false));

        ScrollView s = new ScrollView(this);
        s.addView(l);
        new AlertDialog.Builder(this)
            .setTitle("Orbit Settings  ·  v3.1")
            .setView(s)
            .setPositiveButton("Apply", (a, b) -> {
                routeMode = rm.getSelectedItemPosition();
                cloudUrl = cu.getText().toString().trim();
                if (cloudUrl.isEmpty()) cloudUrl = "https://openrouter.ai/api/v1";
                cloudKey = ck.getText().toString().trim();
                cloudModel = cm.getText().toString().trim();
                if (cloudModel.isEmpty()) cloudModel = "google/gemini-2.5-flash";
                firecrawlKey = fcKey.getText().toString().trim();
                searxUrl = sxUrl.getText().toString().trim();
                crawl4aiUrl = c4Url.getText().toString().trim();
                crawl4aiKey = c4Key.getText().toString().trim();
                kokoroSpeaker = kvSpk.getSelectedItemPosition();
                wakeSensitivity = wsSp.getSelectedItemPosition();
                mode = d.getSelectedItemPosition();
                gpuLayers = layerValues[ng.getSelectedItemPosition()];
                threads = Integer.parseInt("" + t.getSelectedItem());
                window = Integer.parseInt("" + c.getSelectedItem());
                limit = Integer.parseInt("" + n.getSelectedItem());
                kvQ8 = kv.getSelectedItemPosition() == 1;
                flashAttn = fa.isChecked();
                offloadKqv = kqv.isChecked();
                vkFp16 = vfp16.isChecked();
                thinking = think.isChecked();
                specNgram = spec.isChecked();
                speakReplies = spk.isChecked();
                localWakeWord = lww.isChecked();
                wakeIgnoreSpeaker = wis.isChecked();
                wakeScreenOffSaver = wsos.isChecked();
                btVoiceMic = bvm.isChecked();
                btWakeMic = bwm.isChecked();
                xiaoaiBridge = xb.isChecked();
                crashedMode = "";
                SecurePrefs.putSecret(prefs, "cloud_key", cloudKey);
                SecurePrefs.putSecret(prefs, "firecrawl_key", firecrawlKey);
                SecurePrefs.putSecret(prefs, "crawl4ai_key", crawl4aiKey);
                prefs.edit()
                    .putInt("route", routeMode)
                    .putString("cloud_url", cloudUrl)
                    .putString("cloud_model", cloudModel)
                    .putString("searx_url", searxUrl)
                    .putString("crawl4ai_url", crawl4aiUrl)
                    .putInt("kokoro_speaker", kokoroSpeaker)
                    .putInt("wake_sensitivity", wakeSensitivity)
                    .putInt("mode", mode)
                    .putInt("ngl", gpuLayers)
                    .putInt("threads", threads)
                    .putInt("ctx", window)
                    .putInt("limit", limit)
                    .putBoolean("kvq8", kvQ8)
                    .putBoolean("fa", flashAttn)
                    .putBoolean("kqv", offloadKqv)
                    .putBoolean("vkfp16", vkFp16)
                    .putBoolean("think", thinking)
                    .putBoolean("spec_ngram", specNgram)
                    .putBoolean("tts", speakReplies)
                    .putBoolean("local_wake_word", localWakeWord)
                    .putBoolean("wake_ignore_speaker", wakeIgnoreSpeaker)
                    .putBoolean("wake_screen_off_saver", wakeScreenOffSaver)
                    .putBoolean("bt_voice_mic", btVoiceMic)
                    .putBoolean("bt_wake_mic", btWakeMic)
                    .putBoolean("xiaoai_bridge", xiaoaiBridge)
                    .apply();
                if (localWakeWord) {
                    OrbitWakeWordService.requestReload();
                    OrbitWakeWordService.start(this);
                } else {
                    OrbitWakeWordService.stop(this);
                }
                refreshChrome();
                if (turns.isEmpty()) reset();
            })
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Test", (a, b) -> {
                ((AlertDialog) a).getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                start(true);
            })
            .show();
    }

    TextView userBubble(String msg) {
        gap(chat, 14);
        TextView t = text(msg, 15, cOnPrimaryContainer, false);
        t.setTextIsSelectable(true);
        t.setOnLongClickListener(v -> {
            input.setText(msg);
            input.setSelection(msg.length());
            note("Copied prompt to input");
            return true;
        });
        t.setBackground(bubbleShape(cPrimaryContainer, 0, true));
        t.setPadding(dp(16), dp(11), dp(16), dp(11));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.gravity = Gravity.END;
        lp.leftMargin = dp(44);
        chat.addView(t, lp);
        return t;
    }

    TextView assistantBubble(String metaLabel, String initialMsg) {
        gap(chat, 10);
        LinearLayout card = line(false);
        card.setBackground(bubbleShape(cCard, cOutline, false));
        card.setPadding(dp(16), dp(12), dp(16), dp(12));
        card.setElevation(dp(1));
        answerMeta = text(metaLabel, 11, cPrimary, true);
        card.addView(answerMeta);
        gap(card, 4);
        TextView body = text(initialMsg, 15, cOnSurface, false);
        body.setTextIsSelectable(true);
        card.addView(body);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.rightMargin = dp(16);
        chat.addView(card, lp);
        return body;
    }

    String speed() {
        if (activeCloud) return String.format(Locale.US, "Cloud (%s) · %.1f tok/s", shortCloudModel(), rate);
        return String.format(Locale.US, "Local %s · %.2f tok/s (pp %.1f)", modes[mode], rate, ppRate);
    }

    public void piece(byte[] bytes, int count, float r, float pp) {
        output.write(bytes, 0, bytes.length);
        tokens = count;
        rate = r;
        ppRate = pp;
        long now = SystemClock.elapsedRealtime();
        if (now - last < 70) return;
        last = now;
        String partial = new String(output.toByteArray(), UTF_8), stats = speed();
        runOnUiThread(() -> {
            boolean follow = !scroll.canScrollVertically(1);
            answer.setText(partial);
            if (answerMeta != null) answerMeta.setText(stats);
            status.setText(stats);
            if (follow) bottom();
        });
    }

    void showAbilities() {
        List<AbilityEngine.Ability> macros = AbilityEngine.loadAll(this);
        List<MemoryStore.Entry> mems = MemoryStore.loadAll(this);
        List<SkillStore.Skill> skills = SkillStore.listAll(this);
        List<ScheduleEngine.Job> jobs = ScheduleEngine.loadAll(this);

        LinearLayout l = line(false);
        l.setPadding(dp(20), dp(12), dp(20), dp(12));
        boolean autoOn = OrbitAutomationService.isRunning();
        boolean wakeOn = OrbitWakeWordService.isRunning();
        String btName = BluetoothAudioHelper.connectedHeadsetName(this);

        l.addView(text("Automation: " + (autoOn ? "ACTIVE ✓" : "PAUSED")
            + "   ·   Wake: " + (wakeOn ? "ACTIVE ✓" : "OFF")
            + (btName.isEmpty() ? "" : ("   ·   BT: " + btName)), 12, autoOn ? cPrimary : cOnError, true));
        if (!autoOn) {
            gap(l, 6);
            l.addView(chip("Enable Native Automation", cPrimaryContainer, cOnPrimaryContainer, 0, () ->
                startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))));
        }

        sectionHeader(l, "PERSISTENT MEMORY (" + mems.size() + ")");
        if (mems.isEmpty()) {
            l.addView(text("No memories saved yet. Tell Orbit \"Remember that…\" to persist facts across chats.", 12, cOnSurfaceVar, false));
        } else {
            for (MemoryStore.Entry m : mems) {
                LinearLayout card = line(false);
                card.setBackground(shape(cSurfaceContainer, cOutline, 14, false));
                card.setPadding(dp(12), dp(10), dp(12), dp(10));
                card.addView(text(m.key + "  [" + m.category + "]", 13, cOnSurface, true));
                card.addView(text(m.content, 12, cOnSurfaceVar, false));
                gap(card, 6);
                card.addView(chip("Forget", cErrorBg, cOnError, 0, () -> {
                    note(MemoryStore.delete(this, m.key));
                }));
                l.addView(card, -1, -2);
                gap(l, 6);
            }
        }

        sectionHeader(l, "AGENT SKILLS (" + skills.size() + " SKILL.md)");
        for (SkillStore.Skill sk : skills) {
            LinearLayout card = line(false);
            card.setBackground(shape(cSurfaceContainer, cOutline, 14, true));
            card.setPadding(dp(12), dp(10), dp(12), dp(10));
            card.addView(text(sk.name + "  (" + sk.slug + ")", 13, cOnSurface, true));
            if (!sk.description.isEmpty()) card.addView(text(sk.description, 12, cOnSurfaceVar, false));
            card.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("SKILL.md · " + sk.name)
                .setMessage(sk.body)
                .setNegativeButton("Close", null)
                .setNeutralButton("Delete", (a, b) -> note(SkillStore.delete(this, sk.slug)))
                .show());
            l.addView(card, -1, -2);
            gap(l, 6);
        }

        sectionHeader(l, "SCHEDULED TASKS (" + jobs.size() + ")");
        if (jobs.isEmpty()) {
            l.addView(text("No scheduled tasks. Ask Orbit to \"Schedule a morning briefing in 60 minutes\".", 12, cOnSurfaceVar, false));
        } else {
            for (ScheduleEngine.Job j : jobs) {
                LinearLayout card = line(false);
                card.setBackground(shape(cSurfaceContainer, cOutline, 14, false));
                card.setPadding(dp(12), dp(10), dp(12), dp(10));
                card.addView(text(j.title + " (" + j.id + ")", 13, cOnSurface, true));
                if (!j.prompt.isEmpty()) card.addView(text(j.prompt, 12, cOnSurfaceVar, false));
                gap(card, 6);
                card.addView(chip("Cancel", cErrorBg, cOnError, 0, () -> note(ScheduleEngine.cancel(this, j.id))));
                l.addView(card, -1, -2);
                gap(l, 6);
            }
        }

        sectionHeader(l, "CUSTOM NATIVE MACROS (" + macros.size() + ")");
        if (macros.isEmpty()) {
            l.addView(text("No custom UI macros yet. Ask Orbit to create one — runs natively with zero external apps.", 12, cOnSurfaceVar, false));
        } else {
            for (AbilityEngine.Ability a : macros) {
                LinearLayout card = line(false);
                card.setBackground(shape(cSurfaceContainer, cOutline, 14, false));
                card.setPadding(dp(12), dp(10), dp(12), dp(10));
                card.addView(text(a.name + "  (" + a.kind + ")", 13, cOnSurface, true));
                if (!a.description.isEmpty()) card.addView(text(a.description, 12, cOnSurfaceVar, false));
                gap(card, 6);
                LinearLayout acts = line(true);
                acts.addView(chip("Run ▶", cPrimaryContainer, cOnPrimaryContainer, 0, () -> note(AbilityEngine.execute(this, a, "", ""))));
                gap(acts, 6);
                acts.addView(chip("Delete", cErrorBg, cOnError, 0, () -> {
                    AbilityEngine.remove(this, a.name);
                    note("Deleted " + a.name);
                }));
                card.addView(acts);
                l.addView(card, -1, -2);
                gap(l, 6);
            }
        }

        ScrollView sv = new ScrollView(this);
        sv.addView(l);
        new AlertDialog.Builder(this)
            .setTitle("Orbit Agent Hub  ·  35+ Tools")
            .setView(sv)
            .setNeutralButton("Edit AGENT.md", (a, b) -> showAgentMd())
            .setNegativeButton("Close", null)
            .show();
    }

    void renderAbilityCard(AbilityEngine.ParsedAction pa) {
        if (pa == null) return;
        if (pa.toolResults != null && !pa.toolResults.isEmpty()) {
            for (String tr : pa.toolResults) {
                TextView badge = text("⚡ " + tr, 13, cOnPrimaryContainer, true);
                badge.setBackground(shape(cSecondaryContainer, cOutline, 14, false));
                badge.setPadding(dp(12), dp(8), dp(12), dp(8));
                gap(chat, 6);
                chat.addView(badge, new LinearLayout.LayoutParams(-2, -2));
                animateIn(badge);
            }
        } else if (pa.toolResult != null && !pa.toolResult.isEmpty()) {
            TextView badge = text("⚡ " + pa.toolResult, 13, cOnPrimaryContainer, true);
            badge.setBackground(shape(cSecondaryContainer, cOutline, 14, false));
            badge.setPadding(dp(12), dp(8), dp(12), dp(8));
            gap(chat, 6);
            chat.addView(badge, new LinearLayout.LayoutParams(-2, -2));
            animateIn(badge);
        }
        if (pa.created != null) {
            AbilityEngine.Ability a = pa.created;
            LinearLayout card = line(false);
            card.setBackground(shape(cSecondaryContainer, cOutline, 16, false));
            card.setPadding(dp(14), dp(12), dp(14), dp(12));
            card.addView(text("Ability saved to AGENT.md: " + a.name + " (" + a.kind + ")", 14, cOnPrimaryContainer, true));
            if (!a.description.isEmpty()) card.addView(text(a.description, 13, cOnSurfaceVar, false));
            gap(card, 8);
            LinearLayout row = line(true);
            row.addView(chip("Run native macro ▶", cPrimary, cOnPrimary, 0, () -> note(AbilityEngine.execute(this, a, "", ""))));
            card.addView(row);
            gap(chat, 8);
            chat.addView(card, -1, -2);
            animateIn(card);
        }
        if (pa.runName != null && !pa.runName.isEmpty()) {
            AbilityEngine.Ability target = AbilityEngine.find(this, pa.runName);
            if (target != null) {
                String res = AbilityEngine.execute(this, target, pa.par1, pa.par2);
                TextView badge = text("⚡ " + res, 13, cOnPrimaryContainer, true);
                badge.setBackground(shape(cSecondaryContainer, cOutline, 14, false));
                badge.setPadding(dp(12), dp(8), dp(12), dp(8));
                gap(chat, 6);
                chat.addView(badge, new LinearLayout.LayoutParams(-2, -2));
            } else {
                note("Ability not found: " + pa.runName);
            }
        }
    }

    void start(boolean test) {
        startWithPrompt(test, null, false);
    }

    void startWithPrompt(boolean test, String overridePrompt, boolean forceCloud) {
        if (busy) return;
        String rawQ = test ? "List the integers from 1 to 100 in order, separated by commas."
                           : (overridePrompt != null ? overridePrompt : input.getText().toString().trim());
        if (rawQ.isEmpty()) return;

        boolean useCloud = false;
        if (!test) {
            if (forceCloud) useCloud = hasCloud();
            else if (routeMode == 2) useCloud = true;
            else if (routeMode == 0) useCloud = CloudClient.shouldUseCloud(rawQ, !path.isEmpty(), hasCloud());
        }

        if (!useCloud && path.isEmpty()) {
            if (hasCloud()) useCloud = true;
            else { pick(); return; }
        }
        if (useCloud && !hasCloud()) {
            note("Set your OpenRouter / OpenAI API key in Tune first");
            tune();
            return;
        }

        String q = test ? rawQ : CloudClient.stripRoutePrefix(rawQ);
        if (!test && overridePrompt == null) input.setText("");
        boolean shouldSpeak = !test && voiceTurn && speakReplies;
        voiceTurn = false;
        if (tts != null) tts.stop();
        if (turns.isEmpty() && history.isEmpty()) chat.removeAllViews();
        crashedMode = "";

        activeCloud = useCloud;
        userBubble(test ? "Speed test · " + profile() : (forceCloud ? "↗ Cloud: " + q : q));
        answer = assistantBubble(
            useCloud ? ("Cloud · " + shortCloudModel()) : ("Local · " + modes[mode]),
            useCloud ? "Thinking in Cloud…" : "Preparing model…"
        );
        bottom();
        stopped = false;
        cloudCancel.set(false);
        lock(true);
        status.setText(useCloud ? ("Cloud · " + shortCloudModel()) : profile());
        rate = 0;
        ppRate = 0;
        tokens = 0;
        output.reset();

        if (useCloud) {
            List<CloudClient.Turn> reqTurns = new ArrayList<>();
            reqTurns.add(new CloudClient.Turn("system", AbilityEngine.systemPrompt(this, false)));
            reqTurns.addAll(turns);
            reqTurns.add(new CloudClient.Turn("user", q));
            worker.execute(() -> {
                final int MAX_STEPS = 10;
                String finalDisp = "";
                String prevSig = "";
                for (int step = 1; step <= MAX_STEPS && !stopped; step++) {
                    final int curStep = step;
                    StringBuilder cloudOut = new StringBuilder();
                    tokens = 0; rate = 0;
                    String err = CloudClient.streamChat(cloudUrl, cloudKey, cloudModel, reqTurns, limit, cloudCancel, (piece, count, r) -> {
                        cloudOut.append(piece);
                        tokens = count;
                        rate = r;
                        long now = SystemClock.elapsedRealtime();
                        if (now - last < 60) return;
                        last = now;
                        String partial = cloudOut.toString(), stats = (curStep > 1 ? ("Step " + curStep + " · ") : "") + speed();
                        runOnUiThread(() -> {
                            boolean follow = !scroll.canScrollVertically(1);
                            answer.setText(partial);
                            if (answerMeta != null) answerMeta.setText(stats);
                            status.setText(stats);
                            if (follow) bottom();
                        });
                    });
                    String reply = cloudOut.toString();
                    AbilityEngine.ParsedAction pa = !reply.isEmpty() ? AbilityEngine.parseAndSave(this, reply) : null;
                    String clean = !reply.isEmpty() ? AbilityEngine.stripBlocks(reply) : "";
                    String disp = clean.isEmpty() ? (reply.isEmpty() ? (err.isEmpty() ? "Done" : err) : reply) : clean;
                    finalDisp = disp;
                    boolean cont = (pa != null && pa.needsFollowUp && !stopped && step < MAX_STEPS);

                    if (!reply.isEmpty()) {
                        reqTurns.add(new CloudClient.Turn("assistant", reply));
                        if (step == 1) turns.add(new CloudClient.Turn("user", q));
                        turns.add(new CloudClient.Turn("assistant", reply));
                        ChatStore.save(this, currentChatId, turns);
                        history += (step == 1 ? ("<|im_start|>user\n" + q + "<|im_end|>\n") : "")
                            + "<|im_start|>assistant\n<think>\n\n</think>\n\n" + reply + "<|im_end|>\n";
                    }
                    final AbilityEngine.ParsedAction paUi = pa;
                    final String dispUi = disp;
                    final String stUi = err.isEmpty() ? ((curStep > 1 ? ("Step " + curStep + " · ") : "") + speed()) : err;
                    final boolean hasImg = (pa != null && pa.screenshotBase64 != null);
                    runOnUiThread(() -> {
                        status.setText(cont ? ("Step " + (curStep + 1) + " · " + (hasImg ? "watching screen…" : "observing…")) : stUi);
                        if (answerMeta != null) answerMeta.setText(stUi);
                        answer.setText(renderMarkdown(dispUi));
                        renderAbilityCard(paUi);
                        if (cont) {
                            answer = assistantBubble("Cloud · Step " + (curStep + 1), hasImg ? "Watching live screen…" : "Synthesizing tool output…");
                            if (hasImg) Toast.makeText(this, "Orbit Step " + (curStep + 1) + " · watching screen", Toast.LENGTH_SHORT).show();
                        }
                        bottom();
                    });
                    if (!cont) break;
                    String loopWarn = (!pa.actionSig.isEmpty() && pa.actionSig.equals(prevSig))
                        ? "\n[WARNING] You just repeated the exact same action. Do NOT repeat it — choose a different action or finish."
                        : "";
                    prevSig = pa.actionSig;
                    String obsMsg = "[Step " + step + " Observation" + (hasImg ? " + Live Screenshot Attached" : "") + "]\n"
                        + pa.observation + loopWarn
                        + (hasImg ? "\nContinue toward the user's goal using ui_click/ui_tap/ui_swipe/ui_type, or omit [[CONTINUE]] when finished."
                                  : "\nUse the tool result(s) above to continue or provide your final concise answer (no tool call needed if done).");
                    // Keep only the latest screenshot in reqTurns to keep payload fast & lean
                    for (int ti = 0; ti < reqTurns.size(); ti++) {
                        CloudClient.Turn old = reqTurns.get(ti);
                        if (old.imageBase64 != null) reqTurns.set(ti, new CloudClient.Turn(old.role, old.content, null));
                    }
                    reqTurns.add(new CloudClient.Turn("user", obsMsg, pa.screenshotBase64));
                }
                final String speakText = finalDisp;
                runOnUiThread(() -> {
                    lock(false);
                    if (shouldSpeak && !speakText.isEmpty()) speakOut(speakText);
                    bottom();
                });
            });
            return;
        }

        String sysHdr = (!test && history.isEmpty())
            ? ("<|im_start|>system\n" + AbilityEngine.systemPrompt(this, true) + "<|im_end|>\n")
            : "";
        worker.execute(() -> {
            final int MAX_STEPS = test ? 1 : 6;
            String localHist = test ? "" : (sysHdr + history);
            String curUser = q;
            String finalDisp = "";
            for (int step = 1; step <= MAX_STEPS && !stopped; step++) {
                final int curStep = step;
                output.reset();
                tokens = 0; rate = 0; ppRate = 0;
                String prompt = localHist + "<|im_start|>user\n" + curUser + "<|im_end|>\n<|im_start|>assistant\n";
                String prefix = prompt + ((thinking && !test) ? "<think>\n" : "<think>\n\n</think>\n\n");
                prefs.edit().putBoolean("running", true).commit();
                String err = runNative(
                    getApplicationInfo().nativeLibraryDir,
                    logFile().getParentFile().getAbsolutePath(),
                    path,
                    prefix.getBytes(UTF_8),
                    mode, threads, window, test ? 64 : limit,
                    gpuLayers, flashAttn, kvQ8, offloadKqv, vkFp16, specNgram,
                    test
                );
                prefs.edit().putBoolean("running", false).commit();
                String reply = new String(output.toByteArray(), UTF_8);
                AbilityEngine.ParsedAction pa = (!test && !reply.isEmpty()) ? AbilityEngine.parseAndSave(this, reply) : null;
                String clean = (!test && !reply.isEmpty()) ? AbilityEngine.stripBlocks(reply) : reply;
                String disp = clean.isEmpty() ? (reply.isEmpty() ? (err.isEmpty() ? "Done" : err) : reply) : clean;
                finalDisp = disp;
                boolean cont = (!test && pa != null && pa.needsFollowUp && !stopped && step < MAX_STEPS);

                if (!test && !reply.isEmpty()) {
                    localHist = prefix + reply + "<|im_end|>\n";
                    history = localHist;
                    if (step == 1) turns.add(new CloudClient.Turn("user", q));
                    turns.add(new CloudClient.Turn("assistant", reply));
                    ChatStore.save(this, currentChatId, turns);
                }
                final AbilityEngine.ParsedAction paUi = pa;
                final String dispUi = disp;
                final String errUi = err;
                final String stUi = err.isEmpty() ? ((curStep > 1 ? ("Step " + curStep + " · ") : "") + speed()) : err;
                runOnUiThread(() -> {
                    status.setText(cont ? ("Agent step " + (curStep + 1) + " · observing screen…") : stUi);
                    if (answerMeta != null) answerMeta.setText(stUi);
                    answer.setText(test ? dispUi : renderMarkdown(dispUi));
                    if (!test && !reply.isEmpty()) renderAbilityCard(paUi);
                    if (cont) {
                        answer = assistantBubble("Local · Step " + (curStep + 1), "Observing screen & planning next step…");
                    }
                    if (test && errUi.isEmpty() && tokens > 1) {
                        String prev = prefs.getString("scores", "");
                        String score = profile() + "\n" + speed();
                        prefs.edit().putString("scores", score + "\n" + prev.substring(0, Math.min(450, prev.length()))).apply();
                        answer.append("\n\n" + score);
                    }
                    bottom();
                });
                if (!cont) break;
                curUser = "[Step " + step + " Observation]\n" + pa.observation
                    + "\nContinue toward the user's goal, or omit [[CONTINUE]] when finished.";
            }
            final String speakText = finalDisp;
            runOnUiThread(() -> {
                lock(false);
                if (!test && !speakText.isEmpty()) {
                    if (hasCloud() && routeMode != 1) {
                        TextView esc = chip("Ask Cloud (" + shortCloudModel() + ") ↗", cSurfaceContainer, cOnSurfaceVar, cOutline, () -> {
                            if (!busy) startWithPrompt(false, q, true);
                        });
                        esc.setTextSize(12);
                        esc.setMinHeight(dp(34));
                        esc.setPadding(dp(12), dp(6), dp(12), dp(6));
                        gap(chat, 6);
                        chat.addView(esc, new LinearLayout.LayoutParams(-2, -2));
                    }
                    if (shouldSpeak) speakOut(speakText);
                }
                bottom();
            });
        });
    }

    @Override protected void onDestroy() {
        if (busy) {
            stopped = true;
            cloudCancel.set(true);
            stopNative();
        }
        if (recognizer != null) recognizer.destroy();
        if (tts != null) tts.shutdown();
        super.onDestroy();
    }
}
