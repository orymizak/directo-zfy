<p align="center">
  <img src="docs/logo.png" alt="Directo Zfy" width="400">
</p>

<p align="center">
  <b>Player de música para Android TV e desktop, com biblioteca local e integração com o Zotify.</b><br>
  Android TV 7.0+ (ARMv7 / ARM64) · macOS (Apple Silicon) · Windows (x64) · Linux (x64)
</p>

<p align="center">
  <a href="README.md">English</a> · <a href="README.es.md">Español</a> · <b>Português</b>
</p>

---

> [!WARNING]
> **A integração online exige uma conta Spotify Premium antiga.**
> Buscar e explorar sua biblioteca funciona com qualquer conta, mas tocar e baixar só funcionam com
> contas às quais o Spotify ainda entrega as chaves de áudio por esta via. Contas gratuitas nunca as
> recebem, e muitas contas recentes também não, mesmo com Premium. Veja
> [librespot-org/librespot#1649](https://github.com/librespot-org/librespot/issues/1649) ("Audio key error").
> Ao entrar, o app verifica sua conta e mostra o resultado em Configurações › Avançado.
> A biblioteca local funciona sem nenhuma conta.

## Visão geral

Directo Zfy é um player de música para Android TV e desktop (macOS, Windows, Linux): toca sua
biblioteca local e, para quem ativar, integra o motor do [Zotify](https://github.com/Googolplexed0/zotify)
por meio do [librespot-java](https://github.com/orymizak/librespot-java). O app sempre abre na sua
biblioteca local; nada online acontece até você ativar em Configurações › Avançado.

## Novidades

- **App desktop (macOS, Windows, Linux):** instaladores nativos (`.dmg`, `.msi`, `.deb`) com
  Java 17, JavaFX 21 e FFmpeg incluídos, sem precisar instalar nada à parte.
- **Local | Remoto** no menu lateral. Remoto mostra sua conta do Spotify, somente leitura:
  busca, músicas salvas, playlists e tocadas recentemente.
- **Playlists remotas para baixar:** ⬇ cria (ou atualiza) uma cópia local vinculada e baixa as
  músicas, sem abrir a playlist. Músicas já baixadas tocam a partir do arquivo.
- **Sessão mais estável:** se a conexão cair, o app reconecta em segundo plano com as credenciais
  salvas.
- **Reprodução mais estável:** se um servidor da CDN do Spotify responder com erro, o próximo é
  testado (fork do librespot-java, veja abaixo).
- Os downloads são salvos em Ogg Vorbis com tags em `Music/directo-zfy` e marcados com um ✓.

## Recursos

- Biblioteca local e USB (MediaStore e pastas SAF)
- Navegação feita para o D-pad do controle; toque também funciona
- Fila, histórico, favoritos, playlists e timer
- Capa em tela inteira e capa dinâmica com fotos do artista (Wikimedia Commons)
- Interface em português, inglês e espanhol; tamanho da interface ajustável
- Integração online opcional em Configurações › Avançado (desativada por padrão):
  - login pelo celular com um código QR, ou pelo Spotify Connect no mesmo Wi-Fi;
    sem digitar na TV
  - credenciais criptografadas com o Android Keystore
  - busca, biblioteca remota, reprodução e downloads com gerenciador de downloads
- Avisos de nova versão dentro do app, verificados com `SHA256SUMS`

## Requisitos

- **Android TV:** 7.0 (API 24) ou superior; ARMv7 ou ARM64 (aparelho de referência: Sony BRAVIA VU3, Android 11, 2 GB de RAM)
- **Desktop:** macOS (Apple Silicon / arm64), Windows (x64) ou Linux (x64, Debian/Ubuntu); Java e FFmpeg já vêm incluídos no instalador
- **Integração online opcional:** uma conta Spotify Premium antiga (veja o aviso acima)

## Instalação e atualizações

### Android TV

Baixe o `.apk` em [Releases](https://github.com/orymizak/directo-zfy/releases) e confira com o
`SHA256SUMS`. No Android TV, permita instalar apps de fontes desconhecidas para o gerenciador de
arquivos ou navegador que você usa. A partir daí o app avisa quando sai uma versão nova e a instala
em Configurações › Geral › *Procurar atualizações agora*.

### Desktop (macOS, Windows, Linux)

Baixe o instalador do seu sistema em [Releases](https://github.com/orymizak/directo-zfy/releases) e
confira com `SHA256SUMS-desktop.txt`:

- **macOS (Apple Silicon):** `Directo-Zfy-*-macos-arm64.dmg`
- **Windows (x64):** `Directo-Zfy-*-windows-x64.msi`
- **Linux (x64):** `Directo-Zfy-*-linux-x64.deb`

> [!NOTE]
> **Instaladores desktop sem assinatura de código:**
> - **macOS (Gatekeeper):** na primeira vez, clique com o botão direito → *Abrir* (ou rode `xattr -cr "/Applications/Directo Zfy.app"`).
> - **Windows (SmartScreen):** clique em *Mais informações* → *Executar assim mesmo*.

## Compilar

JDK 17 (e Android SDK `compileSdk 34` para `:app`). O projeto tem três módulos:

- `core`: Java puro (sem Android). Contratos online, camada Spotify/librespot, cliente HTTP, armazenamento e tags.
- `app`: o app de Android TV.
- `desktop`: o app desktop em JavaFX (macOS, Windows, Linux).

```bash
./gradlew assembleDebug              # APK debug de Android TV
./gradlew assembleRelease            # APK release de Android TV (R8; assine antes de instalar)
./gradlew :desktop:run               # Executar o app desktop a partir do código-fonte
./gradlew :desktop:jpackageInstaller # Instalador nativo para o SO atual (.dmg / .msi / .deb)
```

- Os textos da interface vêm de `scripts/i18n/strings.py`: edite-o e rode
  `python3 scripts/i18n/strings.py`. Não edite `res/values*/strings.xml` à mão.
- O librespot-java vem do fork [`orymizak/librespot-java`](https://github.com/orymizak/librespot-java)
  pelo JitPack, fixado em um hash de commit completo. Com `librespotLocal=true` em `gradle.properties`
  (ou `-PlibrespotLocal=true`) é usado um clone em `./librespot-java/`, instalado com
  `mvn -q -pl lib -am -DskipTests install`.

### Publicar uma versão

1. Aumente `versionName` e `versionCode` em `app/build.gradle`.
2. Assine o APK de release, sempre com a mesma chave.
3. Crie o release com a tag `vX.Y` (ou `vX.Y.Z`) e anexe o `.apk` e seu `SHA256SUMS`
   (`shasum -a 256 *.apk > SHA256SUMS`).
4. Ao enviar a tag `v*`, o GitHub Actions (`.github/workflows/desktop-release.yml`) compila e anexa
   automaticamente os instaladores `.dmg`, `.msi`, `.deb` e `SHA256SUMS-desktop.txt`.

## O fork do librespot-java

O [librespot-java](https://github.com/librespot-org/librespot-java) original não é mais mantido.
O Directo Zfy o mantém vivo em [orymizak/librespot-java](https://github.com/orymizak/librespot-java)
(branch `dev`), portando correções do [librespot](https://github.com/librespot-org/librespot) (Rust).
Até agora:

- tokens de acesso pelo Login5 em vez do endpoint keymaster do Mercury, já desativado
- hosts do spclient obtidos do apresolve, e busca pelo Mercury removida (desativada pelo Spotify)
- `ApiClient` aceita URLs `https://` absolutas, assim outros serviços do Spotify reutilizam os tokens
- fallback de CDN: se uma URL da CDN responder com erro, a próxima é testada (port do
  [librespot#1722](https://github.com/librespot-org/librespot/pull/1722))

Detalhes no `CHANGELOG.md` do fork.

## Em breve

- Cache da biblioteca remota, para coleções grandes carregarem mais rápido.

## Créditos e licença

O Directo Zfy é publicado sob a [GPL-3.0](LICENSE). Os componentes e suas licenças estão em
[`LICENCIAS.md`](LICENCIAS.md); em particular:

- [Zotify](https://github.com/Googolplexed0/zotify): Zotify Contributors, licença zlib
- [librespot-java](https://github.com/librespot-org/librespot-java): librespot-org, Apache-2.0
  (fork mantido em [orymizak/librespot-java](https://github.com/orymizak/librespot-java))
- [librespot](https://github.com/librespot-org/librespot): librespot-org, MIT (referência do fork)

## Aviso

O Directo Zfy não é afiliado ao Spotify nem endossado por ele. O
[aviso do Zotify](https://github.com/Googolplexed0/zotify#disclaimer) se aplica aos termos de uso
da integração.
