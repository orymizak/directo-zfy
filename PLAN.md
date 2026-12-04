# PLAN — Directo Zfy: módulo `core` común y versión de escritorio

Plan vivo para continuar tras una interrupción. Marca `[x]` al terminar cada paso **solo con
evidencia** (compilación, captura o log) y anota la fecha. Idioma de trabajo: español.

## 0. Cómo retomar
1. Lee este archivo, `AGENTS.md` y la memoria del proyecto (estado del 04-12-2026).
2. `git status`: lo de la TV de esa fecha **sigue sin commit** (ver §6). No lo pierdas ni lo mezcles
   en un mismo commit con el escritorio sin que el usuario lo pida.
3. Busca la primera casilla `[ ]` de §4 y sigue desde ahí.
4. Compila siempre la TV tras tocar `core`:
   `./gradlew assembleDebug --offline -q -PlibrespotLocal=true`, e instala en la TV
   (`adb connect 192.168.1.86:5555`; la IP puede cambiar, pregúntala).

## 1. Decisiones del usuario (04-12-2026), no reabrir sin que lo pida
- **Lenguaje:** Java en todo, sin Rust. La TV sigue en Java y el escritorio también, sobre el fork
  `orymizak/librespot-java`.
- **Sistemas del escritorio:** macOS, Windows y Linux desde la primera versión.
- **Alcance de la v1 de escritorio:** todo, con reproductor (cola, música local y online).
- **ffmpeg:** **incluido** en la app (binario GPL); se declara en `LICENCIAS.md`.
- **Código común:** módulo `core` (Java puro) que usan la TV (`app`) y el escritorio (`desktop`).
- **Funciones solo del escritorio** (la TV no las muestra):
  - Configuración › Avanzado: **formato preferido de descarga**.
  - **Selector de carpeta** de descargas.
  - **Conversor de formato** integrado. Por defecto **ogg, sin convertir**; otros formatos con ffmpeg.
  - **Botón "Abrir carpeta"** en la sección Canciones, arriba, junto al Gestor.

## 2. Arquitectura

```
directo-zfy/
├── core/      java-library (Java 17), sin Android
├── app/       Android TV (depende de :core)
└── desktop/   JavaFX (depende de :core); jlink/jpackage para los 3 SO
```

### 2.1 `core` (paquete `com.directozfy.core`)
- Anotaciones: `androidx.annotation:annotation` (jar JVM puro), así los imports no cambian.
- Logs: **slf4j**, que ya usa librespot. En la TV, `log/AndroidSlf4jProvider` ya existe.
- Base64: `java.util.Base64` (en lugar de `android.util.Base64`). URIs: `java.net.URI`
  (en lugar de `android.net.Uri`).
- Textos: `core` **no** tiene textos de interfaz. Lanza excepciones con tipo (p. ej.
  `RateLimitedException`, `PlaybackUnavailableException(reason)`, `SessionUnavailableException`)
  y cada app las traduce con sus recursos.
- Sesión: interfaz `SessionProvider { Session requireSession(long timeoutMs) throws IOException; }`.
  - TV: `SpotifySessionManager` la implementa. Se queda en `app` con NSD/Zeroconf, EncryptedSharedPreferences y Handler.
  - Escritorio: `DesktopSession` la implementa con OAuth PKCE en el navegador y redirección a localhost.
  - Lo común sale de `SpotifySessionManager` y pasa a core como `SessionKeeper`: crear la sesión, revivirla (`requireSession`) y comprobar la reproducción (`checkPlayback`). El almacén de credenciales queda detrás de una interfaz (`CredentialStore`).

| Pasa a `core` | Desde (app) | Qué hay que cambiar |
|---|---|---|
| `OnlineTrack`, `ExtractedSource`, `OnlineSearchProvider`, `OnlineSourceExtractor` | `online/` | nada (anotaciones) |
| `HttpClientProvider` | `online/` | nada |
| `SearchThrottle` | `online/` | `SystemClock` → `System.nanoTime` |
| `ArtistImages` | `online/` | `Handler`/`LruCache` → callback + caché propia; el hilo de UI lo pone la app |
| `SpotifyPkceAuth` | `spotify/` | `Uri` → `URI`, Base64 |
| `OAuthRelayServer` | `spotify/` | Base64, Log; textos HTML por parámetro (los pasa cada app) |
| `SpotifySearchProvider` | `spotify/` | `Context` → `SessionProvider`; 429 → `RateLimitedException` |
| `SpotifyLibrary` | `spotify/` | `Context` → `SessionProvider` |
| `SpotifyStreamServer` | `spotify/` | `Context` → `SessionProvider` + carpeta de caché; conserva `detectOggHeaderOffset` |
| `SpotifySourceExtractor` | `spotify/` | `Context` → `SessionProvider`; error tipado |
| `AudioTagger` | `data/` | nada (ya es Java puro) |
| Lógica pura de `DownloadHelper` | `data/` | `splitTitle`, `parseDownloadName`, `sanitizeFileName`, cola de descargas activas (`Active`, pausa, cancelar) y la descarga de stream a archivo. La carpeta (`Environment`) y MediaStore se quedan en la app. |
| `PlaylistManager`/`FavoritesManager`/`HistoryManager` (modelo) | `data/` | separar el modelo JSON del almacenamiento (`SharedPreferences` en la TV, archivo JSON en el escritorio) |

### 2.2 `desktop`
- UI: **JavaFX** (openjfx, plugin `org.openjfx.javafxplugin`). Estilo de la familia: Metro
  plano, Open Sans Light, acento verde de directo-zfy. Mismas secciones que la TV: Local
  (Canciones/Favoritos/Playlists/Historial) | Remoto, Gestor y Configuración con General,
  Reproductor y Avanzado.
- Textos: generados desde `scripts/i18n/strings.py` (añadir salida `.properties` para el
  escritorio). **Nunca hardcodear.**
- **Audio: un solo motor para todo.** `ffmpeg -ss <pos> -i <fuente> -f s16le -ar 44100 -ac 2 -`
  → `javax.sound.sampled.SourceDataLine`.
  - Local: la fuente es la ruta del archivo (ogg/mp3/flac/m4a…).
  - Online: la fuente es la URL de `SpotifyStreamServer` (127.0.0.1, con Range). ffmpeg busca por HTTP.
  - Pausa: dejar de leer la línea. Para saltar a otro punto se reinicia ffmpeg con `-ss`. Volumen por software (escalar el PCM).
- **Conversor:** la descarga guarda el Ogg de Spotify sin cabecera propia
  (`detectOggHeaderOffset`) y con etiquetas. Si el formato preferido no es ogg,
  `ffmpeg -i in.ogg -map_metadata 0 [-c:a libmp3lame -q:a 2 | -c:a flac | -c:a aac -b:a 256k] out`
  y después se vuelven a escribir la carátula y las etiquetas.
- **ffmpeg incluido:** por evaluar.
  - (a) Artefactos Maven de JAVE2 (`ws.schild:jave-nativebin-{win64,linux64,osx64,osxm1}`), que traen ffmpeg ya compilado.
  - (b) Builds estáticas descargadas en CI.
  - Hay que verificar la licencia y el origen de cada binario (fecha y enlace en `LICENCIAS.md`) antes de elegir. En desarrollo en macOS se puede usar `/opt/homebrew/bin/ffmpeg` como respaldo.
- **Credenciales:** archivo cifrado en la carpeta de datos del usuario. La clave va en el llavero del SO cuando se pueda (macOS Keychain / Windows DPAPI / libsecret); si no, AES con una clave local y un aviso. Nunca JSON plano.
- **Carpetas:** datos en `~/Library/Application Support/Directo Zfy` (macOS),
  `%APPDATA%\Directo Zfy` (Windows) y `~/.local/share/directo-zfy` (Linux). Descargas por defecto en
  `~/Music/Directo Zfy`, cambiable con el selector de carpeta.
- **Empaquetado:** `org.beryx.jlink` (jlink + jpackage). CI de GitHub Actions con matriz
  macOS/Windows/Linux que produce `.dmg`, `.msi` o `.exe` y `.deb`/`.AppImage`, más `SHA256SUMS`.
  Sin firma de código por ahora: avisar al usuario de Gatekeeper/SmartScreen.

## 3. Riesgos / cosas por verificar
- Licencias: JavaFX (GPL+CPE, OK), ffmpeg (GPL, OK con GPL-3.0), JAVE2 (GPL-3.0, por
  verificar), librespot-player (si se usa; el plan actual no lo necesita).
- librespot en escritorio: la comprobación de reproducción (ALLOWED/FREE/BLOCKED) aplica igual. Con cuentas que dan BLOCKED, la reproducción online no funcionará, igual que en la TV.
- La búsqueda por HTTP de ffmpeg sobre el stream local exige que `SpotifyStreamServer` responda bien a Range a mitad del archivo. Hay que probarlo.
- Para refactorizar `SpotifySessionManager` hace falta probar en la TV el inicio de sesión (QR y Connect), la reconexión y el cierre de sesión.

## 4. Fases y pasos

### Fase A — módulo `core` (la TV debe seguir igual)
- [ ] A1. `settings.gradle`: `include ':core'`; `core/build.gradle` (`java-library`, Java 17,
      librespot-lib con el mismo switch `librespotLocal`, okhttp, slf4j-api, androidx.annotation).
- [ ] A2. Mover `online/*` puros + `AudioTagger` + funciones puras de `DownloadHelper`; `app` depende
      de `:core`. Compilar la TV.
- [ ] A3. `SessionProvider` + mover `SpotifyPkceAuth`, `OAuthRelayServer`, `SpotifySearchProvider`,
      `SpotifyLibrary`, `SpotifySourceExtractor`, `SpotifyStreamServer` con excepciones tipadas;
      la app traduce. Compilar y **probar en la TV**: búsqueda, reproducir online, descarga,
      Remoto (playlists/favoritos/historial), login por QR.
- [ ] A4. `SessionKeeper` (crear/revivir/comprobar reproducción) + `CredentialStore` en core;
      `SpotifySessionManager` delega. Probar en la TV: reconexión, cerrar sesión, Connect.
- [ ] A5. Modelo de playlists/favoritos/historial en core con almacenamiento intercambiable.
- [ ] A6. Pruebas JVM en `core` (splitTitle, parseDownloadName, detectOggHeaderOffset, AudioTagger,
      modelo de playlists). `./gradlew :core:test`.

### Fase B — escritorio: base
- [ ] B1. `desktop/` con JavaFX + `application`; ventana con el diseño de la familia; i18n desde
      `strings.py` (es/en/pt).
- [ ] B2. `DesktopSession`: login PKCE en navegador, credenciales cifradas, reconexión, estado en
      Avanzado (como la TV: online desactivado por defecto, login solo en Avanzado).
- [ ] B3. Biblioteca local: escanear carpeta(s) de música (etiquetas con jaudiotagger o ffprobe —
      decidir), Canciones/Favoritos/Playlists/Historial.

### Fase C — escritorio: reproductor
- [ ] C1. Motor ffmpeg → `SourceDataLine`: reproducir, pausar, saltar, volumen, fin de pista.
- [ ] C2. Cola, siguiente/anterior, aleatorio/repetir, historial; reproductor a pantalla con
      carátula (y portada dinámica, opción "Carátula entre fotos" como en la TV).
- [ ] C3. Online: `SpotifyStreamServer` + búsqueda + Remoto; preferir la descarga si existe
      (`preferDownloaded`, como en la TV).

### Fase D — escritorio: descargas (funciones solo de escritorio)
- [ ] D1. Descarga a la carpeta elegida, etiquetas y carátula; Gestor (ancho fijo, pausa/cancelar).
- [ ] D2. Selector de carpeta (Configuración y primer uso).
- [ ] D3. Avanzado › "Formato preferido de descarga": ogg (sin convertir, por defecto), mp3, flac,
      m4a. Conversión con ffmpeg tras descargar.
- [ ] D4. Botón "Abrir carpeta" en Canciones, arriba junto al Gestor (`Desktop.open`).
- [ ] D5. Descargar playlist remota = copia local vinculada (`sourceUri`), como en la TV.

### Fase E — empaquetado y licencias
- [ ] E1. ffmpeg incluido (elegir (a) o (b) de §2.2, verificar licencia/origen con fecha).
- [ ] E2. jlink/jpackage local en macOS (`.dmg`); probar instalar y abrir.
- [ ] E3. GitHub Actions: matriz 3 SO + `SHA256SUMS`. **Pedir confirmación** antes de publicar nada.
- [ ] E4. `LICENCIAS.md` y "Acerca de" del escritorio (JavaFX, ffmpeg, librespot, Zotify zlib, etc.).

## 5. Verificación por fase
- Core: la TV compila y se prueba en el dispositivo real (no solo compilar).
- Escritorio: `./gradlew :desktop:run` y capturas; en cada SO, al menos por CI (arranque sin errores).
- Nada se marca como hecho sin evidencia; lo no probado se dice.

## 6. Estado de la TV al empezar este plan (04-12-2026, sin commit)
Instalado y probado en la TV salvo lo indicado:
- Sesión que se revive sola (`requireSession`). Sin verificar, porque el corte es intermitente.
- Reproductor: opción "Carátula entre fotos" (desactivada por defecto); fotos y movimientos de la portada dinámica más aleatorios (sin mirar en la TV).
- Menú: Local/Remoto cambian solo con el foco; arreglos de foco (inicio, izquierda, arriba, foco automático).
- Gestor con ancho fijo; "Acerca de" con el QR a la derecha de todo el bloque.
- Playlists remotas: ⬇ sin abrirlas; al descargar crea o actualiza la copia local vinculada; las ya descargadas suenan desde el archivo.
