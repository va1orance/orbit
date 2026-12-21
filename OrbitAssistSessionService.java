package local.orbit;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSessionService;

public class OrbitAssistSessionService extends VoiceInteractionSessionService {
    @Override
    public VoiceInteractionSession onNewSession(Bundle args) {
        return new OrbitSession(this);
    }

    static class OrbitSession extends VoiceInteractionSession {
        private final Handler mainHandler = new Handler(Looper.getMainLooper());

        OrbitSession(Context context) {
            super(context);
        }

        @Override
        public void onCreate() {
            super.onCreate();
            setUiEnabled(false);
        }

        @Override
        public void onShow(Bundle args, int showFlags) {
            super.onShow(args, showFlags);
            Intent i = new Intent(getContext(), Main.class);
            i.setAction(Intent.ACTION_ASSIST);
            i.putExtra("orbit_voice", true);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            try {
                startAssistantActivity(i);
            } catch (Throwable t) {
                try { getContext().startActivity(i); } catch (Throwable ignored) {}
            }
            // Keep the session alive briefly so Android's BAL privilege token stays valid during cold start!
            mainHandler.postDelayed(() -> {
                try { hide(); } catch (Throwable ignored) {}
                try { finish(); } catch (Throwable ignored) {}
            }, 650);
        }
    }
}
