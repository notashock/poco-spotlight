package com.ab.pocospotlight.water;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.util.Log;

/** The ring and vibration of a reminder, if the user turned them on. Main thread only. */
final class WaterSound {

    static final long RING_MS = 30_000L;
    private static final long REPEAT_MS = 3000L;
    // Marked as a notification: silent mode and Do Not Disturb apply, and the block doesn't take it for a call or alarm.
    private static final AudioAttributes AS_NOTIFICATION = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static Ringtone tone; // while ringing

    /** Vibrates once, and repeats the notification sound until stop() or for RING_MS. */
    static void start(Context ctx, WaterLog w) {
        stop();
        if (WaterGate.callOrAlarm(ctx)) return;
        Vibrator v = ctx.getSystemService(Vibrator.class);
        if (w.vibrate && v != null && v.hasVibrator()) {
            v.vibrate(VibrationEffect.createWaveform(new long[]{0, 200, 150, 200}, -1), AS_NOTIFICATION);
        }
        if (!w.ring) return;
        boolean none = RingtoneManager.getActualDefaultRingtoneUri(ctx, RingtoneManager.TYPE_NOTIFICATION) == null;
        tone = RingtoneManager.getRingtone(ctx, none ? Settings.System.DEFAULT_ALARM_ALERT_URI : Settings.System.DEFAULT_NOTIFICATION_URI);
        if (tone == null) {
            Log.e("Water", "no sound to ring with");
            return;
        }
        tone.setAudioAttributes(AS_NOTIFICATION);
        tone.play(); // the screen may still be waking up
        long end = SystemClock.elapsedRealtime() + RING_MS;
        MAIN.postDelayed(() -> repeat(ctx, end), REPEAT_MS);
    }

    private static void repeat(Context ctx, long end) {
        PowerManager pm = ctx.getSystemService(PowerManager.class);
        if (SystemClock.elapsedRealtime() >= end || !pm.isInteractive() || WaterGate.callOrAlarm(ctx)) {
            stop();
            return;
        }
        if (!tone.isPlaying()) tone.play();
        MAIN.postDelayed(() -> repeat(ctx, end), REPEAT_MS);
    }

    static void stop() {
        MAIN.removeCallbacksAndMessages(null); // this handler only repeats the sound
        if (tone != null) tone.stop();
        tone = null;
    }
}
