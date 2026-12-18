- Abra **Contas** na tela inicial. O login do Spotify está no topo. Para curtidas e playlists privadas, informe o Client ID público de um aplicativo Web API com a URI de retorno `http://127.0.0.1:43821/callback`. O Deezer pode abrir uma sessão no navegador do app. Os links do Deezer continuam usando metadados públicos para localizar a música.
- Ao abrir uma playlist em MP3, a tela indica as faixas encontradas no histórico local e envia as pendentes para a fila. Vídeos continuam podendo ser baixados novamente.
- O app escolhe automaticamente o formato e a melhor qualidade disponível, sem limite de velocidade no Wi-Fi ou nos dados móveis. O SponsorBlock remove patrocínios, autopromoções e introduções identificados no YouTube.
- A busca por músicas do Spotify usa YouTube e YouTube Music. Ela prefere resultados oficiais compatíveis com título, artista e duração e tenta outras opções se o primeiro download falhar.
- Inclui yt-dlp 2026.12.12 e destaca a mensagem de erro que explica a falha.

Atualização para Android arm64-v8a. Instale sobre a versão estável anterior.
