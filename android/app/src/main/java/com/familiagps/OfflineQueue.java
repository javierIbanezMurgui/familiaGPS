package com.familiagps;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Ubicaciones que no se pudieron enviar (servidor apagado, sin cobertura…). Se guardan en un
 * fichero del móvil, una por línea, y se envían en bloques en cuanto el servidor vuelve a responder.
 * Usar solo desde el hilo de red del servicio (no es seguro llamarla desde varios hilos a la vez).
 */
final class OfflineQueue {
    private static final String TAG = "FamiliaGPS";
    private static final int MAX_POINTS = 20_000; // ~2-3 días quieto, o ~40 h en movimiento
    private static final int BATCH = 200;          // cabe de sobra en el límite de 64 KB del servidor
    private static final long MIN_GAP_MS = 30_000; // en movimiento basta un punto cada 30 s para la ruta

    private final File file;
    private long lastQueuedTime;

    OfflineQueue(Context ctx) {
        file = new File(ctx.getFilesDir(), "pendientes.jsonl");
    }

    /** Guarda una ubicación que no se pudo enviar (solo los datos del punto). */
    void add(JSONObject body) {
        long t = body.optLong("time");
        if (t - lastQueuedTime < MIN_GAP_MS && t >= lastQueuedTime) return;
        lastQueuedTime = t;
        JSONObject p = new JSONObject();
        try {
            for (String k : new String[]{"lat", "lon", "time", "accuracy", "speed", "battery", "charging"}) {
                if (body.has(k)) p.put(k, body.get(k));
            }
            try (Writer w = new OutputStreamWriter(new FileOutputStream(file, true), StandardCharsets.UTF_8)) {
                w.write(p.toString());
                w.write('\n');
            }
            if (file.length() > MAX_POINTS * 140L) trim();
        } catch (Exception e) {
            Log.w(TAG, "No se pudo guardar la ubicación pendiente: " + e);
        }
    }

    int size() { return read().size(); }

    /**
     * Envía lo pendiente, de lo más antiguo a lo más nuevo. Si un bloque falla se deja para la
     * próxima vez. Devuelve cuántas ubicaciones se enviaron.
     */
    int flush(String server, String code, String deviceId, String name) {
        if (!file.exists() || file.length() == 0) return 0;
        List<String> lines = read();
        int sent = 0;
        while (sent < lines.size()) {
            List<String> chunk = lines.subList(sent, Math.min(sent + BATCH, lines.size()));
            JSONArray points = new JSONArray();
            for (String l : chunk) {
                try { points.put(new JSONObject(l)); } catch (Exception ignored) { } // línea cortada: se descarta
            }
            try {
                JSONObject body = new JSONObject();
                body.put("deviceId", deviceId);
                body.put("name", name);
                body.put("points", points);
                int rc = Api.post(server, code, "/api/locations/batch", body);
                if (rc == 403) { lines.clear(); sent = 0; break; } // ya no está en el círculo: no se guarda más
                if (rc != 200) break;
            } catch (Exception e) {
                break;
            }
            sent += chunk.size();
        }
        write(lines.subList(sent, lines.size()));
        if (sent > 0) Log.i(TAG, "Enviadas " + sent + " ubicaciones guardadas sin conexión");
        return sent;
    }

    private void trim() {
        List<String> lines = read();
        if (lines.size() > MAX_POINTS) write(lines.subList(lines.size() - MAX_POINTS, lines.size()));
    }

    private List<String> read() {
        List<String> out = new ArrayList<>();
        if (!file.exists()) return out;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String l;
            while ((l = r.readLine()) != null) if (!l.isEmpty()) out.add(l);
        } catch (Exception e) {
            Log.w(TAG, "No se pudieron leer las ubicaciones pendientes: " + e);
        }
        return out;
    }

    private void write(List<String> lines) {
        if (lines.isEmpty()) { file.delete(); return; }
        File tmp = new File(file.getPath() + ".tmp");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            for (String l : lines) { w.write(l); w.write('\n'); }
        } catch (Exception e) {
            Log.w(TAG, "No se pudieron guardar las ubicaciones pendientes: " + e);
            return;
        }
        if (!tmp.renameTo(file)) Log.w(TAG, "No se pudo renombrar " + tmp);
    }
}
