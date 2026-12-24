# VideoDownloader

Aplicativo Android nativo para baixar vídeos em alta resolução e áudios MP3 do YouTube, YouTube Music e Spotify, com playlists completas, metadados ID3 e capas embutidas.

Use o app para conteúdos que você tem permissão para baixar. Os pedidos ficam salvos e continuam depois de fechar o app ou reiniciar o celular. Requer Android 7 ou mais novo.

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
- Prioriza resolução e taxa de quadros antes do codec.
- Prefere a faixa original indicada pelo YouTube e procura português brasileiro quando falta essa indicação. Os dados de idioma variam por vídeo.
- Combina áudio e vídeo sem recodificar a imagem quando possível.

### Playlists
- Identifica todos os vídeos da lista e pergunta: **todos**, **alguns** ou **nenhum**
- Tela de seleção com miniatura, título e canal reais de cada item
- Suporta playlists privadas quando você está logado

### Download rápido
- No YouTube ou em outro app, toque em **Compartilhar** e escolha **Download rápido**
- Escolha **Vídeo** ou **Música**: o link entra na fila sem abrir o app, e você pode mandar vários seguidos
- Playlists, perfis e canais abrem o app, para você escolher os itens
- Se a internet cair, o download falhar ou o celular reiniciar, o pedido continua guardado e volta a baixar sozinho

### Atualização obrigatória
- Quando sai uma versão nova, o app baixa a atualização sozinho e só volta a ser usado depois de atualizado
- O Android sempre pede a sua confirmação para instalar

### Lista de espera
- Botão no topo direito, com contador
- Botão `+` que lê o link já copiado na área de transferência
- Aceita vários links de uma vez, um por linha
- Fila sequencial com progresso, velocidade e tempo restante reais

### Contas
- **Google:** login na sua conta para acessar playlists privadas, curtidas e YouTube Music. Você digita a senha na página real do Google; o app guarda apenas os cookies de sessão.
- **Instagram** — entre em **Contas**, toque em **Concluir** e cole o link do perfil. Selecione as mídias ou use **Baixar todos**. A importação experimental inclui carrosséis, Reels e Stories ativos disponíveis à sua conta. Os serviços do Instagram podem limitar a lista ou expirar links durante a fila.

### Spotify
Links de faixa, álbum e playlist usam MP3. O Spotify fornece metadados para procurar uma gravação equivalente no YouTube. A correspondência pode falhar ou trazer outra versão.

1. No [Spotify for Developers](https://developer.spotify.com/dashboard), cadastre um aplicativo Web API com a URI de retorno exata `http://127.0.0.1:43821/callback`.
2. Em **Contas**, toque em **Entrar no Spotify**, informe o **Client ID** público e toque em **Continuar no navegador**. Guarde o segredo do aplicativo fora do celular.
3. Autorize a leitura no navegador e volte ao app. Toque em **Baixar músicas curtidas** ou cole o link de uma playlist na tela inicial.

A sessão fica em memória. Faça login novamente quando expirar. A consulta percorre as páginas liberadas pela API, que pode restringir playlists de terceiros, mesmo quando elas aparecem no aplicativo Spotify. Faixas locais, podcasts e itens indisponíveis ficam de fora. Sem login, a página pública pode trazer apenas parte da lista.

### Arquivos repetidos
- O banco SQLite privado `downloads.db` registra origem, caminho e tamanho dos MP3 concluídos nesta versão. Não há varredura retroativa. A mesma gravação com IDs de plataformas diferentes pode aparecer duas vezes.
- Nas listas, o app pula a faixa se o arquivo registrado ainda existir com o mesmo tamanho.
- Uma faixa avulsa substitui o MP3 depois da conclusão. Vídeos repetidos recebem um sufixo numérico.

### Pastas
Tudo cai direto na pasta do tipo de mídia escolhido, sem subpasta por playlist:
- `Download/VideoDownloader/mp3/` para áudios
- `Download/VideoDownloader/mp4/` para vídeos
- `Download/VideoDownloader/fotos/` para fotos do Instagram

### Outros
- Detecção automática de link copiado (`youtube.com`, `youtu.be`, `music.youtube.com`, `open.spotify.com`)
- Log real do yt-dlp por download
- 100% livre e open source: sem anúncios, sem rastreamento e sem coleta de dados

## Atualização do yt-dlp

Ao atualizar o APK, o app invalida a cópia extraída do yt-dlp e os marcadores de versão persistidos pela biblioteca. Isso evita que o atualizador considere atual um binário antigo. Se não houver uma versão registrada, a fila atualiza o yt-dlp antes de iniciar o download e só prossegue quando a atualização termina com sucesso.

**Correção e validação em 16/12/2026:** a versão 1.18.5 (versionCode 20180502) foi compilada e instalada no Galaxy S25 Ultra. O runtime foi atualizado para `2026.12.14.235905`; um download de áudio concluiu com status `done` e gerou um MP3 em `Download/VideoDownloader/mp3/` (14.981.297 bytes). O aviso de versão antiga não apareceu nos logs dessa execução.

## Envio automático ao servidor doméstico

No KA Família, abra **Músicas** e toque em **Conectar baixador**. Não há endereço nem token para digitar, e o APK não traz credenciais embutidas.

- **Servidor no ar:** ele mesmo baixa. Música vai para Músicas e vídeo para Videoclipes.
- **Servidor fora do ar, ou site que ele não atende:** o celular baixa, guarda na fila e envia quando o servidor responder. A cópia do celular só é apagada depois que o servidor confirma tamanho e SHA-256.
- **Sem internet:** o pedido fica salvo e começa sozinho quando a rede voltar.

O Android pode adiar o trabalho em segundo plano. Toque em **Permitir baixar com o app fechado** na tela inicial. Em aparelhos Xiaomi, Redmi e POCO, ative também o **início automático** quando o app pedir.

---

## Compilação e instalação

### Pré-requisitos
- JDK 21
- Android SDK (API 37, Build-Tools 37)

### Compilar
```bash
git clone https://github.com/caducosilva/VideoDownloader.git
cd VideoDownloader
./gradlew -PnoSplits :app:testDebugUnitTest :app:assembleRelease
```

O APK arm64-v8a sai em `app/build/outputs/apk/release/`.

Para publicar a versão 1.19.1 no Windows, use um clone limpo de main no PC com a chave original, JDK 21, Android SDK e GitHub CLI autenticado. O comando abaixo testa, compila, verifica o certificado da versão 1.18.2, instala via USB e publica a release. Omita `-Instalar` para dispensar a conexão USB ou `-Publicar` para testar sem publicar. Nunca envie a chave privada ao repositório.

```powershell
.\scripts\publicar-android.ps1 -Instalar -Publicar
```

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
3. Toque em **Música** ou **Vídeo**.

Para playlists, o app pergunta se você quer todos os itens, apenas alguns (com tela de seleção) ou nenhum.

---

## Privacidade

O app armazena cookies de login e o índice de MP3 no Android. O Spotify recebe consultas de biblioteca e o YouTube recebe buscas com os títulos e artistas. A sessão do Spotify termina ao desconectar ou encerrar o processo.

---

## Licença

[GPL-3.0](LICENSE) - Carlos Eduardo
