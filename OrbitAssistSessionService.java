package local.orbit;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSessionService;

public class OrbitAssistSessionService extends VoiceInteractionSessionService {
    @Override
    public VoiceInteractionSession onNewSession(Bundle args) {
        return new OrbitSession(this);
    }

    static class OrbitSession extends VoiceInteractionSession {
        OrbitSession(Context context) {
            super(context);
        }

        @Override
        public void onShow(Bundle args, int showFlags) {
            super.onShow(args, showFlags);
            Intent i = new Intent(getContext(), Main.class);
            i.setAction(Intent.ACTION_ASSIST);
            i.putExtra("orbit_voice", true);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            try {
                startAssistantActivity(i);
            } catch (Throwable t) {
                getContext().startActivity(i);
            }
            hide();
            finish();
        }
    }
}
