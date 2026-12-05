# FamiliaGPS: instrucciones

## Datos de acceso de nuestro círculo

> 🔒 **Los datos de verdad no están en este archivo**, para poder subir el proyecto a GitHub sin riesgo. Están en **`server\.env`**, que es privado: no se sube a git. Ábrelo con el Bloc de notas. También salen en la ventana del script `configurar-y-arrancar` al terminar.

| | Dónde está |
|---|---|
| **Servidor** (lo que se escribe en la app) | `PUBLIC_URL` en `server\.env`, del tipo `https://<tu-pc>.<tu-red>.ts.net` |
| **Código de círculo** (la clave) | `CIRCLE_CODE` en `server\.env` |
| **Ver el mapa en un navegador**, con la clave ya puesta | `<PUBLIC_URL>/#code=<CIRCLE_CODE>` |

Quien tenga la clave puede ver dónde está toda la familia: pásasela solo a la familia y nunca la subas a ningún sitio.

- Funciona en **cualquier sitio**: en casa, con datos móviles o en otra Wi-Fi. Los móviles **no** tienen que instalar nada más que FamiliaGPS.
- El código viejo `PRUEBA` ya no vale.
- Si alguien prueba códigos incorrectos, tras **10 intentos fallidos en 15 min** su conexión queda **bloqueada 1 hora**.
- La clave se guarda en `server\.env` y en `server\data.json`, y sale al principio de `server\servidor.log`. Ninguno de esos archivos se sube a git (ver `.gitignore`). La plantilla, sin datos, es `server\.env.example`.

### Lo que se ha probado (4/12/2026)

- Con un móvil **solo con datos móviles** (Wi-Fi apagado): llegan las ubicaciones, los avisos en tiempo real y **Actualizar ahora**, que responde con GPS de ±2 m en menos de 1 s.
- El servidor ve la IP real de cada móvil, así que el bloqueo por intentos fallidos afecta solo a quien se equivoca, no a toda la familia.

### Pasos pendientes en el portátil (una sola vez)

- [ ] **Que el servidor arranque solo:** abre una ventana de comandos en `familia-gps\server` y ejecuta `configurar-y-arrancar.cmd -Inicio` (crea el acceso directo en la carpeta Inicio de Windows).
- [ ] **Que el portátil no se suspenda:** Configuración > Sistema > Inicio/apagado y batería > "Cuando esté enchufado, suspender el dispositivo después de" > **Nunca**. Si cierras la tapa: Panel de control > Opciones de energía > "Elegir el comportamiento al cerrar la tapa" > enchufado: **No hacer nada**.
- [ ] **Tailscale sin iniciar sesión en Windows:** icono de Tailscale > Preferences > **Run unattended**.

### Añadir a alguien

Instala la app en su móvil, escribe el **Servidor** y el **Código de círculo** de la tabla de arriba y sigue el apartado 4. En el mapa, **＋ Añadir miembro** también muestra la dirección y la clave.

## Qué es y cómo funciona

FamiliaGPS sirve para que tu familia comparta su ubicación y la vea en un mapa, como Life360, pero con un servidor **vuestro**: los datos no pasan por ninguna empresa.

Tiene tres piezas:

1. **El servidor**, un programa que se ejecuta en un PC (o en un servidor de Internet). Recibe las ubicaciones, guarda el historial y envía los avisos. Los datos se guardan en `server/data.json`.
2. **La app de Android**, que se instala en cada móvil. Envía la ubicación de ese móvil y muestra el mapa con todo el grupo.
3. **La web**, el mismo mapa abierto en un navegador (PC, tablet u otro móvil) para mirar sin instalar nada.

Todos los móviles que usan **el mismo servidor y el mismo código de grupo** forman un *círculo* y se ven entre sí.

## 1. El servidor

El servidor funciona en el portátil y se publica en Internet con **Tailscale Funnel** en esta dirección:

**`PUBLIC_URL`** (ver `server\.env`)

Es la dirección que se pone en la app como "Servidor", y funciona en cualquier sitio: en casa, con datos móviles o en otra Wi-Fi. Los móviles **no** tienen que instalar Tailscale; para ellos es una web normal con HTTPS.

```
Móvil (datos o cualquier Wi-Fi) --https--> servidores de Tailscale --túnel cifrado--> portátil --> node server.js (puerto 8080)
```

### Qué tiene que estar en marcha en el portátil

1. **El portátil encendido, enchufado y sin suspenderse.** En Configuración > Sistema > Inicio/apagado y batería > Pantalla, suspensión e hibernación: "Cuando esté enchufado, suspender el dispositivo después de" > **Nunca**. Si cierras la tapa, comprueba en el Panel de control > Opciones de energía > "Elegir el comportamiento al cerrar la tapa" que, enchufado, esté en **No hacer nada**.
2. **Tailscale** con la sesión iniciada. Arranca solo con Windows; Funnel queda activado aunque se reinicie (se activó con `tailscale funnel --bg 8080`). Para que funcione también sin iniciar sesión en Windows: icono de Tailscale > Preferences > **Run unattended**.
3. **El servidor de FamiliaGPS.** Se arranca con **doble clic en `server\configurar-y-arrancar.cmd`**: deja todo listo y, al final, muestra la dirección y la clave. Mira el apartado siguiente.
   - Para pararlo: Administrador de tareas > Detalles > `node.exe` > Finalizar tarea.

### El script `configurar-y-arrancar`

Doble clic en `server\configurar-y-arrancar.cmd`. Hace, por orden:

1. Comprueba que están **Node.js** y **Tailscale**; si falta alguno, ofrece instalarlo con `winget`.
2. Si Tailscale no tiene la sesión iniciada, abre el navegador para entrar.
3. Activa **Funnel** en el puerto 8080. Si la cuenta de Tailscale aún no lo permite, abre la página para aprobarlo y espera.
4. **Código del círculo:** si ya hay uno en `data.json`, lo mantiene; si es la primera vez, crea uno aleatorio de 16 caracteres.
5. **Arranca el servidor** sin ventana, con la dirección pública (si ya estaba en marcha, no lo toca).
6. Comprueba que la dirección pública responde y muestra la **dirección**, la **clave** y el **enlace al mapa**.

Se puede ejecutar todas las veces que quieras: lo que ya está hecho no lo repite. Opciones (desde una ventana de comandos en `server`):

| Comando | Qué hace |
|---|---|
| `configurar-y-arrancar.cmd` | Lo normal (igual que el doble clic) |
| `configurar-y-arrancar.cmd -Reiniciar` | Para el servidor y lo vuelve a arrancar (por ejemplo, tras actualizar el código) |
| `configurar-y-arrancar.cmd -Inicio` | Además, crea el acceso directo para que se ejecute solo, sin ventana, al iniciar sesión en Windows |
| `configurar-y-arrancar.cmd -Escritorio` | Solo crea en el escritorio los accesos directos **«FamiliaGPS - arrancar servidor»** y **«FamiliaGPS - reiniciar servidor»**. Hazlo en cada PC donde instales el proyecto, o si mueves la carpeta: los accesos apuntan a donde esté en ese momento y por eso no se guardan en git. |

Registros: `server\servidor.log` (lo que hace el servidor) y `server\configurar.log` (lo que hace el script, también en el arranque automático).

Si el portátil está apagado (o el móvil se queda sin cobertura), cada móvil **guarda sus ubicaciones en la memoria del teléfono**, como mucho una cada 30 s y hasta unas 20.000. Cuando vuelve la conexión las envía solas y el **historial queda completo**, sin huecos; no hay que tocar nada en los móviles. Lo que no se recupera son los avisos de ese rato (llegadas y salidas de lugares, batería baja): no se envían con retraso para no dar avisos viejos como si fueran nuevos. Mientras tanto, la app muestra "Sin conexión con el servidor: se guarda en el móvil y se enviará al volver".

### Arrancarlo a mano o en otro PC

Hace falta [Node.js](https://nodejs.org) (nada más).

```
cd familia-gps\server
set CIRCLE_CODE=TU-CODIGO          (solo la primera vez: se guarda en data.json)
set PUBLIC_URL=https://...         (opcional: la dirección pública, para "Añadir miembro")
node server.js
```

- Si Windows pregunta por el firewall, permite el acceso en **redes privadas**.
- `server\data.json` contiene el código y el historial de todos: **no lo compartas** (está excluido de git).

## 2. El código de grupo (la clave privada del círculo)

Como el servidor está en Internet, cualquiera puede llegar a la pantalla que pide el código. Sin el código no ve nada, y tras **10 intentos fallidos en 15 min** su conexión queda **bloqueada 1 hora**.

El código de grupo es **la única llave** del círculo: quien lo sepa puede ver dónde está todo el mundo y su historial. Por eso:

- **Elige un código largo y difícil de adivinar.** El actual es aleatorio de 16 caracteres, del tipo `XXXX-XXXX-XXXX-XXXX`: lo muestra el servidor al arrancar (al principio de `servidor.log`). No uses `FAMILIA`, `1234`, ni vuestro apellido solo.
- Puedes usar letras, números y guiones. Da igual si lo escribes en mayúsculas o minúsculas.
- **Si no pones `CIRCLE_CODE`**, el servidor crea uno aleatorio de 10 caracteres (por ejemplo `A3F9C01B7E`) y lo recuerda la próxima vez. También es una buena opción.
- Pásalo solo a los miembros de la familia, en persona o por un mensaje privado. No lo publiques.
- **Para cambiarlo** (por ejemplo, si lo ha visto alguien que no debía), arranca el servidor con otro `CIRCLE_CODE`. Después, cada miembro tendrá que escribir el código nuevo en su app (Ajustes) y en la web.
- Hay **un círculo por servidor**. Si queréis otro grupo aparte (por ejemplo, amigos), arrancad otro servidor con otro puerto, otro fichero de datos y otro código:
  ```
  set PORT=8081
  set DATA_FILE=amigos.json
  set CIRCLE_CODE=AMIGOS-R4T8-W2PL
  node server.js
  ```

## 3. Miembros: añadir, renombrar y quitar

Todo se hace desde el mapa (web o app), en la pestaña **Personas**.

- **Añadir:** pulsa **＋ Añadir miembro**. Aparecen los pasos para unir a alguien, con la dirección del servidor y el código ya escritos, listos para pasárselos. La persona aparece en el mapa en cuanto su móvil envía la primera ubicación.
- **Renombrar:** toca a la persona y pulsa **✏️ Renombrar**. El nombre se cambia para todo el círculo, aunque en su móvil tenga puesto otro (se muestra "En su móvil se llama…"). Si lo dejas vacío, vuelve a usar el nombre de su móvil.
- **Color:** cada miembro tiene un color propio y no se repite mientras haya libres (hay 12). Ese color se usa en su marcador, en su inicial y en la línea de su recorrido. Para cambiarlo, toca a la persona y elige otro en la fila **Color:** de su ficha; el actual sale marcado con un borde oscuro.
- **Quitar:** toca a la persona y pulsa **Quitar del círculo**. Se borran su historial y sus datos, y su móvil ya no puede enviar su ubicación ni recibir avisos (su app dirá "Te han quitado del círculo"). Para dejarle volver, ve a **＋ Añadir miembro** > **Quitados del círculo** > **Volver a admitir**.

Quitar a alguien no cambia el código. Si esa persona no debe volver a ver a la familia, hay que **cambiar el código** (apartado 2): quitarla impide que su móvil comparta, pero con el código podría seguir mirando el mapa desde un navegador.

### Cómo nombrar los perfiles

Cada persona aparece en el mapa con el **nombre que escribe en su propia app** (campo "Tu nombre", hasta 40 caracteres), salvo que se le cambie con **Renombrar**, y con la inicial en el marcador.

- Usad **nombres distintos y cortos**, que se lean bien bajo el marcador: `Mamá`, `Papá`, `Lucía`, `Abuelo Juan`.
- Si dos personas se llaman igual, distinguidlas: `Juan (abuelo)` y `Juan (hijo)`.
- Cada móvil tiene su propio identificador interno, así que aunque dos nombres coincidieran no se mezclarían; pero en el mapa no sabríais quién es quién.
- **Para cambiar el nombre**, lo más fácil es **Renombrar** desde el mapa. Desde el propio móvil: en la app pulsa "Dejar de compartir" (en la notificación o en el botón de abajo), luego Ajustes, cambia el nombre, "Guardar y ver el mapa" y vuelve a compartir. Mientras se comparte, el campo está bloqueado.

## 4. Añadir un móvil nuevo (paso a paso)

Sirve para cualquier persona nueva o para un móvil más. Haz los pasos **en el móvil nuevo**.

### 4.1 Instalar la app

1. Pasa al móvil el archivo `android/app/build/outputs/apk/debug/app-debug.apk` por WhatsApp a ti mismo, Google Drive, un cable USB, etc.
2. Ábrelo en el móvil. Si pide permiso para **instalar apps desconocidas**, dáselo a la app desde la que lo abres (Archivos, Chrome, WhatsApp…) y vuelve atrás.
3. Si aparece **Google Play Protect** avisando de una app desconocida, pulsa **Más detalles > Instalar de todos modos**. Sale porque la app no viene de Play Store.

### 4.2 Configurarla

1. Abre FamiliaGPS. La primera vez sale directamente la pantalla de **Ajustes**. Rellena:
   - **Servidor:** el valor de `PUBLIC_URL` de `server\.env`, tal cual (con `https://`, sin `:8080` y sin barra al final). Viene vacío, con un ejemplo en gris.
   - **Código de círculo:** la clave del apartado "Datos de acceso". Da igual si se escribe en mayúsculas o minúsculas.
   - **Tu nombre:** viene puesto el modelo del móvil (por ejemplo "2407FPN8EG"); cámbialo por cómo quiere aparecer (apartado 3).
2. Pulsa **Guardar y ver el mapa** y acepta los permisos en este orden:
   - **Ubicación:** **Mientras se usa la app**, con **Ubicación precisa** activada.
   - **Notificaciones:** **Permitir**.
   - Sale un aviso de FamiliaGPS sobre la ubicación en segundo plano: pulsa **Continuar** y, en la pantalla que se abre, elige **Permitir todo el tiempo**. **Es el más importante**: sin él solo funciona con la app abierta.
3. En **Xiaomi** sale además "Un paso más en Xiaomi": pulsa **Abrir** (mira 4.4).
4. Pulsa **Ajustes** (abajo a la derecha) > **Evitar que el ahorro de batería pare la app** y elige **Permitir**, **No optimizar** o **Sin restricciones**, según el móvil.
5. Comprueba en el mapa de otro miembro que la persona nueva aparece, y que en su ficha no sale ningún ⚠️.

### 4.3 Ajustes que hay que revisar en todos los móviles

| Ajuste | Dónde suele estar | Cómo debe quedar |
|---|---|---|
| Ubicación de FamiliaGPS | Ajustes > Aplicaciones > FamiliaGPS > Permisos > Ubicación | **Permitir todo el tiempo** y **Usar ubicación precisa** activado |
| Batería de FamiliaGPS | Ajustes > Aplicaciones > FamiliaGPS > Batería | **Sin restricciones** (o "No optimizar") |
| Notificaciones | Ajustes > Aplicaciones > FamiliaGPS > Notificaciones | Activadas, sobre todo "SOS y accidentes" |
| Quitar permisos si no se usa | Ajustes > Aplicaciones > FamiliaGPS | **Desactivado** "Pausar actividad de la app si no se usa" (o "Quitar permisos…") |
| Ubicación del móvil | Panel rápido (deslizar desde arriba) | **Ubicación** encendida |
| Ahorro de batería general | Panel rápido o Ajustes > Batería | Mejor apagado; si está encendido, la ubicación se actualiza menos |

Los nombres cambian un poco según la marca y la versión de Android. Si no encuentras algo, usa el **buscador de Ajustes** (la lupa) con palabras como "batería", "inicio automático" o "segundo plano".

### 4.4 Ajustes de cada marca

Algunos fabricantes cierran las apps en segundo plano por su cuenta, aunque estén bien configuradas.

**Xiaomi, Redmi y POCO (HyperOS / MIUI)**. Probado en un Xiaomi 14T Pro con Android 16:

- **Autoinicio en segundo plano:** activar FamiliaGPS. La app abre esta pantalla con el botón **Abrir** del aviso, o con el botón de Xiaomi de sus Ajustes. A mano: Ajustes > Aplicaciones > Permisos > Autoinicio en segundo plano. **Sin esto no se reanuda tras reiniciar el móvil ni tras actualizar la app.**
- **Batería:** Ajustes > Aplicaciones > Administrar aplicaciones > FamiliaGPS > Ahorro de batería > **Sin restricciones**. La app abre esta pantalla con "Evitar que el ahorro de batería pare la app".
- **Bloquear en recientes** (opcional): abre la pantalla de apps recientes, mantén pulsada FamiliaGPS y toca el **candado**. Así "Limpiar todo" no la cierra.
- En las notificaciones, los botones (por ejemplo "Estoy bien, cancelar SOS") solo aparecen al **desplegar** la notificación.

**Samsung (One UI)**:

- Ajustes > Aplicaciones > FamiliaGPS > Batería > **Sin restricciones**.
- Ajustes > Batería > Límites de uso en segundo plano: comprueba que FamiliaGPS **no** está en "Aplicaciones en suspensión" ni en "Aplicaciones en suspensión profunda". Si quieres, añádela a "Aplicaciones que nunca se suspenden".
- Ajustes > Batería > **Ahorro de energía: desactivado**. Si se enciende solo, quita "Activar automáticamente al X %". Con el ahorro activado, Samsung corta la red a las apps cuando la pantalla está bloqueada (pasó con un Galaxy A12 al 55 % de batería).
- En esa misma pantalla de límites, desactiva **"Suspender aplicaciones no usadas"** (en algunas versiones, "Poner aplicaciones no usadas en suspensión").
- Ajustes > Aplicaciones > FamiliaGPS > Datos móviles: activa **"Permitir uso de datos en segundo plano"** y **"Permitir uso de datos con Ahorro de datos activado"**.
- Ajustes > Aplicaciones > FamiliaGPS > Permisos: desactiva **"Eliminar permisos si la app no se usa"**.
- En el menú de apps recientes, pulsa el icono de FamiliaGPS encima de su tarjeta y elige **"Mantener abierta"**.

**Huawei y Honor (EMUI / MagicOS)**:

- Ajustes > Batería > Inicio de aplicaciones > FamiliaGPS: desactiva "Gestionar automáticamente" y deja activados **Inicio automático**, **Inicio secundario** y **Ejecutar en segundo plano**.

**OPPO, Realme y OnePlus (ColorOS / OxygenOS)**:

- Ajustes > Aplicaciones > FamiliaGPS > Uso de batería: activa **Permitir actividad en segundo plano** y **Permitir inicio automático**, si aparecen.
- Opcional: bloquea la app en recientes (mantenerla pulsada > Bloquear).

**Google Pixel, Motorola, Nokia y Android "puro"**:

- Basta con los ajustes de 4.3 (ubicación todo el tiempo y batería sin restricciones).

### 4.5 Comprobar que está bien configurado

- En la ficha de esa persona (en el mapa) **no debe salir ningún ⚠️**. Si sale, el texto dice qué falta: permiso, GPS apagado, ahorro de batería, batería no excluida o, en Xiaomi, autoinicio.
- Prueba **⟳ Actualizar ahora** desde otro móvil o la web: en unos segundos debe moverse su marcador y cambiar a "hace unos segundos".
- Lo ideal es reiniciar el móvil una vez, desbloquearlo **sin abrir la app** y comprobar que sigue apareciendo en el mapa.

A partir de ahí la app **comparte sola** cada vez que se abre, con la app cerrada y tras reiniciar el móvil (desde el primer desbloqueo: hasta que se desbloquea tras reiniciar, Android no deja arrancar a ninguna app). Mientras comparte, siempre se ve una notificación fija de FamiliaGPS.

## 5. Dónde tiene que estar el servidor

El móvil tiene que poder llegar al servidor:

| Situación | Qué poner en "Servidor" |
|---|---|
| Solo en la **misma Wi-Fi** que el PC | `http://IP-del-PC:8080` (la que muestra el servidor; no funciona fuera de casa) |
| **En cualquier sitio** (lo normal) | `PUBLIC_URL` de `server\.env` (Tailscale Funnel, apartado 1) |
| Pruebas con el móvil **conectado por USB** | `http://localhost:8080`, tras ejecutar `adb reverse tcp:8080 tcp:8080` |

Para usarlo por Internet, usa siempre **https://**. Con `http://` el código de grupo y las ubicaciones viajan sin cifrar.

## 6. Uso diario

### Ver a la familia

- **En la app**, la pantalla principal es el mapa del círculo.
- **En un navegador** (PC u otro móvil), abre la dirección `PUBLIC_URL` y escribe el código, o usa el enlace con el código ya puesto del apartado "Datos de acceso". En el propio portátil también vale `http://localhost:8080`.

En el mapa:

- Se ve a **todos a la vez**, cada uno con su nombre. El mapa se reencuadra solo si alguien se sale de la vista; si lo mueves a mano deja de hacerlo, y el botón 👥 lo vuelve a activar.
- **Personas:** dirección aproximada, batería, "hace X min" y, si algo falla, el motivo (GPS apagado, sin permiso, ahorro de batería, sin conexión…).
- Al **tocar a una persona** se abre su ficha: el mapa la sigue, y puedes ver el historial de cada día (30 días), el informe de conducción y el botón **Actualizar ahora**, que pide a su móvil la posición exacta en ese momento.
- **Estancias (⚪):** en el historial de un día, cada rato que la persona ha pasado en el mismo sitio sale como **una bolita blanca con borde de su color**, no como un garabato de líneas: casa, trabajo, colegio… La ruta une las bolitas con los trayectos reales. Por defecto cuenta como estancia **más de 10 min en un radio de 50 m** (se puede bajar a 25 m), así que moverse por casa o un salto del GPS no cuenta como salir. Se puede cambiar en la ficha («⚪ Estancia: más de … min en un radio de … m») y cada navegador lo recuerda. Al pasar por encima de una bolita, o en la lista, se ve la dirección, la hora de llegada y de salida y cuánto tiempo estuvo; si sigue ahí, pone «sigue ahí».
- **Diario del día:** debajo, en la ficha, el día se lee en orden. Por ejemplo: ⚪ *Casa*, desde las 00:00, se fue a las 08:06 → 🚗 *Trayecto de 24 min*, salió a las 08:06 y llegó a las 08:30, con los km y, si conducía, velocidad máxima, frenazos, etc. → ⚪ *Trabajo*, llegó a las 08:30… Al tocar un trayecto, el mapa se centra en él; al tocar una estancia, se acerca a la bolita.
- **Lugares:** añade sitios como Casa o Colegio para recibir avisos cuando alguien llega o sale.
- **Avisos** (🔔): llegadas, salidas, batería baja, SOS, problemas y "sin conexión".

### SOS

- Pulsa el botón rojo **SOS** y después **Enviar SOS**: todo el círculo recibe un aviso urgente, con sonido de alarma, y tu ubicación.
- Si ya estás bien, baja las notificaciones, **despliega** la de "SOS enviado a tu círculo" y pulsa **Estoy bien, cancelar SOS**. En Xiaomi el botón solo aparece al desplegar la notificación.

### Cerrar la app no la para

- La ubicación la envía un **servicio en segundo plano** (el de la notificación fija), no la ventana. Puedes cerrar la app, quitarla de recientes o usar "Limpiar todo": sigue compartiendo. Probado en el Xiaomi: con la app cerrada y la pantalla apagada, respondió a **Actualizar ahora** en unos 3 s con GPS de ±3 m.
- Si el sistema la cierra por su cuenta, vuelve sola (autoinicio y batería **Sin restricciones**, apartado 4), y un vigilante la revisa cada 15 min.
- Solo la paran de verdad **Dejar de compartir** y **Forzar detención** (Ajustes > Aplicaciones > FamiliaGPS), que vuelven a compartir al abrir la app, o **quitarle el permiso de ubicación**, que el círculo ve como aviso.

### Dejar de compartir

- Pulsa **Dejar de compartir** en la notificación fija, o el botón de abajo de la app. El círculo verá "Ha pausado la ubicación".
- Mientras no vuelvas a pulsar **Compartir**, la app no vuelve a compartir sola.

## 7. Si algo no funciona

| Problema | Qué hacer |
|---|---|
| La app dice "Sin conexión con el servidor" | Comprueba que el servidor está encendido y que la dirección es correcta (apartado 5) |
| "El servidor rechaza el código de círculo" | El código de la app no coincide con el del servidor: revísalo en Ajustes |
| La web pide un código | Escribe el código de grupo, o usa la dirección con `#code=…` |
| Alguien sale con "⚠️ Ha quitado el permiso de ubicación" | En su móvil, Ajustes > Aplicaciones > FamiliaGPS > Permisos > Ubicación > Permitir todo el tiempo, y abrir la app |
| Deja de actualizarse tras un rato o al reiniciar | Batería en **Sin restricciones** y, en Xiaomi, **Autoinicio en segundo plano** activado |
| "⚠️ Ahorro de batería activado" | Se actualiza menos a menudo hasta que se desactive el ahorro de batería |

## Uso responsable

Comparte la ubicación solo con personas que lo sepan y estén de acuerdo. Rastrear a alguien sin su conocimiento es ilegal.
