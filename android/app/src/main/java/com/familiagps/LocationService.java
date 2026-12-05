package com.familiagps;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.database.ContentObserver;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.TriggerEvent;
import android.hardware.TriggerEventListener;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.Date;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Servicio en primer plano de FamiliaGPS:
 *  - envía la ubicación al servidor, adaptando la frecuencia a si estás parado, andando o conduciendo;
 *  - recibe los avisos del círculo (llegadas, salidas, SOS…) y los muestra como notificaciones;
 *  - mientras conduces: frenazos, acelerones, uso del móvil y detección de accidentes (experimental).
 * Mientras está activo, Android muestra una notificación fija: quien lleva el móvil
 * siempre sabe que está compartiendo su ubicación y puede detenerlo desde ahí.
 */
public class LocationService extends Service implements LocationListener, SensorEventListener {
    static final String TAG = "FamiliaGPS";
    static final String ACTION_STOP = "com.familiagps.STOP";
    static final String ACTION_CRASH_OK = "com.familiagps.CRASH_OK";
    static final String ACTION_HEARTBEAT = "com.familiagps.HEARTBEAT";
    static final String ACTION_CRASH_HELP = "com.familiagps.CRASH_HELP";

    static final String CH_SHARING = "sharing";
    static final String CH_ALERTS = "alerts";
    static final String CH_URGENT = "urgent";        // SOS y accidentes: suena como una alarma
    private static final String CH_CRASH_OLD = "crash"; // canal de versiones anteriores, se borra
    private static final int NOTIF_ID = 1;
    private static final int CRASH_NOTIF_ID = 2;

    /** Si el servicio está vivo en este proceso (lo usa el vigilante para relanzarlo). */
    static volatile boolean running;

    // ---- Estados de movimiento ----
    static final int STATIONARY = 0, MOVING = 1, DRIVING = 2;
    private static final String[] MOTION_NAMES = {"stationary", "moving", "driving"};

    private static final long STATIONARY_AFTER_MS = 5 * 60_000;  // sin desplazarse 5 min -> parado
    private static final long DRIVE_END_AFTER_MS = 3 * 60_000;   // sin velocidad de coche 3 min -> fin de conducción
    private static final float MOVE_MIN_DISPLACEMENT_M = 75f;    // desplazamiento mínimo para considerar que te mueves
    private static final float MAX_ANCHOR_ACCURACY_M = 100f;     // lecturas peores no cuentan para el movimiento
    private static final float DRIVING_SPEED_MS = 6.7f;          // ~24 km/h: a partir de aquí es un vehículo

    private static final long HEARTBEAT_MS = 5 * 60_000;         // reenvía cada 5 min aunque no se mueva
    private static final long TICK_MS = 60_000;                  // revisa el estado cada minuto
    private static final long MIN_SEND_MS = 7_500;

    // ---- "Actualizar ahora" ----
    private static final long REFRESH_MAX_MS = 30_000;       // tiempo máximo buscando una lectura buena
    private static final float REFRESH_GOOD_ACCURACY_M = 30f; // con esta precisión se envía ya
    private static final long REFRESH_MIN_GAP_MS = 10_000;

    // ---- Eventos de conducción (a partir de la velocidad del GPS) ----
    private static final float HARD_BRAKE_MS2 = -3.2f;  // ~ -11,5 km/h por segundo
    private static final float HARD_ACCEL_MS2 = 3.6f;   // ~ +13 km/h por segundo
    private static final long EVENT_SUPPRESS_MS = 10_000;
    private static final long PHONE_USE_SUPPRESS_MS = 25_000;
    private static final float EVENT_MAX_ACCURACY_M = 20f;
    private static final float EVENT_MIN_SPEED_MS = 2.2f;

    // ---- Detección de accidentes (heurística, sin modelo de IA) ----
    private static final float CRASH_MIN_SPEED_MS = 11.2f;      // ~40 km/h justo antes del golpe
    private static final long CRASH_PRE_WINDOW_MS = 10_000;
    private static final float IMPACT_G = 3.0f;                 // pico de aceleración para sospechar
    private static final float SEVERE_IMPACT_G = 6.0f;          // tan fuerte que no exigimos ver el frenazo
    private static final long CRASH_CONFIRM_MS = 15_000;        // tras el golpe, ¿el vehículo se ha parado?
    private static final float CRASH_STOPPED_SPEED_MS = 2.5f;
    private static final long CRASH_COUNTDOWN_MS = 60_000;

    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AtomicInteger notifIds = new AtomicInteger(100);
    private LocationManager lm;
    private SensorManager sm;
    private Prefs prefs;

    private Location best, anchor, prevGps;
    private int motion = MOVING, appliedMode = -1;
    private long lastSent, lastDisplacementMs, lastDrivingSpeedMs, lastFastMs;
    private long lastBrakeMs, lastAccelMs, lastPhoneUseMs;
    private long impactMs, lastFixMs;
    private float impactPeakG;
    private boolean sensorOn, crashPending, sigMotionArmed, phoneReceiverOn, refreshing, statusReceiverOn;
    private long lastRefreshMs;
    private PowerManager.WakeLock heartbeatLock;
    private OfflineQueue offline; // solo desde el hilo de red
    private Location refreshBest;
    private String lastStatusJson = "";
    private volatile boolean streaming;
    private volatile HttpURLConnection stream;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            evaluateMotion(System.currentTimeMillis());
            sendStatus(false); // por si algún cambio no avisa (inicio automático, optimización de batería…)
            if (best != null && System.currentTimeMillis() - lastSent >= HEARTBEAT_MS - 1000) send(best);
            handler.postDelayed(this, TICK_MS);
        }
    };
    private final Runnable crashTimeout = () -> {
        if (!crashPending) return;
        crashPending = false;
        notifManager().cancel(CRASH_NOTIF_ID);
        net.execute(() -> Api.sendSos(this, "crash"));
    };
    private final Runnable crashConfirm = this::confirmImpact;
    /** Envía la mejor lectura cuando pasa el mínimo entre envíos (si no, una lectura nueva se perdería). */
    private final Runnable sendPending = () -> { if (best != null) send(best); };
    private final Runnable refreshTimeout = this::finishRefresh;

    /** Listener aparte para "Actualizar ahora": no interfiere con las peticiones del modo actual. */
    private final LocationListener refreshListener = new LocationListener() {
        @Override public void onLocationChanged(Location loc) {
            if (!refreshing) return;
            if (refreshBest == null || (loc.hasAccuracy() && loc.getAccuracy() < refreshBest.getAccuracy())) refreshBest = loc;
            onLocationChanged0(loc);
            if (loc.hasAccuracy() && loc.getAccuracy() <= REFRESH_GOOD_ACCURACY_M) finishRefresh();
        }
        @Override public void onProviderEnabled(String provider) { }
        @Override public void onProviderDisabled(String provider) { }
    };

    /** Si el usuario apaga el GPS o activa el ahorro de batería, el círculo lo sabe enseguida. */
    private final BroadcastReceiver statusChanges = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (LocationManager.PROVIDERS_CHANGED_ACTION.equals(i.getAction())) { appliedMode = -1; applyMode(); }
            sendStatus(false);
        }
    };

    /** Ahorro de batería propio de Xiaomi/HyperOS, que no emite el aviso estándar de Android. */
    private final ContentObserver xiaomiPowerSave = new ContentObserver(handler) {
        @Override public void onChange(boolean selfChange) { sendStatus(false); }
    };

    /** Sensor de "movimiento significativo": casi no gasta batería y despierta al empezar a moverse. */
    private final TriggerEventListener sigMotion = new TriggerEventListener() {
        @Override public void onTrigger(TriggerEvent event) {
            sigMotionArmed = false;
            handler.post(() -> {
                lastDisplacementMs = System.currentTimeMillis();
                setMotion(MOVING);
            });
        }
    };

    /** Desbloqueo del móvil mientras se conduce = posible uso al volante. */
    private final BroadcastReceiver phoneUse = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            long now = System.currentTimeMillis();
            if (motion != DRIVING || now - lastPhoneUseMs < PHONE_USE_SUPPRESS_MS) return;
            Location l = best;
            if (l == null || !l.hasSpeed() || l.getSpeed() < DRIVING_SPEED_MS || now - l.getTime() > 30_000) return;
            lastPhoneUseMs = now;
            sendEvent("phone_use", l, 0);
        }
    };

    static void start(Context ctx) {
        ctx.startForegroundService(new Intent(ctx, LocationService.class));
    }

    @Override public void onCreate() {
        super.onCreate();
        running = true;
        prefs = new Prefs(this);
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        offline = new OfflineQueue(this);
        sm = (SensorManager) getSystemService(SENSOR_SERVICE);
        createChannels(this);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) { stopSharing(); return START_NOT_STICKY; }
        if (ACTION_CRASH_OK.equals(action)) { cancelCrash(); return START_STICKY; }
        if (ACTION_CRASH_HELP.equals(action)) { handler.removeCallbacks(crashTimeout); crashPending = true; crashTimeout.run(); return START_STICKY; }
        if (ACTION_HEARTBEAT.equals(action) && appliedMode >= 0) { heartbeat(); return START_STICKY; }

        Notification n = buildSharingNotification();
        if (!hasLocationPermission()) {
            // Android 14+ no deja arrancar un servicio de tipo "ubicación" sin el permiso (SecurityException),
            // y hay que llamar a startForeground igualmente: se usa un servicio corto solo para avisar.
            Log.w(TAG, "Sin permiso de ubicación: aviso al círculo y me paro");
            try {
                if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE);
                else startForeground(NOTIF_ID, n);
            } catch (RuntimeException e) { Log.w(TAG, "startForeground sin permiso: " + e); }
            sendStatus(true); // el círculo verá "ha quitado el permiso de ubicación"
            prefs.setSharing(false);
            prefs.setLastStatus("Falta el permiso de ubicación");
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
        } else {
            startForeground(NOTIF_ID, n);
        }
        prefs.setSharing(true);
        WatchdogJob.schedule(this);
        if (appliedMode < 0) {
            lastDisplacementMs = System.currentTimeMillis();
            applyMode();
            handler.removeCallbacks(tick);
            handler.postDelayed(tick, TICK_MS);
        }
        setStatusReceiver(true);
        sendStatus(false);
        startAlertStream();
        scheduleHeartbeat();
        return START_STICKY;
    }

    // ---------------------------------------------------------------- latido con el móvil dormido

    /**
     * Con la pantalla bloqueada, el móvil duerme el procesador y los temporizadores normales
     * (handler.postDelayed) no corren: en un Samsung A12 con ahorro de energía la app pasó
     * 20 min sin enviar nada. Una alarma "aunque esté en reposo" lo despierta cada 5 min
     * (en reposo profundo Android puede espaciarla hasta ~10 min).
     */
    private void scheduleHeartbeat() {
        AlarmManager am = getSystemService(AlarmManager.class);
        am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + HEARTBEAT_MS, heartbeatIntent());
    }

    private PendingIntent heartbeatIntent() {
        return PendingIntent.getService(this, 7, new Intent(this, LocationService.class).setAction(ACTION_HEARTBEAT),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** Despierto por la alarma: mantiene el procesador encendido lo justo para leer y enviar. */
    private void heartbeat() {
        if (heartbeatLock == null) {
            heartbeatLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FamiliaGPS:latido");
            heartbeatLock.setReferenceCounted(false);
        }
        heartbeatLock.acquire(REFRESH_MAX_MS + 15_000); // se suelta sola aunque algo falle
        Log.i(TAG, "Latido (móvil en reposo)");
        scheduleHeartbeat();
        evaluateMotion(System.currentTimeMillis());
        sendStatus(false);
        if (!refreshing) {
            lastRefreshMs = 0;
            startRefresh(motion != STATIONARY); // parado: solo red, que gasta mucho menos que el GPS
        }
    }

    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    // ---------------------------------------------------------------- modos de localización

    /**
     * Pide ubicaciones según el estado:
     *  - PARADO: sin GPS. Red cada 2 min (o 50 m), ubicaciones "pasivas" que piden otras apps,
     *    y el sensor de movimiento significativo para despertar en cuanto te mueves.
     *  - EN MOVIMIENTO: GPS cada 5 s o 10 m.
     *  - CONDUCIENDO: GPS cada segundo, necesario para frenazos, acelerones y accidentes.
     */
    @SuppressWarnings("MissingPermission")
    private void applyMode() {
        if (appliedMode == motion) return;
        appliedMode = motion;
        lm.removeUpdates(this);
        boolean gps = lm.isProviderEnabled(LocationManager.GPS_PROVIDER);
        boolean network = lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        Log.i(TAG, "Modo " + MOTION_NAMES[motion] + " (gps=" + gps + ", red=" + network + ")");
        try {
            switch (motion) {
                case DRIVING:
                    if (gps) request(LocationManager.GPS_PROVIDER, 1_000, 0);
                    if (network) request(LocationManager.NETWORK_PROVIDER, 30_000, 50);
                    break;
                case MOVING:
                    if (gps) request(LocationManager.GPS_PROVIDER, 5_000, 10);
                    if (network) request(LocationManager.NETWORK_PROVIDER, 15_000, 15);
                    break;
                default:
                    if (network) request(LocationManager.NETWORK_PROVIDER, 2 * 60_000, 50);
                    else if (gps) request(LocationManager.GPS_PROVIDER, 5 * 60_000, 50);
                    if (lm.getProvider(LocationManager.PASSIVE_PROVIDER) != null) {
                        request(LocationManager.PASSIVE_PROVIDER, 30_000, 25);
                    }
            }
            if (best == null) {
                // Solo la más reciente de las últimas conocidas: la del GPS puede tener horas.
                Location newest = null;
                for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                    Location last = lm.isProviderEnabled(p) ? lm.getLastKnownLocation(p) : null;
                    if (last != null && (newest == null || last.getTime() > newest.getTime())) newest = last;
                }
                if (newest != null) onLocationChanged(newest);
            }
        } catch (SecurityException | IllegalArgumentException ignored) { }
        armSignificantMotion(motion == STATIONARY);
        setPhoneUseReceiver(motion == DRIVING);
        updateCrashSensor();
    }

    @SuppressWarnings("MissingPermission")
    private void request(String provider, long minTimeMs, float minDistanceM) {
        lm.requestLocationUpdates(provider, minTimeMs, minDistanceM, this, Looper.getMainLooper());
    }

    private void setMotion(int m) {
        if (m == motion) return;
        motion = m;
        applyMode();
        if (best != null) send(best); // el círculo ve enseguida el cambio de estado
    }

    /** Decide si estás parado, en movimiento o conduciendo con la última lectura y el tiempo pasado. */
    private void evaluateMotion(long now) {
        if (motion == DRIVING && now - lastDrivingSpeedMs > DRIVE_END_AFTER_MS) {
            setMotion(MOVING);
        }
        if (motion != STATIONARY && now - lastDisplacementMs > STATIONARY_AFTER_MS
                && now - lastDrivingSpeedMs > STATIONARY_AFTER_MS) {
            setMotion(STATIONARY);
        }
    }

    private void armSignificantMotion(boolean on) {
        Sensor s = sm.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION);
        if (s == null) return;
        if (on && !sigMotionArmed) sigMotionArmed = sm.requestTriggerSensor(sigMotion, s);
        else if (!on && sigMotionArmed) { sm.cancelTriggerSensor(sigMotion, s); sigMotionArmed = false; }
    }

    private void setPhoneUseReceiver(boolean on) {
        if (on == phoneReceiverOn) return;
        if (on) {
            IntentFilter f = new IntentFilter(Intent.ACTION_USER_PRESENT);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) registerReceiver(phoneUse, f, RECEIVER_NOT_EXPORTED);
            else registerReceiver(phoneUse, f);
        } else {
            unregisterReceiver(phoneUse);
        }
        phoneReceiverOn = on;
    }

    // ---------------------------------------------------------------- ubicación

    @Override public void onLocationChanged(Location loc) { onLocationChanged0(loc); }

    private void onLocationChanged0(Location loc) {
        long now = System.currentTimeMillis();
        Log.d(TAG, "Lectura " + loc.getProvider() + " ±" + Math.round(loc.getAccuracy()) + " m, "
                + (loc.hasSpeed() ? loc.getSpeed() + " m/s, " : "") + "de hace " + (now - loc.getTime()) / 1000 + " s");
        if (LocationManager.GPS_PROVIDER.equals(loc.getProvider())) onGpsFix(loc, now);

        // Movimiento: desplazamiento real respecto a un punto de anclaje, con lecturas fiables.
        if (loc.hasAccuracy() && loc.getAccuracy() <= MAX_ANCHOR_ACCURACY_M) {
            if (anchor == null) {
                anchor = loc;
            } else if (loc.distanceTo(anchor) > Math.max(MOVE_MIN_DISPLACEMENT_M, loc.getAccuracy() + anchor.getAccuracy())) {
                anchor = loc;
                lastDisplacementMs = now;
                if (motion == STATIONARY) setMotion(MOVING);
            }
        }
        if (loc.hasSpeed() && loc.getSpeed() >= DRIVING_SPEED_MS && (!loc.hasAccuracy() || loc.getAccuracy() <= 50)) {
            lastDrivingSpeedMs = now;
            lastDisplacementMs = now;
            if (motion != DRIVING) setMotion(DRIVING);
        }
        evaluateMotion(now);

        // Se queda con la mejor lectura: la más reciente, salvo que sea mucho menos precisa.
        if (best != null) {
            long dt = loc.getTime() - best.getTime();
            boolean muchNewer = dt > 2 * 60_000;
            boolean lessAccurate = loc.getAccuracy() > best.getAccuracy() * 2 && loc.getAccuracy() > 50;
            if (dt < 0 || (!muchNewer && lessAccurate)) return;
        }
        best = loc;
        if (now - lastSent >= MIN_SEND_MS) send(loc);
        else {
            handler.removeCallbacks(sendPending);
            handler.postDelayed(sendPending, MIN_SEND_MS - (now - lastSent));
        }
    }

    /** Frenazos y acelerones: cambio de velocidad entre dos lecturas GPS seguidas y precisas. */
    private void onGpsFix(Location loc, long now) {
        lastFixMs = SystemClock.elapsedRealtime();
        if (loc.hasSpeed() && loc.getSpeed() >= CRASH_MIN_SPEED_MS) lastFastMs = SystemClock.elapsedRealtime();
        Location prev = prevGps;
        prevGps = loc;
        if (prev == null || motion != DRIVING || !loc.hasSpeed() || !prev.hasSpeed()) return;
        if (!loc.hasAccuracy() || loc.getAccuracy() > EVENT_MAX_ACCURACY_M) return;
        double dt = (loc.getElapsedRealtimeNanos() - prev.getElapsedRealtimeNanos()) / 1e9;
        if (dt < 0.5 || dt > 3) return;
        float v0 = prev.getSpeed(), v1 = loc.getSpeed();
        if (Math.max(v0, v1) < EVENT_MIN_SPEED_MS || Math.max(v0, v1) > 70) return;
        float a = (float) ((v1 - v0) / dt);
        if (a <= HARD_BRAKE_MS2 && now - lastBrakeMs > EVENT_SUPPRESS_MS) {
            lastBrakeMs = now;
            sendEvent("hard_brake", loc, a);
        } else if (a >= HARD_ACCEL_MS2 && now - lastAccelMs > EVENT_SUPPRESS_MS) {
            lastAccelMs = now;
            sendEvent("hard_accel", loc, a);
        }
    }

    @Override public void onProviderEnabled(String provider) { appliedMode = -1; applyMode(); }
    @Override public void onProviderDisabled(String provider) { }

    private void send(Location loc) {
        handler.removeCallbacks(sendPending);
        lastSent = System.currentTimeMillis();
        final String server = prefs.server(), code = prefs.code();
        final JSONObject body = new JSONObject();
        try {
            body.put("deviceId", prefs.deviceId());
            body.put("name", prefs.name());
            body.put("lat", loc.getLatitude());
            body.put("lon", loc.getLongitude());
            body.put("time", loc.getTime());
            body.put("motion", MOTION_NAMES[motion]);
            body.put("status", buildStatus());
            if (loc.hasAccuracy()) body.put("accuracy", (double) loc.getAccuracy());
            if (loc.hasSpeed()) body.put("speed", (double) loc.getSpeed());
            BatteryManager bm = (BatteryManager) getSystemService(BATTERY_SERVICE);
            int pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            if (pct >= 0 && pct <= 100) body.put("battery", (double) pct);
            body.put("charging", bm.isCharging());
        } catch (Exception ignored) { }

        net.execute(() -> {
            String time = DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date());
            String status;
            try {
                int rc = Api.post(server, code, "/api/location", body);
                if (rc == 200) offline.flush(server, code, prefs.deviceId(), prefs.name()); // lo guardado sin conexión
                else if (rc >= 500) offline.add(body); // servidor caído o reiniciándose (Tailscale responde 502)
                status = rc == 200 ? "Última actualización enviada: " + time
                        : rc == 401 ? "El servidor rechaza el código de círculo"
                        : rc == 403 ? "Te han quitado del círculo: pide que te vuelvan a admitir"
                        : rc == 429 ? "Demasiados intentos con un código incorrecto: revisa el código y espera una hora"
                        : rc >= 500 ? "El servidor no está en marcha (" + time + "): se guarda en el móvil y se enviará al volver"
                        : "El servidor respondió con error " + rc;
            } catch (Exception e) {
                offline.add(body);
                status = "Sin conexión con el servidor (" + time + "): se guarda en el móvil y se enviará al volver";
            }
            prefs.setLastStatus(status);
            Log.i(TAG, "Ubicación (" + body.optString("motion") + ") -> " + status);
        });
    }

    private void sendEvent(String type, Location loc, float value) {
        final String server = prefs.server(), code = prefs.code();
        final JSONObject body = new JSONObject();
        try {
            body.put("deviceId", prefs.deviceId());
            body.put("type", type);
            body.put("time", System.currentTimeMillis());
            body.put("lat", loc.getLatitude());
            body.put("lon", loc.getLongitude());
            if (loc.hasSpeed()) body.put("speed", (double) loc.getSpeed());
            body.put("value", (double) value);
        } catch (Exception ignored) { }
        net.execute(() -> { try { Api.post(server, code, "/api/event", body); } catch (Exception ignored) { } });
    }

    // ---------------------------------------------------------------- avisos del círculo

    /**
     * Mantiene abierta la conexión /api/stream y convierte cada aviso en una notificación.
     * Recuerda el número del último aviso recibido: al reconectar, el servidor reenvía los perdidos.
     */
    private void startAlertStream() {
        if (streaming) return;
        streaming = true;
        Thread t = new Thread(() -> {
            long backoff = 2000;
            while (streaming) {
                try {
                    String url = prefs.server() + "/api/stream?code="
                            + URLEncoder.encode(prefs.code(), StandardCharsets.UTF_8.name())
                            + "&device=" + URLEncoder.encode(prefs.deviceId(), StandardCharsets.UTF_8.name());
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(10000);
                    c.setReadTimeout(70000); // el servidor manda un ping cada 25 s
                    long lastId = prefs.lastAlertId();
                    if (lastId > 0) c.setRequestProperty("Last-Event-ID", Long.toString(lastId));
                    stream = c;
                    if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
                    Log.i(TAG, "Conexión de avisos abierta");
                    backoff = 2000;
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                        String line, event = null, id = null;
                        StringBuilder data = new StringBuilder();
                        while (streaming && (line = r.readLine()) != null) {
                            if (line.isEmpty()) {
                                if ("alert".equals(event)) onAlert(data.toString(), id);
                                else if ("command".equals(event)) onCommand(data.toString());
                                event = null; id = null; data.setLength(0);
                            } else if (line.startsWith("event:")) {
                                event = line.substring(6).trim();
                            } else if (line.startsWith("id:")) {
                                id = line.substring(3).trim();
                            } else if (line.startsWith("data:")) {
                                data.append(line.substring(5).trim());
                            }
                        }
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Conexión de avisos cortada: " + e);
                } finally {
                    HttpURLConnection c = stream;
                    if (c != null) c.disconnect();
                }
                if (!streaming) break;
                try { Thread.sleep(backoff); } catch (InterruptedException e) { break; }
                backoff = Math.min(backoff * 2, 60_000);
            }
        }, "familiagps-alerts");
        t.start();
    }

    private void onAlert(String json, String id) {
        try {
            // El servidor solo reenvía avisos posteriores al último recibido, así que basta con guardarlo.
            // (Si el número baja es que el servidor se ha reiniciado desde cero: también vale.)
            if (id != null) prefs.setLastAlertId(Long.parseLong(id));
            JSONObject a = new JSONObject(json);
            Log.i(TAG, "Aviso " + id + ": " + a.optString("type") + " " + a.optString("text"));
            if (prefs.deviceId().equals(a.optString("deviceId"))) return; // no me aviso de mí mismo
            String type = a.optString("type");
            boolean urgent = "sos".equals(type) || "crash".equals(type);
            Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            if (a.has("lat")) open.putExtra("lat", a.optDouble("lat")).putExtra("lon", a.optDouble("lon"));
            int nid = notifIds.incrementAndGet();
            PendingIntent pi = PendingIntent.getActivity(this, nid, open,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder b = new Notification.Builder(this, urgent ? CH_URGENT : CH_ALERTS)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(urgent ? "¡Aviso urgente!" : "FamiliaGPS")
                    .setContentText(a.optString("text"))
                    .setStyle(new Notification.BigTextStyle().bigText(a.optString("text")))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setCategory(urgent ? Notification.CATEGORY_ALARM : Notification.CATEGORY_STATUS);
            if (urgent) b.setFullScreenIntent(pi, true); // en pantalla completa si el sistema lo permite
            notifManager().notify(nid, b.build());
        } catch (Exception ignored) { }
    }

    // ---------------------------------------------------------------- órdenes del círculo

    /** Órdenes que llegan por la conexión en tiempo real. De momento: "refresh" (Actualizar ahora). */
    private void onCommand(String json) {
        try {
            JSONObject c = new JSONObject(json);
            if (!prefs.deviceId().equals(c.optString("deviceId"))) return;
            Log.i(TAG, "Orden recibida: " + c.optString("type"));
            if ("refresh".equals(c.optString("type"))) handler.post(() -> startRefresh(true));
        } catch (Exception ignored) { }
    }

    /**
     * Enciende el GPS (y la red) durante como mucho 30 s. Envía enseguida la última lectura
     * que tenga y, en cuanto consigue una de 30 m o mejor, la envía y apaga el GPS extra.
     */
    @SuppressWarnings("MissingPermission")
    private void startRefresh(boolean useGps) {
        long now = System.currentTimeMillis();
        if (refreshing || now - lastRefreshMs < REFRESH_MIN_GAP_MS || !hasLocationPermission()) return;
        lastRefreshMs = now;
        Log.i(TAG, "Actualizar ahora: buscando una lectura buena" + (useGps ? "" : " (solo red)"));
        refreshing = true;
        refreshBest = null;
        if (best != null) send(best); // respuesta inmediata con lo que hay
        try {
            for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                if (!useGps && p.equals(LocationManager.GPS_PROVIDER) && lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) continue;
                if (lm.isProviderEnabled(p)) lm.requestLocationUpdates(p, 0, 0, refreshListener, Looper.getMainLooper());
            }
        } catch (SecurityException | IllegalArgumentException ignored) { }
        handler.postDelayed(refreshTimeout, REFRESH_MAX_MS);
    }

    private void finishRefresh() {
        if (!refreshing) return;
        refreshing = false;
        handler.removeCallbacks(refreshTimeout);
        lm.removeUpdates(refreshListener);
        Location l = refreshBest != null ? refreshBest : best;
        Log.i(TAG, "Actualizar ahora terminado: " + (l == null ? "sin lectura" : l.getProvider() + " ±" + Math.round(l.getAccuracy()) + " m"));
        if (l != null) send(l);
        else sendStatus(true);
        // el envío va en otro hilo: se deja un margen antes de soltar el procesador
        if (heartbeatLock != null && heartbeatLock.isHeld()) heartbeatLock.acquire(10_000);
    }

    // ---------------------------------------------------------------- estado del móvil

    /** Lo que puede impedir que la ubicación se actualice: se envía con cada ubicación. */
    private JSONObject buildStatus() {
        JSONObject s = new JSONObject();
        try {
            boolean fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
            boolean coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
            boolean background = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                    || checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED;
            s.put("perm", !(fine || coarse) ? "none" : background ? "always" : "foreground");
            s.put("precise", fine);
            s.put("locationOn", Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? lm.isLocationEnabled()
                    : lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER));
            PowerManager pm = getSystemService(PowerManager.class);
            s.put("powerSave", pm.isPowerSaveMode() || Xiaomi.powerSaveOn(this));
            s.put("batteryOptimized", !pm.isIgnoringBatteryOptimizations(getPackageName()));
            s.put("notifications", notifManager().areNotificationsEnabled());
            Boolean auto = Xiaomi.autostartAllowed(this);
            if (auto != null) s.put("autostart", auto);
        } catch (Exception ignored) { }
        return s;
    }

    /** Envía solo el estado (sin ubicación). Si no ha cambiado, no lo repite salvo que se fuerce. */
    private void sendStatus(boolean force) {
        final JSONObject status = buildStatus();
        String js = status.toString();
        if (!force && js.equals(lastStatusJson)) return;
        lastStatusJson = js;
        Log.i(TAG, "Estado del móvil: " + js);
        final String server = prefs.server(), code = prefs.code();
        final JSONObject body = new JSONObject();
        try {
            body.put("deviceId", prefs.deviceId());
            body.put("status", status);
        } catch (Exception ignored) { }
        try {
            net.execute(() -> { try { Api.post(server, code, "/api/status", body); } catch (Exception ignored) { } });
        } catch (java.util.concurrent.RejectedExecutionException ignored) { }
    }

    private void setStatusReceiver(boolean on) {
        if (on == statusReceiverOn) return;
        if (on) {
            IntentFilter f = new IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION);
            f.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) registerReceiver(statusChanges, f, RECEIVER_NOT_EXPORTED);
            else registerReceiver(statusChanges, f);
            if (Xiaomi.isXiaomi()) {
                try {
                    getContentResolver().registerContentObserver(Xiaomi.powerSaveUri(), false, xiaomiPowerSave);
                } catch (Exception e) { Log.w(TAG, "Sin aviso del ahorro de batería de Xiaomi: " + e); }
            }
        } else {
            unregisterReceiver(statusChanges);
            getContentResolver().unregisterContentObserver(xiaomiPowerSave);
        }
        statusReceiverOn = on;
    }

    // ---------------------------------------------------------------- detección de accidentes

    /** El acelerómetro solo se activa mientras se conduce, para ahorrar batería. */
    private void updateCrashSensor() {
        boolean on = prefs.crashDetection() && motion == DRIVING;
        if (on == sensorOn) return;
        Sensor acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (acc == null) return;
        if (on) sm.registerListener(this, acc, SensorManager.SENSOR_DELAY_GAME); // ~50 muestras/s
        else sm.unregisterListener(this, acc);
        sensorOn = on;
    }

    /**
     * Paso 1: un pico fuerte de aceleración circulando rápido abre una "sospecha".
     * Paso 2 (confirmImpact): unos segundos después, el GPS debe mostrar que el vehículo se ha parado.
     * Un móvil que se cae al suelo del coche da un pico, pero el coche sigue circulando: no se avisa.
     */
    @Override public void onSensorChanged(SensorEvent e) {
        if (crashPending) return;
        float x = e.values[0], y = e.values[1], z = e.values[2];
        float g = (float) (Math.sqrt(x * x + y * y + z * z) / SensorManager.GRAVITY_EARTH);
        long now = SystemClock.elapsedRealtime();
        if (impactMs != 0) {
            if (now - impactMs < 1000) impactPeakG = Math.max(impactPeakG, g);
            return;
        }
        if (g >= IMPACT_G && now - lastFastMs <= CRASH_PRE_WINDOW_MS) {
            impactMs = now;
            impactPeakG = g;
            handler.postDelayed(crashConfirm, CRASH_CONFIRM_MS);
        }
    }

    private void confirmImpact() {
        long impact = impactMs;
        impactMs = 0;
        if (impact == 0 || crashPending) return;
        Location l = prevGps;
        boolean freshFix = lastFixMs > impact && l != null;
        boolean stopped = freshFix && l.hasSpeed() && l.getSpeed() <= CRASH_STOPPED_SPEED_MS;
        boolean noFixButSevere = !freshFix && impactPeakG >= SEVERE_IMPACT_G;
        if (stopped || noFixButSevere) startCrashCountdown();
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }

    private void startCrashCountdown() {
        crashPending = true;
        PendingIntent ok = PendingIntent.getService(this, 3,
                new Intent(this, LocationService.class).setAction(ACTION_CRASH_OK), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent help = PendingIntent.getService(this, 4,
                new Intent(this, LocationService.class).setAction(ACTION_CRASH_HELP), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = PendingIntent.getActivity(this, 5,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CH_URGENT)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("¿Estás bien?")
                .setContentText("Parece que has tenido un accidente. Si no respondes en 60 s avisaremos a tu círculo.")
                .setStyle(new Notification.BigTextStyle().bigText(
                        "Parece que has tenido un accidente. Si no respondes en 60 s avisaremos a tu círculo con tu ubicación."))
                .setCategory(Notification.CATEGORY_ALARM)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setWhen(System.currentTimeMillis() + CRASH_COUNTDOWN_MS)
                .setOngoing(true)
                .setFullScreenIntent(open, true)
                .addAction(new Notification.Action.Builder(null, "Estoy bien", ok).build())
                .addAction(new Notification.Action.Builder(null, "Pedir ayuda", help).build())
                .build();
        notifManager().notify(CRASH_NOTIF_ID, n);
        handler.postDelayed(crashTimeout, CRASH_COUNTDOWN_MS);
    }

    private void cancelCrash() {
        crashPending = false;
        handler.removeCallbacks(crashTimeout);
        notifManager().cancel(CRASH_NOTIF_ID);
    }

    // ---------------------------------------------------------------- parada y notificaciones

    private void stopSharing() {
        prefs.setSharing(false);
        prefs.setUserStopped(true);
        prefs.setLastStatus("Has dejado de compartir tu ubicación");
        WatchdogJob.cancel(this);
        final String server = prefs.server(), code = prefs.code();
        final JSONObject body = new JSONObject();
        try { body.put("deviceId", prefs.deviceId()); } catch (Exception ignored) { }
        net.execute(() -> { try { Api.post(server, code, "/api/stop", body); } catch (Exception ignored) { } });
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        running = false;
        streaming = false;
        HttpURLConnection c = stream;
        if (c != null) new Thread(c::disconnect).start();
        lm.removeUpdates(this);
        sm.unregisterListener(this);
        sensorOn = false;
        armSignificantMotion(false);
        setPhoneUseReceiver(false);
        cancelCrash();
        handler.removeCallbacks(tick);
        getSystemService(AlarmManager.class).cancel(heartbeatIntent());
        if (heartbeatLock != null && heartbeatLock.isHeld()) heartbeatLock.release();
        handler.removeCallbacks(crashConfirm);
        handler.removeCallbacks(refreshTimeout);
        handler.removeCallbacks(sendPending);
        lm.removeUpdates(refreshListener);
        setStatusReceiver(false);
        net.shutdown();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private NotificationManager notifManager() { return getSystemService(NotificationManager.class); }

    static void createChannels(Context ctx) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        NotificationChannel sharing = new NotificationChannel(CH_SHARING, "Compartir ubicación", NotificationManager.IMPORTANCE_LOW);
        sharing.setDescription("Aviso fijo mientras compartes tu ubicación");
        NotificationChannel alerts = new NotificationChannel(CH_ALERTS, "Avisos del círculo", NotificationManager.IMPORTANCE_DEFAULT);
        alerts.setDescription("Llegadas, salidas, batería baja…");
        NotificationChannel urgent = new NotificationChannel(CH_URGENT, "SOS y accidentes", NotificationManager.IMPORTANCE_HIGH);
        urgent.setDescription("Avisos urgentes: suenan aunque el móvil esté en modo vibración");
        urgent.enableVibration(true);
        urgent.setVibrationPattern(new long[]{0, 600, 300, 600, 300, 600});
        urgent.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
        urgent.setBypassDnd(true); // solo tiene efecto si el usuario lo permite en Ajustes
        nm.createNotificationChannel(sharing);
        nm.createNotificationChannel(alerts);
        nm.createNotificationChannel(urgent);
        nm.deleteNotificationChannel(CH_CRASH_OLD);
    }

    private Notification buildSharingNotification() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, LocationService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CH_SHARING)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("FamiliaGPS")
                .setContentText("Compartiendo tu ubicación con tu círculo")
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Dejar de compartir", stop).build())
                .build();
    }
}
