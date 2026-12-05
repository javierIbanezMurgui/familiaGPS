package com.familiagps;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Tras reiniciar el móvil o actualizar la app, retoma la ubicación solo si el usuario la tenía activada. */
public class BootReceiver extends BroadcastReceiver {
    /** Algunos fabricantes (HTC, ciertos Xiaomi…) envían esta acción en el "arranque rápido". */
    private static final String QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON";

    @Override public void onReceive(Context ctx, Intent intent) {
        String a = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)
                && !QUICKBOOT_POWERON.equals(a)) return;
        Prefs p = new Prefs(ctx);
        if (!p.sharing() || p.server().isEmpty()) return;
        WatchdogJob.schedule(ctx);
        WatchdogJob.tryStart(ctx); // si Android lo impide, deja una notificación para reanudar
    }
}
