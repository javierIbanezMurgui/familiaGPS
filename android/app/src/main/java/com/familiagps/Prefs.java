package com.familiagps;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.UUID;

/** Configuración guardada en el móvil. */
final class Prefs {
    private final SharedPreferences sp;

    Prefs(Context ctx) {
        sp = ctx.getSharedPreferences("config", Context.MODE_PRIVATE);
        if (!sp.contains("deviceId")) {
            sp.edit().putString("deviceId", UUID.randomUUID().toString()).apply();
        }
    }

    String deviceId() { return sp.getString("deviceId", ""); }

    String server() { return sp.getString("server", ""); }
    String code() { return sp.getString("code", ""); }
    String name() { return sp.getString("name", ""); }
    boolean sharing() { return sp.getBoolean("sharing", false); }
    String lastStatus() { return sp.getString("lastStatus", ""); }

    void save(String server, String code, String name) {
        sp.edit().putString("server", server).putString("code", code).putString("name", name).apply();
    }

    void setSharing(boolean on) { sp.edit().putBoolean("sharing", on).apply(); }

    boolean crashDetection() { return sp.getBoolean("crash", true); }
    void setCrashDetection(boolean on) { sp.edit().putBoolean("crash", on).apply(); }

    /** Número del último aviso del círculo recibido (para pedir al servidor los que se pierdan). */
    long lastAlertId() { return sp.getLong("lastAlertId", 0); }
    void setLastAlertId(long id) { sp.edit().putLong("lastAlertId", id).apply(); }

    /** Hay un SOS propio activo (para ofrecer "Estoy bien, cancelar"). */
    boolean sosActive() { return sp.getBoolean("sosActive", false); }
    void setSosActive(boolean on) { sp.edit().putBoolean("sosActive", on).apply(); }

    /** El usuario pulsó «Dejar de compartir»: entonces la app no vuelve a compartir sola al abrirla. */
    boolean userStopped() { return sp.getBoolean("userStopped", false); }
    void setUserStopped(boolean on) { sp.edit().putBoolean("userStopped", on).apply(); }

    boolean configured() { return !server().isEmpty() && !code().isEmpty() && !name().isEmpty(); }

    void setLastStatus(String s) { sp.edit().putString("lastStatus", s).apply(); }

    /** Normaliza la URL del servidor: añade http:// y quita la barra final. */
    static String normalizeServer(String s) {
        s = s.trim();
        if (s.isEmpty()) return s;
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://" + s;
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }
}
