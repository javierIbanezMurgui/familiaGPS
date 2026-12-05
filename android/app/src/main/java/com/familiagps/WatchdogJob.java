package com.familiagps;

import android.app.ForegroundServiceStartNotAllowedException;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Vigilante: cada ~15 min comprueba que, si el usuario está compartiendo, el servicio de ubicación
 * sigue vivo. Si el sistema lo cerró (falta de memoria, ahorro de batería del fabricante…), lo relanza.
 * El trabajo es "persistente": JobScheduler lo conserva también tras reiniciar el móvil.
 */
public class WatchdogJob extends JobService {
    private static final int JOB_ID = 4242;
    private static final int RESUME_NOTIF_ID = 3;

    static void schedule(Context ctx) {
        JobScheduler js = ctx.getSystemService(JobScheduler.class);
        if (js.getPendingJob(JOB_ID) != null) return;
        js.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(ctx, WatchdogJob.class))
                .setPeriodic(15 * 60_000L)
                .setPersisted(true)
                .build());
    }

    static void cancel(Context ctx) {
        ctx.getSystemService(JobScheduler.class).cancel(JOB_ID);
    }

    @Override public boolean onStartJob(JobParameters params) {
        Prefs p = new Prefs(this);
        if (!p.sharing() || !p.configured()) { cancel(this); return false; }
        if (!LocationService.running) tryStart(this);
        return false;
    }

    @Override public boolean onStopJob(JobParameters params) { return false; }

    /**
     * Intenta arrancar el servicio. Desde segundo plano Android puede impedirlo
     * (Android 12+, salvo que la app esté excluida del ahorro de batería): entonces
     * se muestra una notificación para reanudarlo con un toque.
     */
    static void tryStart(Context ctx) {
        try {
            LocationService.start(ctx);
        } catch (RuntimeException e) {
            boolean blocked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    && e instanceof ForegroundServiceStartNotAllowedException;
            new Prefs(ctx).setLastStatus(blocked
                    ? "Android ha parado la ubicación: toca la notificación para reanudarla"
                    : "No se pudo reanudar la ubicación: abre la app");
            showResumeNotification(ctx);
        }
    }

    private static void showResumeNotification(Context ctx) {
        LocationService.createChannels(ctx);
        PendingIntent open = PendingIntent.getActivity(ctx, 6,
                new Intent(ctx, MainActivity.class).setAction(MainActivity.ACTION_RESUME),
                PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(ctx, LocationService.CH_ALERTS)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("FamiliaGPS se ha detenido")
                .setContentText("Toca para volver a compartir tu ubicación con tu círculo")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build();
        ctx.getSystemService(NotificationManager.class).notify(RESUME_NOTIF_ID, n);
    }
}
