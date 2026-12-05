package com.familiagps;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import org.json.JSONObject;

/**
 * SOS propio: tras enviarlo se queda una notificación fija con "Estoy bien, cancelar SOS",
 * para que el círculo sepa cuanto antes si era una falsa alarma o ya pasó el peligro.
 */
public class Sos extends BroadcastReceiver {
    static final String ACTION_CANCEL = "com.familiagps.SOS_CANCEL";
    private static final int SOS_NOTIF_ID = 4;

    /** Envía el SOS. Bloquea: llamar desde un hilo secundario. */
    static boolean send(Context ctx) {
        boolean ok = Api.sendSos(ctx, "sos");
        if (ok) {
            new Prefs(ctx).setSosActive(true);
            showActive(ctx);
        }
        return ok;
    }

    private static void showActive(Context ctx) {
        LocationService.createChannels(ctx);
        PendingIntent cancel = PendingIntent.getBroadcast(ctx, 7,
                new Intent(ctx, Sos.class).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(ctx, LocationService.CH_ALERTS)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("SOS enviado a tu círculo")
                .setContentText("Si ya estás bien, avísales desde aquí.")
                .setOngoing(true)
                .setCategory(Notification.CATEGORY_STATUS)
                .addAction(new Notification.Action.Builder(null, "Estoy bien, cancelar SOS", cancel).build())
                .build();
        ctx.getSystemService(NotificationManager.class).notify(SOS_NOTIF_ID, n);
    }

    @Override public void onReceive(Context ctx, Intent intent) {
        if (!ACTION_CANCEL.equals(intent.getAction())) return;
        final PendingResult result = goAsync();
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                Prefs p = new Prefs(app);
                JSONObject body = new JSONObject();
                body.put("deviceId", p.deviceId());
                body.put("name", p.name());
                if (Api.post(p.server(), p.code(), "/api/sos/cancel", body) == 200) {
                    p.setSosActive(false);
                    app.getSystemService(NotificationManager.class).cancel(SOS_NOTIF_ID);
                }
            } catch (Exception ignored) {
                // Sin conexión: la notificación sigue ahí para reintentarlo.
            } finally {
                result.finish();
            }
        }, "familiagps-sos-cancel").start();
    }
}
