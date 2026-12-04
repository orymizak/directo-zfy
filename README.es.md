<p align="center">
  <img src="docs/logo-readme.png" alt="Directo Zfy" width="400">
</p>

<p align="center">
  <b>Reproductor de música para Android TV, con biblioteca local/USB e integración de Zotify.</b><br>
  Android 7.0+ (API 24) · ARMv7 / ARM64 · Pensado para el D-pad
</p>

<p align="center">
  <a href="README.md">English</a> · <b>Español</b> · <a href="README.pt.md">Português</a>
</p>

---

> [!WARNING]
> **La integración en línea requiere una cuenta de Spotify Premium antigua.**
> Buscar funciona con cualquier cuenta, pero reproducir y descargar solo funcionan con cuentas a las
> que Spotify todavía entrega las claves de audio por esta vía. Las cuentas gratuitas no las reciben
> y muchas cuentas recientes tampoco, aun con Premium. Consulta
> [librespot-org/librespot#1649](https://github.com/librespot-org/librespot/issues/1649) ("Audio key error").
> Al iniciar sesión, la app comprueba tu cuenta y muestra el resultado en Configuración › Avanzado.
> La biblioteca local funciona sin ninguna cuenta.

## Descripción

Directo Zfy es una interfaz para TV: reproduce tu música local con el mando y, para quien lo
active, integra el motor de [Zotify](https://github.com/Googolplexed0/zotify) a través de
[librespot-java](https://github.com/orymizak/librespot-java).

## Funciones

- Biblioteca local y USB (MediaStore y carpetas SAF)
- Navegación pensada para el D-pad del mando, también táctil
- Cola, historial, favoritos, playlists y temporizador
- Carátula a pantalla completa y portada dinámica
- Interfaz en español, inglés y portugués; tamaño de interfaz ajustable
- Integración de Zotify, en Configuración › Avanzado (desactivada por defecto)
- Avisos de nuevas versiones desde la app

## Requisitos

- Android TV 7.0 (API 24) o superior; ARMv7 o ARM64
- Dispositivo de referencia: Sony BRAVIA VU3 (Android 11)
- Para la integración (opcional): una cuenta de Spotify Premium antigua (ver el aviso de arriba)

## Instalación y actualización

Descarga el `.apk` de [Releases](https://github.com/orymizak/directo-zfy/releases) y comprueba su
`SHA256SUMS`. En Android TV, permite instalar desde orígenes desconocidos al gestor de archivos o
navegador que uses. A partir de ahí la app avisa cuando hay una versión nueva y la instala desde
Configuración › General › *Buscar actualizaciones ahora*.

## Compilar

JDK 17 y Android SDK (compileSdk 34).

```bash
./gradlew assembleDebug
./gradlew assembleRelease   # R8; firmar antes de instalar
```

- Los textos de la interfaz salen de `scripts/i18n/strings.py`: edítalo y ejecuta
  `python3 scripts/i18n/strings.py`. No edites `res/values*/strings.xml` a mano.
- librespot-java viene del fork [`orymizak/librespot-java`](https://github.com/orymizak/librespot-java)
  por JitPack. Con `librespotLocal=true` en `gradle.properties` se usa un clon en `./librespot-java/`,
  instalado con `mvn -q -pl lib -am -DskipTests install`.

### Publicar una versión

1. Sube `versionName` y `versionCode` en `app/build.gradle`.
2. Firma el APK de release, siempre con la misma clave.
3. Crea el release con tag `vX.Y.Z` y adjunta el `.apk` y su `SHA256SUMS`
   (`shasum -a 256 *.apk > SHA256SUMS`).

## Créditos y licencia

Directo Zfy se publica bajo [GPL-3.0](LICENSE). El detalle de componentes y licencias está en
[`LICENCIAS.md`](LICENCIAS.md); en particular:

- [Zotify](https://github.com/Googolplexed0/zotify): Zotify Contributors, licencia zlib
- [librespot-java](https://github.com/librespot-org/librespot-java): librespot-org, Apache-2.0
  (fork mantenido en [orymizak/librespot-java](https://github.com/orymizak/librespot-java))

## Descargo de responsabilidad

Directo Zfy no está afiliado a Spotify ni cuenta con su aprobación. Para los términos de uso de la
integración se aplica el [descargo de responsabilidad de Zotify](https://github.com/Googolplexed0/zotify#disclaimer).
