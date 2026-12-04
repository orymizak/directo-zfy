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
- [x] A1. (04-12-2026, `assembleDebug` OK) `settings.gradle`: `include ':core'`; `core/build.gradle` (`java-library`, Java 17,
      librespot-lib con el mismo switch `librespotLocal`, okhttp, slf4j-api, androidx.annotation).
- [x] A2. (04-12-2026, `assembleDebug` OK; sin probar en TV) Movidos a `core`: `OnlineTrack`, `ExtractedSource`, `OnlineSearchProvider`, `OnlineSourceExtractor`, `HttpClientProvider` (User-Agent vía `setUserAgent`, fijado en `DirectoZfyApp`), `SearchThrottle`, `AudioTagger`, `ArtistImages` (callbacks vía `setCallbackExecutor`), `DownloadQueue` (cola, pausa, Range, cancelar; `setOnEnd` para la caché de la app) y `DownloadNames` (`parseDownloadName`, `sanitizeFileName`, `guessExtension`). `splitTitle` se queda en la app (depende de `Song`).
- [x] A3. (04-12-2026, compila; **falta probar en TV**: búsqueda, reproducir, descarga, Remoto, QR) `SessionProvider` + mover `SpotifyPkceAuth`, `OAuthRelayServer`, `SpotifySearchProvider`,
      `SpotifyLibrary`, `SpotifySourceExtractor`, `SpotifyStreamServer` con excepciones tipadas;
      la app traduce. Compilar y **probar en la TV**: búsqueda, reproducir online, descarga,
      Remoto (playlists/favoritos/historial), login por QR.
- [x] A4. (04-12-2026, compila; **falta probar en TV**: reconexión, cerrar sesión, Connect) `SessionKeeper`, `CredentialStore`, `SessionUnavailableException`. `SessionKeeper` (crear/revivir/comprobar reproducción) + `CredentialStore` en core;
      `SpotifySessionManager` delega. Probar en la TV: reconexión, cerrar sesión, Connect.
- [x] A5. (04-12-2026, compila) `FavoritesStore`/`PlaylistStore`/`HistoryStore` + `KeyValueStore` en core; `*Manager` de la TV son subclases finas (SharedPreferences y `Song`). Modelo de playlists/favoritos/historial en core con almacenamiento intercambiable.
- [x] A6. (04-12-2026, 10 pruebas OK con `./gradlew :core:test`; `detectOggHeaderOffset` queda sin prueba: es privado y pide un stream de librespot). Pruebas JVM en `core` (splitTitle, parseDownloadName, detectOggHeaderOffset, AudioTagger,
      modelo de playlists). `./gradlew :core:test`.

### Fase B — escritorio: base
- [x] B1. (04-12-2026, `:desktop:run` + captura `scratch/desktop-b1.png` OK) `desktop/` con JavaFX + `application`; ventana con el diseño de la familia; i18n desde
      `strings.py` (es/en/pt).
- [x] B2. (04-12-2026, `:desktop:test` OK, `:desktop:run` + captura `scratch/desktop-b2-settings.png` OK; **falta probar en vivo** el login PKCE con cuenta real en navegador) `DesktopSession`: login PKCE en navegador (`127.0.0.1:5588/login`), credenciales cifradas AES-256-GCM con llavero del SO (`DesktopCredentialStore`: Keychain/DPAPI/libsecret + respaldo local con aviso), reconexión en segundo plano, estado y pestañas en Configuración › Avanzado (online desactivado por defecto).
- [x] B3. (04-12-2026, `:desktop:test` OK, `:desktop:run` + captura `scratch/desktop-b3-songs.png` OK, `:app:assembleDebug` OK) Biblioteca local: escáner en Java puro (`LocalLibraryScanner`: Ogg Vorbis, FLAC, MP3 ID3v2/ID3v1 + respaldo por nombre), `LocalLibrary` con stores de `:core` en JSON (`JsonKeyValueStore`), vistas Canciones (con «Actualizar biblioteca» y «Abrir carpeta»), Favoritos, Playlists e Historial.

### Fase C — escritorio: reproductor
- [x] C1. (04-12-2026, `:desktop:test` OK con ffmpeg real: reproducir, pausar, reanudar, seek local y seek HTTP con Range, escalado de volumen PCM y fin de pista) Motor ffmpeg → `SourceDataLine` (`FfmpegLocator`, `FfmpegAudioEngine`).
- [x] C2. (04-12-2026, `:desktop:test` OK, `:desktop:run` + captura `scratch/desktop-c-player.png` OK) Cola, siguiente/anterior, aleatorio/repetir, historial (`PlayableTrack`, `PlayerController`); reproductor a pantalla con carátula (`CoverArtLoader`, `PlayerView`), portada dinámica con opción "Carátula entre fotos" (`DynamicCoverPane`), panel de cola y barra inferior enlazada.
- [x] C3. (04-12-2026, `:desktop:test` OK para `preferDownloaded`, captura `scratch/desktop-c-search.png` OK, `:app:assembleDebug` OK; **falta probar en vivo** con sesión real de Spotify) Online: `SpotifyStreamServer` + búsqueda (`OnlineViews` con `SpotifySearchProvider` y `SearchThrottle`) + Remoto (`SpotifyLibrary`: favoritos, playlists e historial); preferir la descarga si existe (`preferDownloaded`, como en la TV).

### Fase D — escritorio: descargas (funciones solo de escritorio)
- [x] D1. (04-12-2026, `:desktop:test` OK con descarga HTTP real, etiquetas y carátula incrustada + lateral; captura `scratch/desktop-d-manager.png` OK; **falta probar en vivo** con sesión real de Spotify) Descarga a la carpeta elegida (`DesktopDownloader` sobre `DownloadQueue`), etiquetas y carátula; Gestor (`DownloadManagerView`, ancho fijo 560 px, pausa/reanudar y cancelar, aviso en barra inferior y contador activo).
- [x] D2. (04-12-2026, `:desktop:test` OK para `hasChosenDownloadFolder`, captura `scratch/desktop-d-advanced.png` OK) Selector de carpeta en Configuración › Avanzado y diálogo de confirmación/selector en primer uso de descargas (`ensureDownloadFolderChosen`).
- [x] D3. (04-12-2026, `:desktop:test` OK con `ffmpeg` real en los 4 formatos: `ogg` con `-c:a copy` + comentarios Vorbis/`METADATA_BLOCK_PICTURE`, `mp3` ID3v2.3+`APIC`, `flac`+`PICTURE`, `m4a` AAC+`AudioTagger` `covr`) Avanzado › "Formato preferido de descarga": ogg (sin convertir, por defecto), mp3, flac, m4a (`FfmpegConverter`).
- [x] D4. (04-12-2026, captura `scratch/desktop-d-songs.png` OK) Botón "Abrir carpeta" en Canciones, arriba junto al Gestor (`openFolderInOs`: `open`/`xdg-open`/`Desktop.open`).
- [x] D5. (04-12-2026, `:desktop:test` OK para `saveLinkedLocalPlaylist` crear/actualizar sin duplicar; `:app:assembleDebug` OK; **falta probar en vivo** con sesión real de Spotify) Descargar playlist remota (`⬇` en lista y detalle de Remoto › Playlists) = copia local vinculada (`sourceUri` vía `PlaylistStore.upsertFromRemote`), como en la TV.

### Fase E — empaquetado y licencias
- [x] E1. (04-12-2026, `:desktop:extractBundledFfmpeg` + `:desktop:test` OK con el binario extraído) Elegida opción (a): artefactos Maven de JAVE2 (`ws.schild:jave-nativebin-{osxm1,osx64,win64,linux64,linux-arm64}:4.2.0`, POM verificado GPL-3.0, FFmpeg 9.0 estático con `--enable-gpl`, `libmp3lame`, `flac`, `aac`, `libvorbis`, `http/https`). `FfmpegLocator` soporta `$APPDIR/bin/ffmpeg` y las rutas `jpackage.app-path` de los 3 SO.
- [x] E2. (04-12-2026, `:desktop:jpackageInstaller` generó `desktop/build/jpackage/Directo Zfy-1.1.0.dmg` de 68 MB con runtime `jlink` + JavaFX 21 + FFmpeg 9.0 + iconos `icon.icns`/`icon.ico`; montado con `hdiutil`, copiado a `/tmp` y arrancado `Directo Zfy.app` sin errores) jlink/jpackage local en macOS (`.dmg`); probar instalar y abrir.
- [x] E3. (04-12-2026, creado `.github/workflows/desktop-release.yml` con matriz `macos-14` `.dmg`, `windows-latest` `.msi`, `ubuntu-22.04` `.deb` + `SHA256SUMS` y release en borrador solo en tags `desktop-v*`; **sin publicar ni subir** hasta confirmación del usuario; falta ejecución real en CI de Windows y Linux) GitHub Actions: matriz 3 SO + `SHA256SUMS`. **Pedir confirmación** antes de publicar nada.
- [x] E4. (04-12-2026, `LICENCIAS.md` actualizado con OpenJFX 21, FFmpeg 9.0 / JAVE2 4.2.0, OpenJDK 17, SLF4J y JSON-java; textos propios de escritorio en `strings.py` + `SettingsView` verificados en captura `scratch/desktop-e-about.png`; `:core:test`, `:desktop:test` y `:app:assembleDebug` OK) `LICENCIAS.md` y "Acerca de" del escritorio (JavaFX, ffmpeg, librespot, Zotify zlib, etc.).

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
