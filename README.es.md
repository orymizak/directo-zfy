<p align="center">
  <img src="docs/logo.png" alt="Directo Zfy" width="400">
</p>

<p align="center">
  <b>Reproductor de música para Android TV y escritorio, con biblioteca local e integración de Zotify.</b><br>
  Android TV 7.0+ (ARMv7 / ARM64) · macOS (Apple Silicon) · Windows (x64) · Linux (x64)
</p>

<p align="center">
  <a href="README.md">English</a> · <b>Español</b> · <a href="README.pt.md">Português</a>
</p>

---

> [!WARNING]
> **La integración en línea requiere una cuenta de Spotify Premium antigua.**
> Buscar y explorar tu biblioteca funciona con cualquier cuenta, pero reproducir y descargar solo
> funcionan con cuentas a las que Spotify todavía entrega las claves de audio por esta vía. Las
> cuentas gratuitas no las reciben y muchas cuentas recientes tampoco, aun con Premium. Consulta
> [librespot-org/librespot#1649](https://github.com/librespot-org/librespot/issues/1649) ("Audio key error").
> Al iniciar sesión, la app comprueba tu cuenta y muestra el resultado en Configuración › Avanzado.
> La biblioteca local funciona sin ninguna cuenta.

## Descripción

Directo Zfy es un reproductor de música para Android TV y escritorio (macOS, Windows, Linux):
reproduce tu música local y, para quien lo active, integra el motor de
[Zotify](https://github.com/Googolplexed0/zotify) a través de
[librespot-java](https://github.com/orymizak/librespot-java). La app siempre abre en tu biblioteca
local; no se conecta a nada en línea hasta que lo activas en Configuración › Avanzado.

## Novedades

- **App de escritorio (macOS, Windows, Linux):** instaladores nativos (`.dmg`, `.msi`, `.deb`) con
  Java 17, JavaFX 21 y FFmpeg incluidos, sin instalar dependencias aparte.
- **Local | Remoto** en el menú lateral. Remoto muestra tu cuenta de Spotify, solo lectura:
  búsqueda, canciones guardadas, playlists e historial reciente.
- **Playlists remotas descargables:** ⬇ crea (o actualiza) una copia local vinculada y descarga sus
  canciones, sin abrir la playlist. Las canciones ya descargadas se reproducen desde el archivo.
- **Sesión más estable:** si se cae la conexión, la app se reconecta en segundo plano con las
  credenciales guardadas.
- **Reproducción más estable:** si un servidor del CDN de Spotify responde con error, se prueba el
  siguiente (fork de librespot-java, ver abajo).
- Las descargas se guardan en Ogg Vorbis con etiquetas en `Music/directo-zfy` y se marcan con un ✓.

## Funciones

- Biblioteca local y USB (MediaStore y carpetas SAF)
- Navegación pensada para el D-pad del mando; también táctil
- Cola, historial, favoritos, playlists y temporizador
- Carátula a pantalla completa y carátula dinámica con fotos del artista (Wikimedia Commons)
- Interfaz en español, inglés y portugués; tamaño de interfaz ajustable
- Integración en línea opcional en Configuración › Avanzado (desactivada por defecto):
  - inicio de sesión desde el móvil con un código QR, o con Spotify Connect en la misma Wi-Fi;
    sin escribir en la TV
  - credenciales cifradas con el Android Keystore
  - búsqueda, biblioteca remota, reproducción y descargas con gestor de descargas
- Avisos de nueva versión dentro de la app, verificados con `SHA256SUMS`

## Requisitos

- **Android TV:** 7.0 (API 24) o superior; ARMv7 o ARM64 (equipo de referencia: Sony BRAVIA VU3, Android 11, 2 GB de RAM)
- **Escritorio:** macOS (Apple Silicon / arm64), Windows (x64) o Linux (x64, Debian/Ubuntu); Java y FFmpeg ya vienen incluidos en el instalador
- **Integración en línea opcional:** una cuenta de Spotify Premium antigua (ver el aviso de arriba)

## Instalación y actualizaciones

### Android TV

Descarga el `.apk` desde [Releases](https://github.com/orymizak/directo-zfy/releases) y verifícalo
con `SHA256SUMS`. En Android TV, permite instalar apps de origen desconocido al gestor de archivos
o navegador que uses. A partir de ahí la app te avisa cuando hay una versión nueva y la instala
desde Configuración › General › *Buscar actualizaciones ahora*.

### Escritorio (macOS, Windows, Linux)

Descarga el instalador de tu sistema desde [Releases](https://github.com/orymizak/directo-zfy/releases)
y verifícalo con `SHA256SUMS-desktop.txt`:

- **macOS (Apple Silicon):** `Directo-Zfy-*-macos-arm64.dmg`
- **Windows (x64):** `Directo-Zfy-*-windows-x64.msi`
- **Linux (x64):** `Directo-Zfy-*-linux-x64.deb`

> [!NOTE]
> **Instaladores de escritorio sin firma de código:**
> - **macOS (Gatekeeper):** la primera vez, clic derecho → *Abrir* (o ejecuta `xattr -cr "/Applications/Directo Zfy.app"`).
> - **Windows (SmartScreen):** pulsa *Más información* → *Ejecutar de todas formas*.

## Compilar

JDK 17 (y Android SDK `compileSdk 34` para `:app`). El proyecto tiene tres módulos:

- `core`: Java puro (sin Android). Contratos en línea, capa Spotify/librespot, cliente HTTP, almacenes y etiquetado.
- `app`: la app de Android TV.
- `desktop`: la app de escritorio en JavaFX (macOS, Windows, Linux).

```bash
./gradlew assembleDebug              # APK debug de Android TV
./gradlew assembleRelease            # APK release de Android TV (R8; fírmalo antes de instalar)
./gradlew :desktop:run               # Ejecutar la app de escritorio desde el código fuente
./gradlew :desktop:jpackageInstaller # Instalador nativo para el SO actual (.dmg / .msi / .deb)
```

- Los textos de la interfaz salen de `scripts/i18n/strings.py`: edítalo y ejecuta
  `python3 scripts/i18n/strings.py`. No edites a mano `res/values*/strings.xml`.
- librespot-java viene del fork [`orymizak/librespot-java`](https://github.com/orymizak/librespot-java)
  por JitPack, fijado a un hash de commit completo. Con `librespotLocal=true` en `gradle.properties`
  (o `-PlibrespotLocal=true`) se usa un clon en `./librespot-java/`, instalado con
  `mvn -q -pl lib -am -DskipTests install`.

### Publicar una versión

1. Sube `versionName` y `versionCode` en `app/build.gradle`.
2. Firma el APK de release, siempre con la misma clave.
3. Crea el release con la etiqueta `vX.Y` (o `vX.Y.Z`) y adjunta el `.apk` y su `SHA256SUMS`
   (`shasum -a 256 *.apk > SHA256SUMS`).
4. Al subir la etiqueta `v*`, GitHub Actions (`.github/workflows/desktop-release.yml`) compila y
   adjunta automáticamente los instaladores `.dmg`, `.msi`, `.deb` y `SHA256SUMS-desktop.txt`.

## El fork de librespot-java

[librespot-java](https://github.com/librespot-org/librespot-java) original ya no se mantiene.
Directo Zfy lo mantiene vivo en [orymizak/librespot-java](https://github.com/orymizak/librespot-java)
(rama `dev`), portando correcciones de [librespot](https://github.com/librespot-org/librespot) (Rust).
Hasta ahora:

- tokens de acceso por Login5 en lugar del endpoint keymaster de Mercury, ya retirado
- hosts de spclient tomados de apresolve, y búsqueda por Mercury eliminada (Spotify la retiró)
- `ApiClient` acepta URLs `https://` absolutas, así otros servicios de Spotify reutilizan los tokens
- respaldo de CDN: si una URL del CDN responde con error, se prueba la siguiente (port de
  [librespot#1722](https://github.com/librespot-org/librespot/pull/1722))

Detalle en el `CHANGELOG.md` del fork.

## Próximamente

- Caché de la biblioteca remota, para que las colecciones grandes carguen más rápido.

## Créditos y licencia

Directo Zfy se publica bajo [GPL-3.0](LICENSE). Los componentes y sus licencias están en
[`LICENCIAS.md`](LICENCIAS.md); en particular:

- [Zotify](https://github.com/Googolplexed0/zotify): Zotify Contributors, licencia zlib
- [librespot-java](https://github.com/librespot-org/librespot-java): librespot-org, Apache-2.0
  (fork mantenido en [orymizak/librespot-java](https://github.com/orymizak/librespot-java))
- [librespot](https://github.com/librespot-org/librespot): librespot-org, MIT (referencia del fork)

## Aviso

Directo Zfy no está afiliado a Spotify ni cuenta con su respaldo. El
[aviso de Zotify](https://github.com/Googolplexed0/zotify#disclaimer) se aplica a los términos de
uso de la integración.
