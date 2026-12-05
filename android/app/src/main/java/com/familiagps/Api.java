package com.familiagps;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;

import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Llamadas HTTP al servidor de FamiliaGPS. Ejecutar siempre fuera del hilo principal. */
final class Api {
    private Api() {}

    /** Devuelve el código HTTP (200 = bien, 401 = código de círculo incorrecto). */
    static int post(String server, String code, String path, JSONObject body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(server + path).openConnection();
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("X-Circle-Code", code);
            byte[] data = body.toString().getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(data.length);
            try (OutputStream os = c.getOutputStream()) { os.write(data); }
            return c.getResponseCode();
        } finally {
            c.disconnect();
        }
    }

    /**
     * Envía un SOS (kind = "sos") o un posible accidente (kind = "crash") con la última ubicación conocida.
     * Bloquea: llamar desde un hilo secundario. Devuelve true si el servidor lo recibió.
     */
    @SuppressWarnings("MissingPermission")
    static boolean sendSos(Context ctx, String kind) {
        Prefs p = new Prefs(ctx);
        JSONObject body = new JSONObject();
        try {
            body.put("deviceId", p.deviceId());
            body.put("name", p.name());
            body.put("kind", kind);
            if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    || ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
                Location best = null;
                for (String prov : lm.getProviders(true)) {
                    Location l = lm.getLastKnownLocation(prov);
                    if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
                }
                if (best != null) {
                    body.put("lat", best.getLatitude());
                    body.put("lon", best.getLongitude());
                }
            }
            return post(p.server(), p.code(), "/api/sos", body) == 200;
        } catch (Exception e) {
            return false;
        }
    }
}
