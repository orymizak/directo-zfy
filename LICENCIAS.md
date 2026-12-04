# Licencias de directo-zfy

**directo-zfy** se publica bajo **GPL-3.0** (ver `LICENSE`) e integra el modelo de autenticación y sesión de **Zotify** (licencia **zlib**) mediante **librespot-java** (licencia **Apache-2.0**).

## Atribución de Zotify (licencia zlib)

> **Zotify** — `Copyright (c) 2026 Zotify Contributors` — Licencia **zlib**
>
> Este proyecto adapta el modelo de autenticación (`LoginHandler` / OAuth PKCE y credenciales reutilizables) y la arquitectura de sesión de Zotify, marcándose explícitamente como obra derivada/modificada conforme a los términos de la licencia zlib.

## Componentes y dependencias

| Componente | Autor | Licencia | Uso | Estado |
|---|---|---|---|---|
| librespot-java (`librespot-lib`, fork modificado [orymizak/librespot-java](https://github.com/orymizak/librespot-java) basado en librespot-org/librespot-java `52a8c24`) | librespot-org / gianlu; modificaciones: orymizak | Apache-2.0 | motor de sesión y streaming Spotify | dependencia enlazada (fork) |
| go-librespot (`spclient/pathfinder.go`, `daemon/search.go`) | devgianlu y colaboradores — github.com/devgianlu/go-librespot | GPL-3.0 | referencia de la búsqueda por pathfinder (consulta `searchTracks` y su hash) en `SpotifySearchProvider` | adaptado (consultado 03-12-2026) |
| librespot (Rust; `protocol/proto/collection2v2.proto`, `audio/src/fetch/mod.rs`) | librespot-org y colaboradores — github.com/librespot-org/librespot | MIT | referencia: biblioteca remota (`SpotifyLibrary`, colección por spclient) y correcciones portadas al fork (p. ej. respaldo de CDN, librespot#1722) | adaptado (consultado 04-12-2026) |
| Zotify (modelo `LoginHandler`) | Zotify Contributors (`Copyright (c) 2026`) | zlib | diseño de autenticación y sesión reutilizable | atribución conservada |
| Media3 / ExoPlayer 1.4.1 | Google | Apache-2.0 | reproducción de audio | dependencia |
| OkHttp 4.12.0 | Square | Apache-2.0 | cliente HTTP compartido (`HttpClientProvider`) | dependencia |
| AndroidX (`appcompat`, `recyclerview`, `documentfile`, `security-crypto`) | Google | Apache-2.0 | UI, almacenamiento SAF y credenciales cifradas (`EncryptedSharedPreferences`) | dependencia |
| ZXing (`core` 3.5.3) | ZXing Authors | Apache-2.0 | generación local de códigos QR para login en TV | dependencia |
| Open Sans / Noto Sans | Steve Matteson / Google | Apache-2.0 / OFL | fuentes (logos: Noto Sans Bold) | verificar |
| WindowsIcons / Modern UI Icons | Templarian | CC BY 3.0 (según `strings.xml`) | iconos | **verificar licencia y exigir atribución en "Acerca de"** |
| Material Design Icons (`res/drawable/ic_mdi_*.xml` e `ic_menu_search.xml`) | Templarian / Pictogrammers — github.com/Templarian/MaterialDesign | Pictogrammers Free License / Apache-2.0 | iconos del reproductor | acreditado en "Acerca de › Créditos" |
| `MetroLoaderView` (animación de carga de 5 puntos) | sin atribución (decisión del autor, 30-11-2026) | — | `ui/MetroLoaderView.java` | — |
| Estilo de avisos/foco (`ui/Notice.java`, `ui/Modals.java`) | David, de directo-tv | MIT (directo-tv) | código propio adaptado | compatible |
| Fotos de la Portada dinámica (Wikidata + Wikimedia Commons) | autor de cada foto | la de cada archivo (CC BY, CC BY-SA, CC0, dominio público…) | se descargan al reproducir, no se redistribuyen con la app | crédito dinámico en Configuración › Acerca de › Créditos |
| Logos e iconos de la app (set v15 "Directo Zfy": forma en Z, degradado #083518 → #1DB954, Noto Sans Bold) | autor del proyecto | por confirmar (origen de la forma en Z) | recursos propios (`iconos-directo-zfy/`) | — |
| JavaFX / OpenJFX 21.0.5 (`javafx.controls`) | Oracle / OpenJFX Contributors | GPL-2.0 con Classpath Exception | interfaz gráfica de la versión de escritorio (`desktop`) | dependencia enlazada |
| FFmpeg 9.0 (binario estático compilado con `--enable-gpl`) vía JAVE2 `ws.schild:jave-nativebin-{osxm1,osx64,win64,linux64,linux-arm64}:4.2.0` | FFmpeg developers / Andre Schild (Aarboard AG) — [github.com/a-schild/jave2](https://github.com/a-schild/jave2) y Maven Central (`repo1.maven.org/maven2/ws/schild/`) | GPL-3.0 (POM verificado el 04-12-2026) | decodificación de audio y conversión de descargas (`ogg`/`mp3`/`flac`/`m4a`) en escritorio | binario incluido en el instalador (`$APPDIR/bin/ffmpeg`) |
| OpenJDK 17 (imagen JRE generada con `jlink`/`jpackage`) | OpenJDK Contributors | GPL-2.0 con Classpath Exception | entorno de ejecución incluido en los instaladores de escritorio | incluido en el paquete |
| SLF4J (`slf4j-api`, `slf4j-simple` 2.0.16) | QOS.ch | MIT | registro de logs en `core` y `desktop` | dependencia |
| JSON-java (`org.json:json` 20240303) | JSON.org | The JSON License | serialización JSON en `desktop` y pruebas JVM de `core` | dependencia |
