package com.familiagps;

import android.app.AppOpsManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

/**
 * Xiaomi (MIUI / HyperOS) tiene un permiso propio, «Inicio automático». Sin él, Android no entrega
 * a la app BOOT_COMPLETED ni MY_PACKAGE_REPLACED, así que no se reanuda tras reiniciar o actualizar.
 * Se probó en un Xiaomi 14T Pro con Android 16: el log del sistema dice
 * "process is not permitted to auto start".
 */
final class Xiaomi {
    private Xiaomi() {}

    /** Operación de AppOps que usa MIUI para el inicio automático. */
    private static final int OP_AUTO_START = 10008;

    static boolean isXiaomi() {
        String m = Build.MANUFACTURER;
        return "xiaomi".equalsIgnoreCase(m) || "redmi".equalsIgnoreCase(m) || "poco".equalsIgnoreCase(m);
    }

    /** true/false si se puede saber; null si no es Xiaomi o el sistema no lo dice. */
    static Boolean autostartAllowed(Context ctx) {
        if (!isXiaomi()) return null;
        try {
            AppOpsManager ops = ctx.getSystemService(AppOpsManager.class);
            Object mode = AppOpsManager.class
                    .getMethod("checkOpNoThrow", int.class, int.class, String.class)
                    .invoke(ops, OP_AUTO_START, ctx.getApplicationInfo().uid, ctx.getPackageName());
            return mode instanceof Integer && (Integer) mode == AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * El «Ahorro de batería» de HyperOS no es el de Android: no emite ACTION_POWER_SAVE_MODE_CHANGED
     * y lo guarda en este ajuste (1 = activado). Comprobado en un Xiaomi 14T Pro con Android 16.
     */
    static final String POWER_SAVE_SETTING = "POWER_SAVE_MODE_OPEN";

    static Uri powerSaveUri() { return Settings.System.getUriFor(POWER_SAVE_SETTING); }

    static boolean powerSaveOn(Context ctx) {
        if (!isXiaomi()) return false;
        try {
            return Settings.System.getInt(ctx.getContentResolver(), POWER_SAVE_SETTING, 0) == 1;
        } catch (Exception e) {
            Log.w(LocationService.TAG, "No se puede leer el ahorro de batería de Xiaomi: " + e);
            return false;
        }
    }

    /** Abre la pantalla de «Inicio automático»; si no existe, los ajustes de la app. */
    static void openAutostartSettings(Context ctx) {
        Intent i = new Intent().setComponent(new ComponentName("com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity"));
        try {
            ctx.startActivity(i);
        } catch (Exception e) {
            ctx.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", ctx.getPackageName(), null)));
        }
    }
}
