# FamiliaGPS

App para compartir la ubicación con tu familia. Los móviles Android envían su posición a un servidor tuyo, y se ve en un mapa desde la app, desde otro móvil o desde el navegador del PC.

## Funciones

- Mapa en directo del círculo, con batería, dirección aproximada y "hace X min". Se ve a todos a la vez, con su nombre bajo el marcador; el mapa se reencuadra solo si alguien sale de la vista (hasta que lo muevas a mano; 👥 lo vuelve a activar) y sigue a la persona cuya ficha tienes abierta.
- **Actualizar ahora**: desde la ficha de una persona, pide a su móvil la ubicación exacta en ese momento.
- Si alguien no se actualiza, se ve el motivo: ha quitado el permiso, tiene el GPS apagado, ahorro de batería o lleva un rato sin conexión. Avisa al círculo de los problemas graves, de cuando se queda sin conexión y de cuando vuelve.
- Localización adaptativa para ahorrar batería: sin GPS cuando estás parado (red cada 2 min y sensor de movimiento significativo para despertar), GPS cada 5 s al moverte y cada segundo al conducir.
- Lugares (casa, colegio…) con avisos de llegada y salida. Se tiene en cuenta la precisión de cada lectura: si es dudosa, hacen falta dos seguidas, así un salto del GPS no da un aviso falso.
- Avisos de batería baja y de "ha pausado la ubicación".
- Botón SOS, que avisa a todo el círculo con tu ubicación. Desde la notificación puedes avisar de que ya estás bien ("Estoy bien, cancelar SOS").
- Los avisos de SOS y accidente usan un canal que suena como una alarma.
- Si el móvil pierde la conexión, al volver recibe los avisos que se perdió (último día).
- Historial de 30 días, con un selector de día y el recorrido en el mapa.
- Informe de conducción por día: trayectos, km, velocidad máxima, excesos de más de 120 km/h, frenazos, acelerones y desbloqueos del móvil mientras se conduce.
- Detección de accidentes (experimental): ante un golpe fuerte (≥ 3 g) circulando a más de ~40 km/h, si en los 15 s siguientes el coche se queda parado, pregunta "¿Estás bien?" y, si no respondes en 60 s, avisa al círculo. Si el móvil se cae dentro del coche pero el coche sigue circulando, no avisa.
- Notificaciones en los móviles del círculo mientras comparten la ubicación.
- Al abrir la app, empieza a compartir sola (salvo que antes pulsaras "Dejar de compartir").
- Se reanuda sola tras reiniciar el móvil o actualizar la app, y un vigilante cada 15 min la relanza si el sistema la cierra. Si Android no lo permite, aparece una notificación para reanudarla con un toque.

## 1. Arrancar el servidor (en el PC)

```
cd server
node server.js
```

Al arrancar, el servidor muestra el **código de círculo** y la URL que tienes que poner en la app, del tipo `http://192.168.1.140:8080`. Los datos se guardan en `server/data.json`.

- Con un código fijo: `set CIRCLE_CODE=MIFAMILIA` antes de `node server.js`.
- Para pruebas: `set LOG=1` escribe en la consola cada petición a la API, y `set OFFLINE_MIN=2` da por "sin conexión" a un móvil tras 2 min en vez de 20.
- **Probar con un móvil por USB** sin red: `adb reverse tcp:8080 tcp:8080` y en la app pon `http://localhost:8080`. La app escribe sus trazas en logcat con la etiqueta `FamiliaGPS` (`adb logcat -s FamiliaGPS`).
- Si Windows pregunta por el firewall, permite el acceso en redes privadas.
- Para usarlo **fuera de casa**, el servidor tiene que ser accesible desde Internet. Ahora se hace con **Tailscale Funnel** (`tailscale funnel --bg 8080`), que da una URL `https://…ts.net` fija; los móviles no instalan nada. `server\configurar-y-arrancar.cmd` lo configura todo (Tailscale, Funnel, `PUBLIC_URL`, código) y arranca el servidor; con `-Inicio`, también lo deja en el arranque de Windows. Detalles en `instrucciones.md`.
- Con el servidor en Internet: usa un código largo (10 intentos fallidos en 15 min bloquean esa IP 1 h) y no compartas `server/data.json` (código e historial; está en `.gitignore`).

## 2. Instalar la app en el móvil

APK: `android/app/build/outputs/apk/debug/app-debug.apk`

Pásala al móvil e instálala; tendrás que permitir "instalar apps de origen desconocido". En la app, escribe el servidor, el código y tu nombre, y pulsa **Compartir ubicación**. Para que funcione con la app cerrada, acepta el permiso de ubicación **Permitir todo el tiempo**. Pulsa también **Evitar que el ahorro de batería pare la app** y elige **Sin restricciones**.

**En Xiaomi, Redmi y POCO (MIUI/HyperOS)** hace falta además activar FamiliaGPS en **Autoinicio en segundo plano**: sin él, el móvil no deja que la app vuelva a arrancar tras reiniciar, actualizarse o perder el permiso. La app lo detecta, te lo pide al pulsar Compartir y muestra un botón en Ajustes. En HyperOS, los botones de las notificaciones (por ejemplo "Estoy bien, cancelar SOS") solo aparecen al desplegar la notificación.

Para recompilarla:

```
cd android
set JAVA_HOME=C:\Program Files\Android\Android Studio\jbr
gradlew.bat assembleDebug
```

## 3. Verlo desde el PC u otro dispositivo

Abre la URL del servidor en cualquier navegador y escribe el código de círculo, o ábrela con el código ya puesto: `http://localhost:8080/#code=MIFAMILIA`. El mapa base es OpenStreetMap (sin clave).

## Uso responsable

Mientras se comparte la ubicación, el móvil muestra siempre una notificación fija con el botón "Dejar de compartir". Úsala solo con personas que sepan que comparten su ubicación y estén de acuerdo. Rastrear a alguien sin su conocimiento es ilegal.
