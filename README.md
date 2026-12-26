![VideoDownloader](documentacao/imagens/capa.png)

# VideoDownloader

Aplicativo Android que guarda vídeos em MP4 e músicas em MP3 no celular, com nome certo, capa e fila que continua sozinha.

| | |
| :-- | :-- |
| Aparelho | Android 7 ou mais novo |
| Fontes | YouTube, YouTube Music, Spotify e Instagram |
| Propaganda | Nenhuma |
| Feito com | Kotlin, Jetpack Compose e yt-dlp |
| Licença | [GPL-3.0](LICENSE) |

### [Baixar o aplicativo](https://github.com/caducosilva/VideoDownloader/releases/latest)

Use só com conteúdo que você tem permissão para baixar.

<p>
  <img src="documentacao/imagens/tela-1.png" width="250" alt="Tela inicial">
  <img src="documentacao/imagens/tela-2.png" width="250" alt="Contas e fila">
</p>

## Usar

1. Copie o link e abra o app. O link já aparece preenchido.
2. Toque em **Música** ou **Vídeo**.
3. Em playlist, escolha **todos**, **alguns** ou **nenhum**.

**Sem abrir o app:** no YouTube, toque em **Compartilhar** e em **Download rápido**. Dá para mandar vários seguidos.

| Tipo | Onde fica |
| :-- | :-- |
| Música | `Download/VideoDownloader/mp3/` |
| Vídeo | `Download/VideoDownloader/mp4/` |
| Foto do Instagram | `Download/VideoDownloader/fotos/` |

## O que ele faz sozinho

- Escolhe a melhor resolução e, quando existe, a faixa de áudio original.
- Grava a capa, o artista e o álbum dentro do MP3 (até 320 kbps).
- Pula a música que já foi baixada por esta versão e ainda está no celular.
- Continua a fila depois de queda de internet, falha ou reinício do celular.
- Atualiza o yt-dlp antes de baixar e baixa a versão nova do próprio app. O Android sempre pede a sua confirmação para instalar.

## Como funciona

```text
 link copiado ou compartilhado
            |
            v
      fila guardada  <------- volta sozinha se a internet cair
            |
            v
 servidor de casa conectado? ---- sim ---> ele baixa e organiza
            |
           não
            |
            v
   o celular baixa com o yt-dlp
            |
            v
 MP3 com capa ou MP4 na pasta Download
```

## Contas

| Conta | Para quê | Observação |
| :-- | :-- | :-- |
| Google | Playlists privadas e curtidas | A senha é digitada na página do Google. O app guarda só a sessão |
| Instagram | Fotos, carrosséis, Reels e Stories | Experimental. O Instagram pode limitar a lista |
| Spotify | Faixas, álbuns e playlists | O app procura a mesma gravação no YouTube e pode achar outra versão |

<details>
<summary>Configurar o Spotify</summary>

1. No [Spotify for Developers](https://developer.spotify.com/dashboard), cadastre um aplicativo Web API com o retorno `http://127.0.0.1:43821/callback`.
2. No app, abra **Contas**, toque em **Entrar no Spotify** e informe o **Client ID**. O segredo do aplicativo não é usado.
3. Autorize no navegador e volte ao app.

A sessão fica só na memória e precisa ser refeita quando expira. Sem login, a página pública pode trazer apenas parte da lista.
</details>

## Servidor de casa

Quem usa o KA Família abre **Músicas** nele e toca em **Conectar baixador**. Não há endereço nem senha para digitar. Com o servidor fora do ar, o celular baixa, guarda e envia depois. A cópia do celular só é apagada quando o servidor confirma o tamanho e o SHA-256.

## Compilar

Precisa do JDK 21 e do Android SDK (API 37).

```bash
git clone https://github.com/caducosilva/VideoDownloader.git
cd VideoDownloader
./gradlew -PnoSplits :app:testDebugUnitTest :app:assembleRelease
```

O APK sai em `app/build/outputs/apk/release/`. A chave de assinatura não faz parte do repositório.

## Problemas

| Aconteceu | Faça |
| :-- | :-- |
| A fila para com a tela apagada | Toque em **Permitir baixar com o app fechado** |
| Celular Xiaomi, Redmi ou POCO | Ative também o **início automático** quando o app pedir |
| Uma música do Spotify veio diferente | Baixe pelo link do YouTube |

## Privacidade

Não há rastreamento. A sessão das contas e o índice das músicas ficam no celular. O Spotify recebe a consulta da biblioteca, e o YouTube recebe a busca com título e artista.

## Apoie

Se ajudou, um Pix é bem-vindo: `f74458dc-2a36-49bd-9250-1cef4365ebb8`

Feito por [Carlos Eduardo](https://github.com/caducosilva), sob licença [GPL-3.0](LICENSE).
