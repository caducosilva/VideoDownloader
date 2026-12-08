# VideoDownloader

Aplicativo Android nativo para baixar vídeos em alta resolução e áudios MP3 do YouTube, YouTube Music e Spotify, com playlists completas, metadados ID3 e capas embutidas.

Acompanha um **protótipo funcional para PC** (`prototype/`) com a mesma interface, ligado no yt-dlp real, para testar tudo no computador antes de gerar o APK.

---

## O problema

1. **O que é:** aplicativo Android em Kotlin e Jetpack Compose (Material 3) especializado em baixar mídias do YouTube, YouTube Music e Spotify.
2. **Qual necessidade ataca:** baixar faixas de áudio e vídeos em alta qualidade sem anúncios, limites diários ou conversões que degradam o som.
3. **Por que existe:** ferramentas na web e aplicativos comerciais limitam a velocidade, inserem propaganda intrusiva ou entregam áudio com bitrate baixo.
4. **Qual o objetivo:** salvar músicas com nome original (`Artista - Titulo.mp3`), capa embutida e vídeos MP4 limpos direto em `Download/VideoDownloader/`.

---

## Recursos

### Áudio (MP3)
- Conversão em alta fidelidade, até 320 kbps
- Capa do álbum e metadados (artista, título, álbum, ano) embutidos automaticamente
- Preservação do nome original da faixa

### Vídeo (MP4)
- **Teto fixo de 1080p e 30 fps**, sempre na melhor qualidade dentro desse limite
- Prioriza **H.264 + AAC** para abrir em qualquer player Android; sem isso o YouTube entrega AV1/Opus, que muito aparelho não reproduz
- Quando a resolução escolhida só existe em 60 fps, o ffmpeg converte para 30 fps mantendo a resolução

### Playlists
- Identifica todos os vídeos da lista e pergunta: **todos**, **alguns** ou **nenhum**
- Tela de seleção com miniatura, título e canal reais de cada item
- Suporta playlists privadas quando você está logado

### Lista de espera
- Botão no topo direito, com contador
- Botão `+` que lê o link já copiado na área de transferência
- Aceita vários links de uma vez, um por linha
- Fila sequencial com progresso, velocidade e tempo restante reais

### Contas
- **Google:** login na sua conta para acessar playlists privadas, curtidas e YouTube Music. Você digita a senha na página real do Google; o app guarda apenas os cookies de sessão.
- **Spotify:** login para listar suas playlists e músicas curtidas.

### Spotify
O áudio do Spotify é protegido por DRM e não pode ser baixado de lá. O app usa o mesmo caminho do spotDL: lê do link os metadados oficiais (nome, artistas, álbum, ano e capa), procura a faixa equivalente no YouTube comparando duração e título, baixa esse áudio e grava as tags do Spotify, inclusive a capa quadrada do álbum. Funciona com link de faixa, álbum e playlist.

### Duplicados
- Se já existir arquivo com **o mesmo nome e o mesmo tamanho exato**, o download é pulado
- Se o tamanho for diferente, o arquivo novo é salvo como `nome (2)`
- Um índice por pasta evita rebaixar o que já foi baixado antes

### Pastas
Tudo cai direto na pasta do tipo de mídia escolhido, sem subpasta por playlist:
- `Download/VideoDownloader/mp3/` para áudios
- `Download/VideoDownloader/mp4/` para vídeos

### Outros
- Detecção automática de link copiado (`youtube.com`, `youtu.be`, `music.youtube.com`, `open.spotify.com`)
- Log real do yt-dlp por download
- 100% livre e open source: sem anúncios, sem rastreamento e sem coleta de dados

---

## Protótipo para PC

A pasta `prototype/` traz a mesma interface rodando no navegador, ligada no yt-dlp instalado no computador. Serve para validar telas e fluxos antes de gerar o APK, e funciona como downloader completo por si só.

```bash
cd prototype
python server.py          # ou clique duas vezes em start.bat
```

Abre em <http://127.0.0.1:8765>.

**Requisitos:** Python 3.11+, `yt-dlp` (`python -m pip install -U yt-dlp`) e `ffmpeg` no PATH.

Detalhes em [`prototype/LEIAME.md`](prototype/LEIAME.md).

---

## Compilação e instalação

### Pré-requisitos
- JDK 17 ou 21
- Android SDK (API 35, build-tools 35)

### Compilar
```bash
git clone https://github.com/caducosilva/YouTubeDownloader.git
cd YouTubeDownloader
./gradlew assembleRelease
```

O APK sai em `app/build/outputs/apk/release/`.

### Instalar por depuração sem fio
No celular: **Opções do desenvolvedor > Depuração por Wi-Fi**.

```bash
adb pair IP:PORTA_DE_PAREAMENTO      # código de 6 dígitos mostrado no celular
adb connect IP:PORTA
adb install -r app/build/outputs/apk/release/*.apk
```

---

## Como usar

1. Copie o link do vídeo, música, álbum ou playlist.
2. Abra o app: o link copiado é preenchido automaticamente.
3. Escolha **Vídeo** ou **Áudio** e toque em baixar.

Para playlists, o app pergunta se você quer todos os itens, apenas alguns (com tela de seleção) ou nenhum.

---

## Privacidade

Cookies de sessão do Google e do Spotify ficam apenas no aparelho (e, no protótipo, em arquivos locais listados no `.gitignore`). Nada é enviado para servidores de terceiros: os downloads vão direto do YouTube para o seu dispositivo.

---

## Licença

[GPL-3.0](LICENSE) - Carlos Eduardo
