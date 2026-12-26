package com.ab.pocospotlight.water;

import com.ab.pocospotlight.R;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.service.notification.StatusBarNotification;

/** The reminder as a notification, and the receiver of its buttons. Swiping it away means "later". */
public final class WaterNotice extends BroadcastReceiver {

    private static final String CHANNEL = "water_reminder";
    private static final int ID = 7301;

    /** Whether the user lets this app show it. */
    static boolean allowed(Context ctx) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (!nm.areNotificationsEnabled()) return false;
        NotificationChannel c = nm.getNotificationChannel(CHANNEL);
        return c == null || c.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    /** Shows it, or brings it up to date. Returns whether it is new on the screen. */
    static boolean post(Context ctx, WaterLog w, Intent screen) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Water reminder", NotificationManager.IMPORTANCE_HIGH);
        channel.setSound(null, null); // vibration is a setting in the app, so that it also covers the block
        channel.enableVibration(false);
        nm.createNotificationChannel(channel);
        boolean isNew = true;
        for (StatusBarNotification n : nm.getActiveNotifications()) if (n.getId() == ID) isNew = false;
        String status = WaterGate.status(w);
        nm.notify(ID, new Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_water)
                .setColor(ctx.getColor(R.color.wb_c2))
                .setContentTitle(WaterGate.title(w))
                .setContentText(status.replace('\n', ' '))
                .setStyle(new Notification.BigTextStyle().bigText(status + "\nSwipe away to be reminded in 10 minutes."))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setOnlyAlertOnce(true)
                .setContentIntent(PendingIntent.getActivity(ctx, ID, screen,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
                .setDeleteIntent(reply(ctx, WaterLog.Answer.LATER))
                .addAction(button(ctx, "I drank", WaterLog.Answer.DRANK))
                .addAction(button(ctx, "I refilled it", WaterLog.Answer.REFILLED))
                .addAction(button(ctx, "Not near it", WaterLog.Answer.NOT_NEAR))
                .build());
        return isNew;
    }

    static void cancel(Context ctx) {
        ctx.getSystemService(NotificationManager.class).cancel(ID);
    }

    private static Notification.Action button(Context ctx, String label, WaterLog.Answer a) {
        return new Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_water), label, reply(ctx, a)).build();
    }

    private static PendingIntent reply(Context ctx, WaterLog.Answer a) {
        return PendingIntent.getBroadcast(ctx, 0, new Intent(ctx, WaterNotice.class).setAction(a.name()), PendingIntent.FLAG_IMMUTABLE);
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent.getAction() != null) WaterGate.answer(ctx, WaterLog.Answer.valueOf(intent.getAction()));
    }
}
