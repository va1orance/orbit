package local.orbit;

import android.os.Bundle;
import android.service.voice.VoiceInteractionService;
import android.service.voice.VoiceInteractionSession;
import android.util.Log;

public class OrbitAssistService extends VoiceInteractionService {
    private static volatile OrbitAssistService instance;

    @Override
    public void onReady() {
        super.onReady();
        instance = this;
        Log.i("OrbitKWS", "OrbitAssistService ready");
    }

    @Override
    public void onShutdown() {
        instance = null;
        super.onShutdown();
    }

    /** Launches Orbit via Android's privileged VoiceInteractionSession (exempt from HyperOS/BAL background blocks). */
    public static boolean triggerAssistSession() {
        OrbitAssistService s = instance;
        if (s == null) return false;
        try {
            s.showSession(new Bundle(), VoiceInteractionSession.SHOW_WITH_ASSIST);
            return true;
        } catch (Throwable t) {
            Log.w("OrbitKWS", "showSession failed: " + t.getMessage());
            return false;
        }
    }
}
