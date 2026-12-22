package local.orbit;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.util.Log;
import java.util.List;

/**
 * Smart Bluetooth & Speaker Audio Router for Orbit v3.0.
 * - Detects whether media is currently playing out of the phone's internal loudspeaker
 *   (to prevent wake-word false triggers from YouTube/videos).
 * - Routes STT and optional wake-word capture cleanly to Bluetooth headsets (BLE Audio / HFP SCO)
 *   and restores hi-fi A2DP stereo immediately when voice input finishes.
 */
public class BluetoothAudioHelper {
    private static final String TAG = "OrbitBT";
    private static volatile boolean scoActive = false;

    /** Returns true if a Bluetooth headset/earbuds (A2DP, SCO, or BLE) is connected. */
    public static boolean isBluetoothAudioConnected(Context ctx) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return false;
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int t = d.getType();
            if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                || t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                || (Build.VERSION.SDK_INT >= 31 && (t == AudioDeviceInfo.TYPE_BLE_HEADSET || t == AudioDeviceInfo.TYPE_BLE_SPEAKER))) {
                return true;
            }
        }
        return false;
    }

    /** Returns true if any headphones (Bluetooth or wired/USB) are connected. */
    public static boolean isHeadsetConnected(Context ctx) {
        if (isBluetoothAudioConnected(ctx)) return true;
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return false;
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int t = d.getType();
            if (t == AudioDeviceInfo.TYPE_WIRED_HEADSET
                || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                || t == AudioDeviceInfo.TYPE_USB_HEADSET) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns true ONLY when media is actively playing through the phone's own built-in speakers
     * (i.e. NOT through Bluetooth earbuds or wired headphones).
     */
    public static boolean isPlayingOnPhoneSpeaker(Context ctx) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return false;
        if (!am.isMusicActive()) return false;
        return !isHeadsetConnected(ctx);
    }

    /** Returns the connected Bluetooth input mic device, if available. */
    public static AudioDeviceInfo findBluetoothInputDevice(Context ctx) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return null;
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            int t = d.getType();
            if (t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                || (Build.VERSION.SDK_INT >= 31 && t == AudioDeviceInfo.TYPE_BLE_HEADSET)) {
                return d;
            }
        }
        return null;
    }

    /** Returns a short human-readable name of the connected BT headset, or empty string. */
    public static String connectedHeadsetName(Context ctx) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return "";
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int t = d.getType();
            if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                || t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                || (Build.VERSION.SDK_INT >= 31 && t == AudioDeviceInfo.TYPE_BLE_HEADSET)) {
                CharSequence n = d.getProductName();
                return n != null && n.length() > 0 ? n.toString() : "Bluetooth Headset";
            }
        }
        return "";
    }

    /** Activates Bluetooth headset microphone (BLE Headset or HFP SCO) for STT or BT wake. */
    public static boolean startBluetoothMic(Context ctx) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return false;
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                List<AudioDeviceInfo> avail = am.getAvailableCommunicationDevices();
                AudioDeviceInfo chosen = null;
                for (AudioDeviceInfo d : avail) {
                    if (d.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET) { chosen = d; break; }
                }
                if (chosen == null) {
                    for (AudioDeviceInfo d : avail) {
                        if (d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) { chosen = d; break; }
                    }
                }
                if (chosen != null) {
                    boolean ok = am.setCommunicationDevice(chosen);
                    scoActive = ok;
                    Log.i(TAG, "setCommunicationDevice(" + chosen.getProductName() + ")=" + ok);
                    return ok;
                }
            }
            if (am.isBluetoothScoAvailableOffCall()) {
                am.startBluetoothSco();
                am.setBluetoothScoOn(true);
                scoActive = true;
                Log.i(TAG, "Started legacy Bluetooth SCO");
                return true;
            }
        } catch (Throwable t) {
            Log.w(TAG, "startBluetoothMic failed: " + t.getMessage());
        }
        return false;
    }

    /** Cleanly releases Bluetooth SCO/comm device so hi-fi A2DP stereo playback resumes. */
    public static void stopBluetoothMic(Context ctx) {
        if (!scoActive) return;
        scoActive = false;
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                am.clearCommunicationDevice();
            }
            if (am.isBluetoothScoOn()) {
                am.setBluetoothScoOn(false);
                am.stopBluetoothSco();
            }
            Log.i(TAG, "Released Bluetooth mic -> A2DP restored");
        } catch (Throwable t) {
            Log.w(TAG, "stopBluetoothMic failed: " + t.getMessage());
        }
    }
}
