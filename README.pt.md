<p align="center">
  <img src="docs/logo-readme.png" alt="Directo Zfy" width="400">
</p>

<p align="center">
  <b>Player de música para Android TV, com biblioteca local/USB e integração com o Zotify.</b><br>
  Android 7.0+ (API 24) · ARMv7 / ARM64 · Feito para o D-pad
</p>

<p align="center">
  <a href="README.md">English</a> · <a href="README.es.md">Español</a> · <b>Português</b>
</p>

---

> [!WARNING]
> **A integração online exige uma conta Spotify Premium antiga.**
> A busca funciona com qualquer conta, mas reproduzir e baixar só funcionam com contas para as quais
> o Spotify ainda entrega as chaves de áudio por esta via. Contas gratuitas nunca as recebem, e muitas
> contas recentes também não, mesmo com Premium. Veja
> [librespot-org/librespot#1649](https://github.com/librespot-org/librespot/issues/1649) ("Audio key error").
> Ao entrar, o app verifica sua conta e mostra o resultado em Configurações › Avançado.
> A biblioteca local funciona sem nenhuma conta.

## Visão geral

Directo Zfy é uma interface para TV: reproduz sua música local com o controle remoto e, para quem
ativar, integra o motor do [Zotify](https://github.com/Googolplexed0/zotify) por meio do
[librespot-java](https://github.com/orymizak/librespot-java).

## Recursos

- Biblioteca local e USB (MediaStore e pastas SAF)
- Navegação pensada para o D-pad do controle, também por toque
- Fila, histórico, favoritos, playlists e timer de desligamento
- Capa em tela cheia e capa dinâmica
- Interface em português, inglês e espanhol; tamanho da interface ajustável
- Integração com o Zotify, em Configurações › Avançado (desativada por padrão)
- Avisos de novas versões no próprio app

## Requisitos

- Android TV 7.0 (API 24) ou superior; ARMv7 ou ARM64
- Dispositivo de referência: Sony BRAVIA VU3 (Android 11)
- Para a integração (opcional): uma conta Spotify Premium antiga (veja o aviso acima)

## Instalação e atualização

Baixe o `.apk` em [Releases](https://github.com/orymizak/directo-zfy/releases) e confira o
`SHA256SUMS`. No Android TV, permita instalar de fontes desconhecidas para o gerenciador de arquivos
ou navegador que você usar. Depois disso, o app avisa quando houver uma versão nova e a instala em
Configurações › Geral › *Procurar atualizações agora*.

## Compilação

JDK 17 e Android SDK (compileSdk 34).

```bash
./gradlew assembleDebug
./gradlew assembleRelease   # R8; assine antes de instalar
```

- Os textos da interface vêm de `scripts/i18n/strings.py`: edite-o e execute
  `python3 scripts/i18n/strings.py`. Não edite `res/values*/strings.xml` à mão.
- O librespot-java vem do fork [`orymizak/librespot-java`](https://github.com/orymizak/librespot-java)
  via JitPack. Com `librespotLocal=true` em `gradle.properties`, usa-se um clone em `./librespot-java/`,
  instalado com `mvn -q -pl lib -am -DskipTests install`.

### Publicar uma versão

1. Aumente `versionName` e `versionCode` em `app/build.gradle`.
2. Assine o APK de release, sempre com a mesma chave.
3. Crie o release com a tag `vX.Y.Z` e anexe o `.apk` e o `SHA256SUMS`
   (`shasum -a 256 *.apk > SHA256SUMS`).

## Créditos e licença

Directo Zfy é distribuído sob a [GPL-3.0](LICENSE). Componentes e licenças estão em
[`LICENCIAS.md`](LICENCIAS.md); em particular:

- [Zotify](https://github.com/Googolplexed0/zotify): Zotify Contributors, licença zlib
- [librespot-java](https://github.com/librespot-org/librespot-java): librespot-org, Apache-2.0
  (fork mantido em [orymizak/librespot-java](https://github.com/orymizak/librespot-java))

## Aviso legal

Directo Zfy não é afiliado ao Spotify nem endossado por ele. Para os termos de uso da integração,
aplica-se o [aviso legal do Zotify](https://github.com/Googolplexed0/zotify#disclaimer).
