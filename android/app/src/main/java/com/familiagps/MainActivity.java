package com.familiagps;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private static final int REQ_FOREGROUND = 1;
    private static final int REQ_BACKGROUND = 2;
    static final String ACTION_RESUME = "com.familiagps.RESUME";

    private Prefs prefs;
    private WebView web;
    private View settings;
    private EditText server, code, name;
    private Switch crash;
    private Button toggle, autostart;
    private TextView status;
    private String loadedUrl;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresher = new Runnable() {
        @Override public void run() { refresh(); handler.postDelayed(this, 1500); }
    };

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        prefs = new Prefs(this);
        web = findViewById(R.id.web);
        settings = findViewById(R.id.settings);
        server = findViewById(R.id.server);
        code = findViewById(R.id.code);
        name = findViewById(R.id.name);
        crash = findViewById(R.id.crash);
        toggle = findViewById(R.id.toggle);
        status = findViewById(R.id.status);
        autostart = findViewById(R.id.autostart);
        autostart.setOnClickListener(v -> Xiaomi.openAutostartSettings(this));

        server.setText(prefs.server());
        code.setText(prefs.code());
        name.setText(prefs.name().isEmpty() ? Build.MODEL : prefs.name());
        crash.setChecked(prefs.crashDetection());
        crash.setOnCheckedChangeListener((v, on) -> prefs.setCrashDetection(on));

        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        web.setWebChromeClient(new WebChromeClient()); // muestra los confirm()/prompt() de la web
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                Uri u = req.getUrl();
                Uri home = Uri.parse(prefs.server());
                if (u.getHost() != null && u.getHost().equals(home.getHost())) return false;
                startActivity(new Intent(Intent.ACTION_VIEW, u)); // p. ej. «Cómo llegar» en Google Maps
                return true;
            }
        });

        toggle.setOnClickListener(v -> {
            if (prefs.sharing()) {
                startService(new Intent(this, LocationService.class).setAction(LocationService.ACTION_STOP));
            } else if (prefs.configured()) {
                askForegroundPermissions();
            } else {
                showSettings(true);
            }
        });
        findViewById(R.id.sos).setOnClickListener(v -> confirmSos());
        findViewById(R.id.openSettings).setOnClickListener(v -> showSettings(settings.getVisibility() != View.VISIBLE));
        findViewById(R.id.saveSettings).setOnClickListener(v -> {
            if (saveForm()) { showSettings(false); if (!prefs.sharing()) askForegroundPermissions(); }
        });
        findViewById(R.id.battery).setOnClickListener(v -> askIgnoreBatteryOptimizations());

        showSettings(!prefs.configured());
        // Por defecto la app comparte al abrirla, salvo que el usuario lo parase a propósito.
        if (b == null && prefs.configured() && !prefs.sharing() && !prefs.userStopped()) askForegroundPermissions();
    }

    @Override protected void onResume() {
        super.onResume();
        // Si compartías y el sistema cerró el servicio, con la app en pantalla sí se puede relanzar.
        if (prefs.sharing() && prefs.configured() && !LocationService.running) LocationService.start(this);
        handler.post(refresher);
    }
    @Override protected void onPause() { handler.removeCallbacks(refresher); super.onPause(); }

    @Override public void onBackPressed() {
        if (settings.getVisibility() == View.VISIBLE && prefs.configured()) showSettings(false);
        else super.onBackPressed();
    }

    private void showSettings(boolean show) {
        settings.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) loadMap();
    }

    private void loadMap() {
        if (!prefs.configured()) return;
        String url = prefs.server() + "/#code=" + Uri.encode(prefs.code());
        if (!url.equals(loadedUrl)) { loadedUrl = url; web.loadUrl(url); }
    }

    private boolean saveForm() {
        String s = Prefs.normalizeServer(server.getText().toString());
        String c = code.getText().toString().trim().toUpperCase();
        String n = name.getText().toString().trim();
        if (s.isEmpty() || c.isEmpty() || n.isEmpty()) {
            Toast.makeText(this, "Rellena servidor, código y nombre", Toast.LENGTH_SHORT).show();
            return false;
        }
        server.setText(s);
        prefs.save(s, c, n);
        return true;
    }

    private void refresh() {
        boolean on = prefs.sharing();
        toggle.setText(on ? "● Compartiendo" : "Compartir ubicación");
        toggle.setAlpha(on ? 1f : 0.85f);
        server.setEnabled(!on);
        code.setEnabled(!on);
        name.setEnabled(!on);
        autostart.setVisibility(Boolean.FALSE.equals(Xiaomi.autostartAllowed(this)) ? View.VISIBLE : View.GONE);
        String s = prefs.lastStatus();
        status.setText(on ? "● Compartiendo ubicación\n" + s : (s.isEmpty() ? "No estás compartiendo tu ubicación" : s));
    }

    // ---------- SOS ----------

    private void confirmSos() {
        if (!prefs.configured()) { showSettings(true); return; }
        new AlertDialog.Builder(this)
                .setTitle("¿Enviar SOS?")
                .setMessage("Se avisará a todo tu círculo con tu ubicación actual.")
                .setPositiveButton("Enviar SOS", (d, w) -> new Thread(() -> {
                    boolean ok = Sos.send(this);
                    runOnUiThread(() -> Toast.makeText(this,
                            ok ? "SOS enviado a tu círculo. Puedes cancelarlo desde la notificación." : "No se pudo enviar el SOS: sin conexión con el servidor",
                            Toast.LENGTH_LONG).show());
                }).start())
                .setNegativeButton("Cancelar", null)
                .show();
    }

    // ---------- permisos ----------

    private boolean granted(String perm) {
        return checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    private void askForegroundPermissions() {
        List<String> need = new ArrayList<>();
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION);
            need.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (need.isEmpty()) askBackgroundPermission();
        else requestPermissions(need.toArray(new String[0]), REQ_FOREGROUND);
    }

    private void askBackgroundPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) {
            startSharing();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Ubicación en segundo plano")
                .setMessage("Para que tu círculo vea dónde estás con la app cerrada y tras reiniciar el móvil, "
                        + "elige «Permitir todo el tiempo» en la siguiente pantalla.\n\n"
                        + "Siempre verás una notificación mientras compartes, y puedes pararlo cuando quieras.")
                .setPositiveButton("Continuar", (d, w) ->
                        requestPermissions(new String[]{Manifest.permission.ACCESS_BACKGROUND_LOCATION}, REQ_BACKGROUND))
                .setNegativeButton("Solo con la app abierta", (d, w) -> startSharing())
                .show();
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req == REQ_FOREGROUND) {
            if (granted(Manifest.permission.ACCESS_FINE_LOCATION) || granted(Manifest.permission.ACCESS_COARSE_LOCATION)) {
                askBackgroundPermission();
            } else {
                Toast.makeText(this, "Sin permiso de ubicación no se puede compartir", Toast.LENGTH_LONG).show();
            }
        } else if (req == REQ_BACKGROUND) {
            startSharing();
        }
    }

    private void startSharing() {
        prefs.setUserStopped(false);
        prefs.setLastStatus("Buscando ubicación…");
        LocationService.start(this);
        prefs.setSharing(true);
        refresh();
        askXiaomiAutostart();
    }

    /** Pide directamente quedar fuera de la optimización de batería; si no se puede, abre la lista. */
    @SuppressLint("BatteryLife")
    private void askIgnoreBatteryOptimizations() {
        if (getSystemService(android.os.PowerManager.class).isIgnoringBatteryOptimizations(getPackageName())) {
            Toast.makeText(this, "FamiliaGPS ya está fuera de la optimización de batería", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    /** En Xiaomi, sin «Autoinicio en segundo plano» la app no vuelve sola tras reiniciar o si el sistema la cierra. */
    private void askXiaomiAutostart() {
        if (!Boolean.FALSE.equals(Xiaomi.autostartAllowed(this))) return;
        new AlertDialog.Builder(this)
                .setTitle("Un paso más en Xiaomi")
                .setMessage("Para que FamiliaGPS siga compartiendo tras reiniciar el móvil, activa "
                        + "FamiliaGPS en «Autoinicio en segundo plano» en la siguiente pantalla.")
                .setPositiveButton("Abrir", (d, w) -> Xiaomi.openAutostartSettings(this))
                .setNegativeButton("Ahora no", null)
                .show();
    }
}
