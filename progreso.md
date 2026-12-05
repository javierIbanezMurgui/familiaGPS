# Progreso de FamiliaGPS

Este archivo sirve para retomar el trabajo en otra sesión sin empezar de cero. Última actualización: 4/12/2026 (prueba en un Xiaomi real).

## Qué es

FamiliaGPS es una app propia para compartir la ubicación con la familia, al estilo de Life360, pero **sin dependencias**:

- **App Android** en Java puro, sin Google Play Services ni Firebase.
- **Servidor** en Node.js, sin paquetes de npm.
- **Web** con Leaflet.

El servidor lo alojas tú y los datos se guardan en `server/data.json`. Para cómo usarla, consulta `README.md`.

## Estructura

```
familia-gps/
├─ README.md               resumen técnico y de uso
├─ instrucciones.md        guía para la familia: servidor, código, miembros, ajustes por marca
├─ progreso.md             este archivo
├─ server/
│  ├─ server.js            API + SSE + lugares + avisos (unas 330 líneas)
│  └─ web/index.html       mapa, personas, historial, informe de conducción, lugares, avisos
└─ android/app/src/main/
   ├─ AndroidManifest.xml
   └─ java/com/familiagps/
      ├─ MainActivity.java    pantalla con WebView + ajustes + botón SOS + permisos
      ├─ LocationService.java servicio en primer plano: ubicación, avisos, conducción, accidentes
      ├─ WatchdogJob.java     JobScheduler cada 15 min: relanza el servicio si murió
      ├─ Sos.java             envía el SOS y recibe "Estoy bien, cancelar SOS"
      ├─ BootReceiver.java    reanuda tras reiniciar o actualizar (BOOT_COMPLETED, MY_PACKAGE_REPLACED, QUICKBOOT_POWERON)
      ├─ Api.java             llamadas HTTP (post, sendSos)
      ├─ Xiaomi.java          autoinicio (AppOps 10008) y ahorro de batería propio de HyperOS
      └─ Prefs.java           SharedPreferences (servidor, código, nombre, lastAlertId, sosActive, userStopped…)
```

### API del servidor (cabecera `X-Circle-Code` o `?code=`)

| Ruta | Para qué |
|---|---|
| `POST /api/location` | El móvil envía su ubicación: `deviceId, name, lat, lon, time, accuracy, speed, battery, charging, motion` |
| `POST /api/stop` | Ha dejado de compartir |
| `POST /api/sos` | SOS (`kind: "sos"`) o accidente (`kind: "crash"`) |
| `POST /api/sos/cancel` | "Estoy bien": genera el aviso `sos_cancel` |
| `POST /api/status` | Estado del móvil sin ubicación (`status`: perm, precise, locationOn, powerSave, batteryOptimized, notifications) |
| `POST /api/devices/:id/refresh` | "Actualizar ahora": manda la orden `command` `refresh` por SSE; responde `delivered` y `issues` |
| `POST /api/event` | Evento de conducción: `hard_brake`, `hard_accel` o `phone_use` |
| `GET /api/devices`, `GET /api/devices/:id/history`, `GET /api/devices/:id/events` | Miembros, historial y eventos |
| `POST /api/devices/:id/name` | Renombrar desde la web (`name` vacío = volver al del móvil); el nombre del móvil ya no lo pisa (`customName`, `phoneName`) |
| `DELETE /api/devices/:id` | Quitar del círculo: borra sus datos, corta su SSE y lo mete en `db.removed` (sus peticiones dan 403) |
| `GET /api/removed`, `DELETE /api/removed/:id` | Quitados y "volver a admitir" |
| `GET /api/info` | URLs del servidor en la red local (para "Añadir miembro") |
| `GET/POST /api/places`, `DELETE /api/places/:id` | Lugares |
| `GET /api/alerts` | Últimos 100 avisos |
| `GET /api/stream` | SSE con los eventos `location`, `places`, `alert` (con `id:` = seq), `command` y `removed`. El móvil se conecta con `&device=<id>` y así el servidor sabe si está en línea. Con `Last-Event-ID` o `?since=` reenvía los avisos perdidos del último día |

## Hecho

### Antes de la sesión del 4/12/2026

- Mapa en directo, batería, dirección aproximada (Nominatim) y "hace X min".
- Lugares con avisos de llegada y salida, calculados en el servidor.
- Batería baja, "ha pausado la ubicación", botón SOS e historial de 30 días.
- Informe de conducción en la web: trayectos, km, velocidad máxima y excesos de más de 120 km/h.
- Detección de accidentes básica: más de 4 g a más de 25 km/h, cuenta atrás de 60 s.

### Sesión del 4/12/2026 (ideas sacadas del análisis de Life360, con código propio)

1. **Localización adaptativa** (`LocationService`), con estados `STATIONARY`, `MOVING` y `DRIVING`:
   - **Parado:** sin GPS; red cada 2 min o 50 m, proveedor PASSIVE y sensor `TYPE_SIGNIFICANT_MOTION` para despertar.
   - **En movimiento:** GPS cada 5 s o 10 m.
   - **Conduciendo:** GPS cada 1 s.
   - **Cambios de estado:** pasa a parado tras 5 min sin desplazarse más de 75 m, a conduciendo a partir de 6,7 m/s, y deja de conducir tras 3 min sin esa velocidad.
2. **Lugares con precisión** (`checkPlaces` en el servidor): si el círculo de error de la lectura entero cae dentro o fuera, decide al momento; si hay dudas, exige 2 lecturas seguidas. Se mantiene el margen de salida de 30 m.
3. **Accidentes en dos fases:** pico de al menos 3 g con velocidad de al menos 11,2 m/s en los 10 s anteriores. Después, en 15 s, el GPS tiene que ver menos de 2,5 m/s; si no hay ninguna lectura GPS, vale un pico de al menos 6 g. Luego viene la cuenta atrás de 60 s.
4. **Eventos de conducción** (umbrales de Arity): frenazo a −3,2 m/s² y acelerón a +3,6 m/s², con 10 s de supresión; desbloqueo del móvil conduciendo, con 25 s de supresión. La web los muestra por trayecto y por día.
5. **Canal urgente** `urgent`: sonido de alarma (`USAGE_ALARM`), vibración y pantalla completa. Borra el canal antiguo `crash`.
6. **SOS cancelable** desde la notificación ("Estoy bien, cancelar SOS").
7. **Avisos perdidos:** el SSE lleva `id` y la app guarda `lastAlertId`; la web evita duplicados.
8. **Supervivencia:**
   - `WatchdogJob` (cada 15 min, persistente);
   - notificación "Toca para reanudar" si Android bloquea el arranque en segundo plano;
   - relanza el servicio en `onResume` si estaba compartiendo;
   - nueva acción `QUICKBOOT_POWERON`.
9. Actualizados `README.md` y el texto de la opción de accidentes en `activity_main.xml`.

**Verificado:** `gradlew assembleDebug` compila; lint no muestra errores nuevos; y una prueba del servidor en el puerto 18099 confirmó la confirmación de lugares, los eventos, la cancelación del SOS y el reenvío por SSE.
**Sin verificar:** no se ha probado en un móvil real (batería, cambios de estado, accidentes ni el vigilante).

### Segunda parte de la sesión del 4/12/2026

10. **Actualizar ahora:** botón en la ficha de la persona (web). El servidor manda `command`/`refresh` por SSE, solo si el móvil está conectado. El móvil envía enseguida la última lectura que tiene, enciende el GPS y la red como mucho 30 s, y envía la primera lectura de 30 m o mejor (o la mejor que haya conseguido). Hay un mínimo de 10 s entre peticiones. Si el móvil no está conectado, la web explica por qué; si no responde en 45 s, lo dice.
11. **Problemas de ubicación:**
    - el móvil manda `status` con cada ubicación y además en cuanto cambia el GPS o el ahorro de batería (receptor de `PROVIDERS_CHANGED` y `POWER_SAVE_MODE_CHANGED`), y también si arranca sin permiso;
    - el servidor calcula `issues` (perm_none, perm_foreground, perm_approx, gps_off, power_save, battery_opt, notif_off, offline) y avisa al círculo cuando aparece perm_none, perm_foreground o gps_off;
    - "Sin conexión" tras 20 min sin contacto y sin conexión SSE abierta, con aviso 📵, y aviso 📶 cuando vuelve;
    - la web lo muestra en la lista de personas (el problema principal) y en la ficha (todos).

Verificado en el servidor (puerto de prueba): refresh sin conexión da `delivered:false`; con conexión llega el `command`; apagar el GPS genera un aviso. La app compila. Sin probar en un móvil real.

### Prueba en un móvil real (4/12/2026, tercera parte)

Xiaomi 14T Pro (2407FPN8EG), HyperOS, Android 16 (API 36), por USB con `adb reverse tcp:8080 tcp:8080` y servidor `http://localhost:8080`.

En este Xiaomi, adb no puede tocar la pantalla, conceder permisos ni cambiar ajustes (falta "Depuración USB (ajustes de seguridad)"), pero sí `run-as`, `screencap` y `am start`. Los toques los hizo el usuario.

| Prueba | Resultado |
|---|---|
| Llegan ubicaciones | ✅ tras arreglar 1 y 3: GPS ±2–7 m |
| Parado / en movimiento | ✅ pasa a `stationary` a los 5 min sin moverse y se envía al momento |
| Actualizar ahora | ✅ `delivered:true`; la orden llega en <1 s y envía GPS ±4 m 0,4 s después |
| GPS apagado | ✅ `locationOn:false` al instante y aviso "tiene la ubicación del móvil desactivada"; al encenderlo vuelve en 1 s |
| Ahorro de batería | ✅ tras arreglar 5 |
| Quitar el permiso | ✅ tras arreglar 4: aviso "ha quitado el permiso de ubicación" |
| SOS y "Estoy bien" | ✅ aviso `sos` con ubicación y `sos_cancel`; en HyperOS hay que desplegar la notificación para ver el botón |
| Sin conexión / vuelve | ✅ tras arreglar 6: 📵 a los `OFFLINE_MIN` y 📶 al volver (41 s, el reintento del móvil) |
| Reanudar tras actualizar la app | ✅ con el autoinicio activado (`MY_PACKAGE_REPLACED`) |
| Reanudar tras reiniciar | ✅ arranca sola al primer desbloqueo, sin abrir la app (antes del desbloqueo Android no avisa a ninguna app) |

**Fallos encontrados y corregidos:**

1. **Servidor, "en línea":** en el primer arranque, el SSE `?device=` llegaba antes que la primera ubicación; el dispositivo aún no existía y esa conexión nunca contaba (y "Actualizar ahora" daba `delivered:false`). Ahora se cuenta por id.
2. **Xiaomi, autoinicio:** sin "Autoinicio en segundo plano", HyperOS bloquea `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED` y el reinicio del servicio ("process is not permitted to auto start", "Reject RestartService"). Ahora la app lo detecta (AppOps 10008 por reflexión), lo envía como `status.autostart`, el servidor muestra el problema `autostart_off`, y en ajustes hay un botón y un diálogo al pulsar Compartir que abren `com.miui.securitycenter/com.miui.permcenter.autostart.AutoStartManagementActivity`.
3. **Primera ubicación vieja:** se enviaba la última lectura GPS guardada (de hace 49 min), y la de red nueva, que llegaba 10 ms después, se descartaba por el mínimo de 7,5 s entre envíos. Ahora se usa solo la más reciente de las últimas conocidas, y si una lectura cae dentro de los 7,5 s se envía diferida (`sendPending`).
4. **Sin permiso:** `startForeground(TYPE_LOCATION)` se llamaba antes de comprobar el permiso; en Android 14+ eso lanza `SecurityException` y nunca se avisaba. Ahora, sin permiso, se arranca como `shortService` (añadido en el manifiesto), se envía `perm:none` y se para. (El fallo antiguo se deduce de las reglas de Android 14; no se vio en el móvil porque HyperOS impidió el reinicio.)
5. **Ahorro de batería de HyperOS:** no es el de Android, no emite `POWER_SAVE_MODE_CHANGED` y `isPowerSaveMode()` no lo refleja; se guarda en `Settings.System POWER_SAVE_MODE_OPEN`. Ahora hay un `ContentObserver` sobre ese ajuste, y además el tick de cada minuto reenvía el estado si cambia.
6. **Sin conexión no detectada:** tras cortar el túnel, el servidor siguió con `online:true` 8 min o más, porque la conexión SSE se queda medio abierta ("zombi") y nunca se cierra. Ahora el móvil está en línea solo si tiene SSE **y** ha dado señales en `OFFLINE_MIN`; "sin conexión" ya no exige que no haya SSE; y hay keepalive TCP en el SSE.
7. **Mapa:** CARTO pasó a exigir clave ("API KEY REQUIRED" en cada tesela). Ahora se usa OpenStreetMap (`tile.openstreetmap.org`).

**Mejoras pedidas en la prueba:**

- La app **comparte sola al abrirla** si está configurada, salvo que el usuario pulsara "Dejar de compartir" (`userStopped`).
- "Evitar que el ahorro de batería pare la app" usa `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (permiso `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`); HyperOS abre su "Detalles de la batería", donde se elige "Sin restricciones".
- **Web, ver a todos:** nombre bajo cada marcador, reencuadre automático si alguien sale de la vista (hasta que se mueve el mapa a mano; 👥 lo reactiva) y seguimiento de la persona cuya ficha está abierta.
- **Web, miembros:** "＋ Añadir miembro" (pasos con la URL de la red local y el código, y la lista de quitados con "Volver a admitir"), "✏️ Renombrar" y "Quitar del círculo" en la ficha. La app muestra "Te han quitado del círculo" ante un 403.
- Trazas en logcat con la etiqueta `FamiliaGPS` (modo, lecturas, envíos, SSE, órdenes, estado).
- Servidor: `LOG=1` (registra cada petición) y `OFFLINE_MIN` (plazo de "sin conexión", 20 por defecto).
- `instrucciones.md`: guía para la familia (código de grupo seguro, miembros, añadir un móvil, ajustes de cada marca).

Verificado en el móvil todo lo anterior; el lint solo da los 2 errores que ya había.

### Servidor en Internet (4/12/2026, cuarta parte)

- **Tailscale Funnel** en el portátil: `tailscale funnel --bg 8080` publica **`PUBLIC_URL`** (en `server/.env`) → `http://127.0.0.1:8080`. Funnel y HTTPS se aprobaron en la consola de Tailscale. Los móviles no instalan Tailscale.
- **Límite de intentos:** 10 códigos incorrectos en 15 min bloquean esa IP 1 h (429), incluso con el código bueno. La IP sale de `X-Forwarded-For` solo si la conexión viene de 127.0.0.1 (Funnel). Probado: el móvil con datos móviles llega con su IP pública real, no como 127.0.0.1. La web y la app explican el 429.
- **Código nuevo** aleatorio de 16 caracteres (guardado en `server/data.json`, que ahora está en `server/.gitignore` junto con `servidor.log`). PRUEBA ya no vale.
- `PUBLIC_URL`: se muestra al arrancar y en "Añadir miembro" (`/api/info` → `publicUrl`). `lanUrls` ya no incluye la IP interna de Tailscale (100.64/10).
- **`server/configurar-y-arrancar.ps1`** (y `.cmd` para el doble clic): comprueba Node y Tailscale (ofrece winget), la sesión de Tailscale (`tailscale up`) y Funnel (`funnel --bg 8080`, abre el enlace de aprobación si hace falta); saca `PUBLIC_URL` del `DNSName` de Tailscale; conserva `circleCode` de `data.json` o crea uno de 16 caracteres; arranca `node server.js` oculto (salida en `servidor.log`) si el 8080 está libre; comprueba la URL pública. Opciones: `-Reiniciar`, `-Inicio` (acceso directo en Startup con `-Silencioso`) y `-Silencioso`. Su propio registro va en `configurar.log`, porque el servidor tiene bloqueado `servidor.log`. Probado: normal y `-Reiniciar` en modo silencioso (exit 0, misma clave, el móvil se reconecta). `-Inicio` no se ha ejecutado: crear el acceso directo se le denegó a Claude (cambio persistente) y lo hará el usuario. Sustituye a `iniciar-servidor.cmd` e `iniciar-oculto.vbs`, que se han borrado.
- **Probado con datos móviles** (Wi-Fi apagada): ubicaciones, SSE y "Actualizar ahora" por la URL pública (orden → GPS ±2 m en 0,6 s).
- Requisitos: portátil encendido, enchufado y sin suspenderse; Tailscale con sesión iniciada ("Run unattended" para que funcione sin iniciar sesión en Windows).

## Pendiente, por prioridad

Ideas sacadas de las funciones que tiene Life360 (análisis en `../analisis-life360/INFORME.md`):

1. ~~Actualizar ahora~~ (hecho) · 2. ~~Problemas de ubicación~~ (hecho) · ~~Añadir/renombrar/quitar miembros~~ (hecho)
- ~~Servidor accesible desde Internet~~ (hecho con Tailscale Funnel). Si el portátil no puede estar siempre encendido: pasar a un VPS (copiar `server/` y `data.json`, poner HTTPS y cambiar la URL en las apps).
- Acceso directo de inicio automático del servidor (lo hace el usuario; ver `instrucciones.md`).
- Probar con un segundo móvil real (solo se probó con uno real y otro simulado por la API).
- Probar la conducción (frenazos, accidentes) y el modo "conduciendo" en un coche.
- Opcional: compartir antes del primer desbloqueo tras reiniciar (`directBootAware` + `LOCKED_BOOT_COMPLETED` y preferencias en almacenamiento protegido del dispositivo).
3. **"No ha llegado"**: aviso si alguien no llega a un lugar antes de una hora.
4. **Buscar mi móvil**: hacer sonar el móvil de un miembro aunque esté en silencio (canal de alarma).
5. **Avisos de lugar por persona y horario**: elegir de quién y a qué horas avisar, para reducir el ruido.
6. **Pausar la ubicación X horas**, en vez de apagarla del todo.
7. **"Acompáñame"**: seguir un trayecto con aviso si se retrasa o se desvía.
8. **Check-in manual** ("He llegado bien"). (El aviso de "vuelve a tener conexión" ya está hecho.)
9. **Enlace temporal** para compartir la ubicación con alguien de fuera del círculo durante X horas.
10. **Privacidad**: borrar o exportar el historial propio.
11. Opcional, porque añade dependencias de Google (preguntar antes):
    - FusedLocation + Activity Transition + Geofencing;
    - FCM para despertar móviles dormidos.

Descartado de momento: Tile/Jiobit, mascotas, publicidad, compras, Uber y detección de vuelos.

### Problemas conocidos

- Lint ya daba antes de esta sesión dos errores (`onBackPressed`/GestureBackNavigation y el escapado de ruta en `local.properties`).
- El uso del móvil al volante puede contar al pasajero, y los frenazos calculados con el GPS son aproximados.
- Algunos fabricantes (Xiaomi, Huawei…) matan apps aunque estén excluidas del ahorro de batería. En Xiaomi hace falta además el "Autoinicio en segundo plano" (la app ya lo detecta y lo pide).
- Quitar a un miembro no cambia el código: con el código, esa persona podría seguir mirando el mapa en un navegador. Para echarla del todo hay que cambiar `CIRCLE_CODE`.
- La comprobación del autoinicio de Xiaomi usa un método oculto (`AppOpsManager.checkOpNoThrow(int,int,String)`) por reflexión: funciona en Android 16 / HyperOS, pero una versión futura podría bloquearlo (entonces devuelve `null` y no se muestra nada).

## Cómo compilar y probar

```
cd android
set JAVA_HOME=C:\Program Files\Android\Android Studio\jbr
gradlew.bat assembleDebug        -> app/build/outputs/apk/debug/app-debug.apk
gradlew.bat lintDebug

cd server
node server.js                   (PORT, DATA_FILE, CIRCLE_CODE, LOG=1 y OFFLINE_MIN son opcionales)
```

Prueba en un móvil por USB:

```
adb reverse tcp:8080 tcp:8080    (en la app: http://localhost:8080; se pierde al reiniciar el móvil)
adb install -r app\build\outputs\apk\debug\app-debug.apk
adb logcat -s FamiliaGPS
adb shell run-as com.familiagps cat shared_prefs/config.xml      (la configuración de la app)
adb exec-out screencap -p > pantalla.png
```

## Análisis de Life360 (referencia)

- **Carpeta:** `../analisis-life360/`
  - `apk/`: APK principal extraído del XAPK (SHA-256 `3d9cae1a…f7d7`).
  - `INFORME.md`: informe completo; separa lo observado de lo inferido y cita los ID de evidencia.
  - `datos/`: lista de clases, manifiesto y la configuración por defecto de Arity (umbrales de conducción y accidentes).
  - `herramientas/`: `rea_batch.sh` (lote de consultas a REA), `dexstr.py` y `dexgrep.py` (buscar cadenas en el DEX) y `showsrc.py` y `showclass.py` (ver resultados).
- **JADX para REA:** el JAR está en `%USERPROFILE%\tools\jadx-headless-mcp\jadx-headless-mcp-0.7.1-all.jar`. La variable de usuario `REA_JADX_MCP_JAR` ya está creada, y `npx rea-agents@6.7.0 doctor --client claude_code` da `jadx: healthy`. La CLI de REA tarda unos 30 s por consulta.
- **Norma:** solo ideas técnicas; no copiar código, recursos ni diseño de Life360, y no ejecutar su app.

## Latido con el móvil dormido (Samsung Galaxy A12, 05/12/2026)

- **Fallo:** en el A12 de Pep (Android 13, One UI 5.1, ahorro de energía activado) la app siguió viva, pero no envió nada entre las 23:37 y las 23:58 con la pantalla bloqueada. Con el procesador dormido, `handler.postDelayed` (el tick y el latido de 5 min) no corre.
- **Arreglo:** `LocationService` programa una alarma `setAndAllowWhileIdle(ELAPSED_REALTIME_WAKEUP)` cada `HEARTBEAT_MS`, que llega como `ACTION_HEARTBEAT`. Al despertar coge un wakelock parcial (como mucho 45 s), evalúa el movimiento, envía el estado y hace una actualización: solo por red si está parado, o GPS y red si se mueve. Se ha añadido el permiso `WAKE_LOCK`, y la alarma se cancela en `onDestroy`.
- **Probado:** en el A12, con la pantalla apagada y `dumpsys deviceidle force-idle` (además de `battery unplug`), la alarma despertó la app («Latido (móvil en reposo)») y envió la ubicación. Después se restauró con `deviceidle unforce` y `battery reset`.
- **Descartado:** mantener el procesador siempre despierto (gasta mucha batería y Samsung acaba suspendiendo la app).
- **Pendiente:** prueba real desenchufado y bloqueado 15–20 min; en el servidor, `lastSeen` no debería pasar de unos 10 min sin actualizarse.

## Ubicaciones guardadas sin conexión (05/12/2026)

- **App:** nueva `OfflineQueue`. Si el envío falla (excepción o HTTP 5xx, que incluye el 502 de Tailscale con el servidor parado), el punto se añade a `files/pendientes.jsonl`: como mucho uno cada 30 s y 20.000 en total, quitando primero los más antiguos. Tras cada envío correcto, lo pendiente se manda en bloques de 200 a `POST /api/locations/batch`. Si responde 403 (quitado del círculo), la cola se vacía.
- **Servidor:** `POST /api/locations/batch` mete los puntos en el historial en su orden, descarta los repetidos por `ts` y actualiza `last` si alguno es más nuevo. No da avisos de lugares ni de batería con retraso.
- **Probado:** el endpoint con curl (2 puntos desordenados → ordenados; al reenviar, `added:0`), y después se borró el dispositivo de prueba.
- **Probado en el A12 (00:27–00:35):** con el servidor parado, Tailscale respondía 502 y la app guardó 2 puntos (00:27:08 y 00:31:45) en `pendientes.jsonl`. Al arrancar el servidor y pulsar «Actualizar ahora», la app escribió «Enviadas 2 ubicaciones guardadas sin conexión», el fichero se borró y los puntos aparecen en el historial en su sitio.
- **También probado:** el latido con el A12 desenchufado y bloqueado; se despertó a las 00:19:59 y a las 00:26:11.
- **Pendiente:** instalar el APK nuevo en el Xiaomi.

## Colores por miembro (05/12/2026)

- Antes, el color salía de un hash del id: Pep y el Xiaomi tenían el mismo verde. Ahora el servidor guarda `color` en cada dispositivo y elige el primero libre de 12 al crearlo; a los que ya existían se les asigna al arrancar. `publicDevice` lo incluye.
- `POST /api/devices/:id/color {color:"#rrggbb"}`: un valor no válido da el siguiente color libre. En la ficha de la web hay una fila de 12 colores para elegir.
- También: el Xiaomi («Movil prueba») se volvió a admitir en el círculo y tiene el APK con latido y memoria sin conexión.

## Estancias en el historial (05/12/2026)

- **Web:** `findStays(points)` agrupa puntos seguidos que quedan a menos de `stayRadius` (más su precisión, como mucho el doble del radio) del centro del grupo, que se va recalculando. Un grupo que dura `stayMin` o más es una estancia. Una lectura suelta lejos seguida de otra que vuelve se toma como salto del GPS; las lecturas de más de 500 m de precisión se ignoran.
- **Dibujo:** `drawDay()` sustituye en la ruta los puntos de cada estancia por su centro y pone un `circleMarker` blanco con el borde del color del miembro y un tooltip con la dirección, las horas y la duración. La lista de la ficha mezcla estancias (⚪) y trayectos (🚶/🚗) por hora. En directo, cada ubicación nueva de hoy vuelve a llamar a `drawDay`.
- **Ajustes:** 5/10/15/30/60 min y 50/100/150/250 m, guardados en `localStorage` (`stayMin`, `stayRadius`); por defecto, 10 min y 100 m.
- **Probado con datos reales:** Pep, día 05, 00:02–09:26: los 102 puntos quedan en 1 estancia.
- **Diario (`buildTimeline`):** estancia → trayecto → estancia, en orden. Un trayecto va de la primera lectura fuera de la bolita (`leftTs`) a la primera dentro de la siguiente. Muestra la duración, los km, la velocidad máxima y los eventos de conducción de los trayectos que se solapan, y el modo (🚗 si la máxima pasa de 25 km/h o la media de 15). Un tramo final sin otra bolita sale como «En camino» (hoy) o como «Se fue (no hay más datos)». Sin estancias, se usan los trayectos de `analyzeDay`.
- **Probado con un día inventado:** casa 00:00–08:06 → coche 24 min, 12 km → trabajo desde las 08:30.

## Configuración privada en `.env` y repositorio propio (05/12/2026)

- `server/.env` guarda `CIRCLE_CODE` y `PUBLIC_URL`, está en `.gitignore` y tiene una plantilla en `server/.env.example`. `server.js` lo lee al arrancar, sin dependencias; las variables del sistema tienen prioridad. `configurar-y-arrancar.ps1` saca de ahí el código (si falta, de `data.json`; si tampoco, crea uno) y escribe o actualiza `CIRCLE_CODE` y `PUBLIC_URL`.
- En las guías ya no aparecen el código ni la URL, solo dónde encontrarlos.
- `familia-gps` es un repositorio git propio, independiente del de la carpeta de usuario. `analisis-life360` y `rea-main` están fuera de él.
- `configurar-y-arrancar -Escritorio` crea los dos accesos directos `.lnk` con la ruta de este PC y termina; los `.lnk` no van en git porque guardan rutas absolutas. Probado: se recrearon los dos del escritorio.
