[English](README.md) | [Português (BR)](README.pt-BR.md) | **Español**

# Touchpad Cursor

[![CI — Unit Tests & APK Build](https://github.com/Sketchydude/touchpad-cursor/actions/workflows/ci.yml/badge.svg)](https://github.com/Sketchydude/touchpad-cursor/actions/workflows/ci.yml)
[![Última Release](https://img.shields.io/github/v/release/Sketchydude/touchpad-cursor)](https://github.com/Sketchydude/touchpad-cursor/releases/latest)
[![Licencia: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

Aplicación nativa de Android (**100% Java 11 puro**, **cero dependencias externas**, **sin Gradle**, **sin JNI**, **sin root**) que convierte el área interna de la pantalla de tu teléfono en un touchpad estilo portátil para controlar un cursor flotante — con **arrastre simultáneo en vivo en tiempo real** y **desplazamiento continuo píxel a píxel con 2 dedos** a hasta ~120 Hz (límite de inyección de `8 ms`).

Los bordes de la pantalla permanecen siempre libres para que los gestos de navegación del sistema sigan funcionando con normalidad.

- **Idiomas integrados en la app:** Español, English, Português
- **Compatibilidad:** Android 8.0+ (API 26–34+, verificado en Android 14 / HyperOS)
- **Privacidad ante todo:** cero telemetría, cero anuncios, cero acceso a internet externo, 100% código abierto y auditable

---

## Capturas de Pantalla

| Modo Oscuro (Motor V5 activo) | Modo Claro (DayNight) | Apariencia y Gestos |
| :---: | :---: | :---: |
| <img src="docs/screenshots/ui-dark-home.png" alt="Modo Oscuro con Motor Evdev V5 autenticado" width="240" /> | <img src="docs/screenshots/ui-light-home.png" alt="Modo Claro de la pantalla de Ajustes" width="240" /> | <img src="docs/screenshots/ui-dark-gestures.png" alt="Apariencia y referencia visual de gestos" width="240" /> |

---

## Mapa de Gestos

| Gesto | Acción | Detalles |
|---|---|---|
| **1 dedo, deslizar** | Mueve el cursor | Sensibilidad configurable (`0.3×–5.0×`, predeterminado `1.6×`) |
| **1 dedo, toque corto** | Clic izquierdo | Soltar `< 320 ms`, movimiento `< 14 dp` |
| **2 toques seguidos** | Doble clic | Segundo toque en `< 320 ms`, fijado en la posición del cursor |
| **Doble toque y mantener en el 2.º** *(predeterminado)* | **Arrastre simultáneo en vivo** | Mantener `160 ms` en el 2.º toque; el cursor cambia a cruz de 4 puntas sobre halo translúcido; retraso del clic configurable (`0–350 ms`, predeterminado `180 ms`) evita clic previo antes de arrastrar |
| **Tocar y mantener 1 dedo** *(opcional)* | **Arrastre simultáneo en vivo** | Mantener `300 ms` quieto (`≤ 12 dp`), con clics instantáneos (`0 ms`) |
| **2 dedos (vertical u horizontal)** | **Desplazamiento simultáneo en tiempo real** | Desplazamiento continuo a hasta ~120 Hz (límite de inyección de `8 ms`), regulador (`0.2×–3.0×`) y opción para invertir |
| **2 dedos quietos** *(o pulsación larga)* | Clic derecho / menú contextual | `< 320 ms` sin movimiento (configurable en Ajustes) |
| **3 dedos** | Desactiva el modo touchpad | Duración `< 450 ms`, movimiento `< 20 dp` |

### Otras funciones

- **Pausa automática con el teclado:** detecta ventanas `TYPE_INPUT_METHOD` mediante `getWindows()` (sin leer texto en pantalla), oculta el cursor y devuelve el 100% de la pantalla al teclado mientras está abierto.
- **Activación automática en horizontal (90° / 270°):** activa el touchpad al girar a horizontal y lo desactiva al volver a vertical. Si el cursor ya estaba activado manualmente en vertical, **permanece activo** al regresar de horizontal.
- **Notificación persistente y acceso en Ajustes Rápidos:** accesos rápidos para **Pausar/Reanudar**, abrir **Ajustes** o **Salir**, además de un botón nativo (`Touchpad`) en el panel de Ajustes Rápidos de Android.
- **Interfaz moderna Claro/Oscuro e icono Material You:** tema DayNight automático e icono adaptativo monocromático sin librerías externas.
- **Apariencia en tiempo real:** contorno azul translúcido de `1 dp` y anillo de confirmación de clic activables sin reiniciar el servicio.

---

## Descarga e Instalación

Touchpad Cursor funciona en **dos modos**:
1. **Modo Estándar (Sin PC / Sin ADB):** clics, doble clic, clic derecho, desactivación con 3 dedos y desplazamiento de respaldo funcionan inmediatamente tras instalar el APK y activar Accesibilidad.
2. **Motor Evdev Real-Time V5 (Opcional, 1 comando ADB, sin root):** desbloquea el **arrastre simultáneo en vivo** y el **desplazamiento continuo píxel a píxel con 2 dedos** (hasta ~120 Hz / límite de inyección de `8 ms`), permaneciendo activo tras desconectar el cable USB hasta reiniciar el teléfono.

### Opción A — Android Estándar (Pixel, Samsung, Motorola, AOSP)

1. Descarga el último `touchpad-cursor-vX.Y.Z-bN.apk` en [**GitHub Releases**](https://github.com/Sketchydude/touchpad-cursor/releases/latest) *(opcionalmente verifica su hash con `SHA256SUMS.txt`)*.
2. Instala el APK directamente en el teléfono — **o** vía ADB desde tu PC ([Descargar Android Platform Tools](https://developer.android.com/tools/releases/platform-tools)):
   ```bash
   adb install -r -g touchpad-cursor-vX.Y.Z-bN.apk
   ```
3. En **Android 13+**, si el interruptor de Accesibilidad aparece bloqueado por *Ajustes restringidos*:
   - Ve a **Ajustes → Aplicaciones → Touchpad Cursor → ⋮ (arriba a la derecha) → Permitir ajustes restringidos** *(o ejecuta `adb shell appops set com.touchpadcursor ACCESS_RESTRICTED_SETTINGS allow`)*.
4. Activa **Touchpad Cursor** en **Ajustes → Accesibilidad**.
5. *(Opcional, para arrastre simultáneo y desplazamiento continuo)* Inicia el **Motor Evdev Real-Time V5** abajo.

### Opción B — Xiaomi / HyperOS

En **Xiaomi / HyperOS**, los bloqueos de instalación externa e inyección requieren seguir este orden exacto antes de instalar por ADB:

1. **Activa las Opciones de desarrollador** (*Ajustes → Acerca del teléfono → pulsa repetidamente en Versión del SO*).
2. En **Ajustes → Ajustes adicionales → Opciones de desarrollador**, activa:
   - **Depuración USB**
   - **Instalar vía USB** *(evita `INSTALL_FAILED_USER_RESTRICTED`)*
   - **Depuración USB (Ajustes de seguridad)** *(obligatorio en HyperOS para permitir inyección de eventos por el daemon — la misma opción requerida por `scrcpy`)*
3. **Desactiva la optimización del sistema (antes de instalar vía ADB):**
   - Desplázate hasta el final de **Opciones de desarrollador**.
   - Pulsa repetidamente **Restablecer valores predeterminados** varias veces seguidas hasta que aparezca el interruptor oculto **Activar optimización del sistema** *(Optimización MIUI)*.
   - **Desactívalo**.
4. **Instala (o actualiza) el APK vía ADB:**
   ```bash
   adb install -r -g touchpad-cursor-vX.Y.Z-bN.apk
   ```
   *(Al actualizar, HyperOS puede desactivar el servicio de accesibilidad — simplemente vuelve a activarlo en el paso 5.)*
5. Abre **Ajustes → Accesibilidad → Aplicaciones descargadas** y activa **Touchpad Cursor**.
6. Inicia el **Motor Evdev Real-Time V5** abajo.

> [!WARNING]
> **Efecto secundario de la Optimización del sistema en HyperOS:** Al desactivar **Activar optimización del sistema**, los fondos de pantalla vuelven al predeterminado del sistema. Tras completar la instalación del APK, solo tienes que volver a activar la **Optimización del sistema** y reaplicar tu fondo de pantalla elegido — tu paquete de iconos volverá automáticamente al aplicar el fondo de pantalla.

---

## Iniciando el Motor Evdev Real-Time V5 (Opcional, ADB, sin root)

Ejecútalo una vez tras instalar (y cada vez que reinicies el teléfono o actualices el APK). Cuando la tarjeta de estado en **Ajustes** se ponga verde (**"Motor activo: Evdev Real-Time V5 (autenticado)"**), puedes desconectar el cable USB — el daemon seguirá funcionando en segundo plano hasta el próximo reinicio.

### Linux / macOS

Usa el script incluido [`start-bridge.sh`](start-bridge.sh):

```bash
./start-bridge.sh
```

O ejecuta el comando único directamente (también disponible con el botón **Copiar comando ADB** dentro de la app):

```bash
adb shell 'pkill -f "[M]ouseBridgeDaemon" 2>/dev/null || true' && \
adb shell 'APK=$(pm path com.touchpadcursor | head -n1 | tr -d "\r" | cut -d: -f2); setsid app_process -Djava.class.path="$APK" / com.touchpadcursor.MouseBridgeDaemon </dev/null >/data/local/tmp/touchpad-bridge.log 2>&1 &' && \
sleep 1 && adb shell 'cat /data/local/tmp/touchpad-bridge.log'
```

### Windows (PowerShell)

```powershell
adb shell 'pkill -f "[M]ouseBridgeDaemon" 2>/dev/null || true'
adb shell 'APK=$(pm path com.touchpadcursor | head -n1 | tr -d "\r" | cut -d: -f2); setsid app_process -Djava.class.path="$APK" / com.touchpadcursor.MouseBridgeDaemon </dev/null >/data/local/tmp/touchpad-bridge.log 2>&1 &'
Start-Sleep -Seconds 1
adb shell 'cat /data/local/tmp/touchpad-bridge.log'
```

### Windows (Símbolo del sistema / CMD)

```cmd
adb shell "pkill -f '[M]ouseBridgeDaemon' 2>/dev/null || true"
adb shell "APK=$(pm path com.touchpadcursor | head -n1 | tr -d '\r' | cut -d: -f2); setsid app_process -Djava.class.path=\"$APK\" / com.touchpadcursor.MouseBridgeDaemon </dev/null >/data/local/tmp/touchpad-bridge.log 2>&1 &"
timeout /t 1 /nobreak >nul
adb shell "cat /data/local/tmp/touchpad-bridge.log"
```

---

## Transparencia de Privacidad y Seguridad

Debido a los privilegios de los servicios de Accesibilidad en Android, cada permiso en Touchpad Cursor está minimizado y documentado (consulta el modelo de amenazas completo en [`SECURITY.md`](SECURITY.md)):

- **`INTERNET`**: se usa **exclusivamente** en loopback `127.0.0.1:41973` para comunicarse con `MouseBridgeDaemon` local. La app nunca se conecta a servidores externos, declara `android:usesCleartextTraffic="false"` y no incluye ningún SDK de analítica ni telemetría.
- **`POST_NOTIFICATIONS`**: solo para la notificación persistente de control (Pausar / Ajustes / Salir).
- **No solicita `SYSTEM_ALERT_WINDOW` ni `WRITE_SETTINGS`**.
- **`canRetrieveWindowContent="true"` y `flagRetrieveInteractiveWindows`**: requeridos por Android API 26+ únicamente para que `getWindows()` detecte cuando se abre el teclado (`TYPE_INPUT_METHOD`) y pause el touchpad, además del desplazamiento de respaldo sin ADB en `LiveScrollHelper` (consulta la justificación completa y el `grep` de auditoría en [`SECURITY.md`](SECURITY.md#accessibility-permission-rationale)). **Nunca se lee, registra ni almacena texto en pantalla, contraseñas ni datos personales.** Quienes prefieran no depender de la detección de ventanas del teclado pueden desactivar **Pausar con el teclado** en Ajustes (o no activar el servicio de accesibilidad).
- **Copia de seguridad bloqueada**: `android:allowBackup="false"`, `android:fullBackupContent="false"` y `data_extraction_rules.xml` impiden exportar preferencias o tokens de sesión por copia en la nube o transferencia entre dispositivos.

---

## Arquitectura (Protocolo V5 — *Kernel Evdev Real-Time + HMAC-SHA256 Mutuo*)

1. **Hueco Físico Real con 4 Paneles (`SplitTouchpadOverlay`):**
   - 4 ventanas públicas `TYPE_ACCESSIBILITY_OVERLAY` (`TOP`, `BOTTOM`, `LEFT`, `RIGHT`) rodean un micro-hueco físico de `8×8 dp` exactamente bajo la punta del cursor para que los toques inyectados pasen directamente a la app subyacente sin bucles ni APIs ocultas.
2. **Motor Evdev Real-Time V5 (`MouseBridgeDaemon` + `EvdevTouchTracker`):**
   - Daemon Java puro incluido en el APK, ejecutado como `shell` (UID `2000`, sin root) mediante `setsid app_process`.
   - Detecta automáticamente la pantalla táctil con `getevent -p` y lee eventos `struct input_event` directamente de `/dev/input/eventX` (por debajo de `InputDispatcher` e `InputVerifier` en Android 14).
   - Inyecta flujos limpios de un solo puntero (`deviceId = -1`, `SOURCE_TOUCHSCREEN`) a hasta ~120 Hz (`MIN_MOVE_INJECT_INTERVAL_MS = 8 ms`) en las 4 rotaciones (`0°`, `90°`, `180°`, `270°`) con reanclaje continuo en los bordes.
3. **Autenticación Mutua HMAC-SHA256 (`BridgeAuthUtil` + `BridgeAuthReceiver`):**
   - Al iniciar, el daemon genera un token aleatorio de **256 bits** (`SecureRandom`, nunca registrado en logs) y lo entrega exclusivamente a `com.touchpadcursor/.BridgeAuthReceiver` mediante un broadcast explícito protegido por `android.permission.DUMP` (restringido a `shell`/sistema, inaccesible para apps de terceros).
   - Cada conexión TCP en `127.0.0.1:41973` realiza un intercambio reto-respuesta mutuo `HMAC-SHA256` (`CHAL <serverNonce>` → `AUTH2 <clientNonce> <clientMac>` → `OK AUTH2 <serverMac>`) verificado en tiempo constante (`MessageDigest.isEqual`). El token en bruto nunca viaja por el socket, los servidores falsos en el puerto `41973` son rechazados y toda lectura de línea impone un límite estricto de `256 bytes` contra ataques DoS de memoria.

---

## Compilación desde el Código Fuente (sin Gradle)

### Requisitos

- **JDK 11+** (`javac`, `keytool`)
- **Android SDK** con `build-tools` (`aapt2`, `d8`, `zipalign`, `apksigner`) y `platforms/android-34/android.jar`
- `zip` y `bash`

### Compilación y Versionado

Las versiones se gestionan en [`version.properties`](version.properties):

```bash
# Las compilaciones locales de desarrollo requieren autorización explícita para la contraseña dev:
./build.sh --allow-dev-keystore                # Compila la versión actual de version.properties
./build.sh --allow-dev-keystore --bump-patch   # Incrementa PATCH y VERSION_CODE y compila
./build.sh --allow-dev-keystore --bump-minor   # Incrementa MINOR, reinicia PATCH, incrementa VERSION_CODE
./build.sh --allow-dev-keystore --bump-major   # Incrementa MAJOR, reinicia MINOR/PATCH, incrementa VERSION_CODE
```

Los APK firmados se guardan en `dist/` (`dist/touchpad-cursor-vX.Y.Z-bN.apk` + enlace `dist/touchpad-cursor-latest.apk`), y `build.sh` imprime la huella SHA-256 del certificado de firma. Ejecutar `./build.sh` sin `KEY_PASS` (o con la contraseña dev predeterminada) falla a menos que se pase `--allow-dev-keystore`.

> **Firma para Releases Públicas:** nunca subas tu clave privada a Git (`keystore/` está en `.gitignore`). Firma releases públicas con un keystore propio fuera del repositorio:
> ```bash
> KEYSTORE_FILE=/ruta/segura/release.jks KEY_ALIAS=mi_clave KEY_PASS='contraseña_fuerte' ./build.sh
> sha256sum dist/touchpad-cursor-v*.apk > dist/SHA256SUMS.txt
> ```
> Conserva una copia de seguridad segura de tu keystore: es obligatorio para todas las actualizaciones futuras.

### Ejecutar las Pruebas Automatizadas (35 unitarias + 12 del daemon + 7 del cliente en loopback, Java puro)

Consulta [`docs/testing.md`](docs/testing.md), [`docs/manual-test-checklist.md`](docs/manual-test-checklist.md) y [`CONTRIBUTING.md`](CONTRIBUTING.md) para ver la estrategia completa de pruebas (incluyendo el flujo de smoke test en emulador Android 14) y guía de contribución.

```bash
ANDROID_JAR="${ANDROID_HOME:-$HOME/Android/Sdk}/platforms/android-34/android.jar"
mkdir -p build/test-classes
javac --release 11 -Xlint:all -Werror -cp "$ANDROID_JAR" -d build/test-classes \
  src/com/touchpadcursor/GeometryState.java \
  src/com/touchpadcursor/TouchpadPrefs.java \
  src/com/touchpadcursor/InjectionMode.java \
  src/com/touchpadcursor/Diag.java \
  src/com/touchpadcursor/TouchpadSessionState.java \
  src/com/touchpadcursor/MultiFingerGestureTracker.java \
  src/com/touchpadcursor/GestureEngine.java \
  src/com/touchpadcursor/EvdevTouchTracker.java \
  src/com/touchpadcursor/LandscapeAutoController.java \
  src/com/touchpadcursor/BridgeAuthUtil.java \
  src/com/touchpadcursor/BridgeProtocol.java \
  src/com/touchpadcursor/EvdevSessionController.java \
  src/com/touchpadcursor/AndroidInputBackend.java \
  src/com/touchpadcursor/MouseBridgeDaemon.java \
  src/com/touchpadcursor/MouseBridgeClient.java \
  src/com/touchpadcursor/SettingsUiModel.java \
  test/com/touchpadcursor/TouchpadUnitTests.java \
  test/com/touchpadcursor/MouseBridgeDaemonTests.java \
  test/com/touchpadcursor/MouseBridgeClientTests.java
java -cp "build/test-classes:$ANDROID_JAR" com.touchpadcursor.TouchpadUnitTests
java -cp "build/test-classes:$ANDROID_JAR" com.touchpadcursor.MouseBridgeDaemonTests
java -cp "build/test-classes:$ANDROID_JAR" com.touchpadcursor.MouseBridgeClientTests
```

---

## Licencia

Distribuido bajo la licencia **MIT**. Consulta [`LICENSE`](LICENSE) para más detalles.
