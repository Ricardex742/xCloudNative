<div align="center">
  <img src="app/src/main/res/drawable-nodpi/brand_logo.png" width="112" alt="Logo xCLOUD" />
  <h1>xCLOUD</h1>
  <p>Jogue pelo Xbox Cloud Gaming ou pelo Remote Play do seu console no celular, no tablet ou na TV.</p>
  <p><a href="https://github.com/Ricardex742/xCloudNative/releases/latest"><strong>Baixar versão estável</strong></a> · <a href="https://github.com/Ricardex742/xCloudNative/releases">Todas as versões</a> · <a href="#galeria">Galeria</a></p>
</div>

![Menu inicial do xCLOUD com a aba Voltar a jogar](docs/screenshots/home-return-to-play.jpg)

## Comece a jogar

1. Instale o APK em um dispositivo com **Android 7 ou superior**, incluindo Android TV e Google TV.
2. Entre pela página oficial da Microsoft no aparelho ou use o QR Code da TV.
3. Escolha um jogo na biblioteca do **xCloud** ou selecione seu console com o **Remote Play** habilitado. A disponibilidade depende da conta, da região, da licença e do serviço.

## Durante a partida

| O que você quer fazer | Onde encontrar |
| --- | --- |
| Ajustar a transmissão | Em **Vídeo** e **Rede**, escolha resolução, bitrate e modo de vídeo. O menu da partida permite pedir outra resolução. O serviço determina o vídeo recebido. |
| Personalizar a imagem | Em **Imagem e tela**, compare o original com o tratamento, ajuste a nitidez e salve padrões separados para xCloud e Remote Play. No xCloud, também dá para salvar por jogo. |
| Ajustar os comandos | Configure gatilhos digitais ou analógicos, remapeamento, giroscópio, mouse e teclado. Edite e compartilhe layouts de toque. Jogos compatíveis aceitam até quatro controles locais. |
| Conversar e gravar | Controle o microfone e o volume. Em aparelhos compatíveis, tire capturas, grave a partida ou use o miniplayer. |
| Investigar um atraso | Clique em **L3 + R3** juntos e exporte o diagnóstico após a partida. O jogo também recebe os cliques. Troque a combinação ou desative o **Marcador de atraso** se houver conflito. |

## TV, celular e console

- **Na TV**, abra jogos recentes pela tela inicial em aparelhos compatíveis. Use o celular como controle na mesma rede local.
- **No Remote Play**, salve resolução, bitrate e microfone por console. Também é possível ligar o Xbox e abrir jogos instalados quando o console aceita comandos remotos.
- **Em outros aparelhos**, importe favoritos, imagem, transmissão e controles pelo backup seletivo. O app oferece temas personalizáveis, presença dos amigos e 15 opções de idioma.

## Imagem e fluidez

Use o **Renderizador Nativo** para combinar filtros e geração de quadros. Comece com **Imagem original** ou **Perfil leve**. O **AMD FSR** amplia a imagem e realça detalhes. Em resolução nativa, atua na nitidez.

- **HDR10+ simulado** adapta o contraste à cena. **Dolby Vision Bright** abre as sombras em ambientes claros e **Dolby Vision Dark** mantém pretos mais profundos. Os três simulam o efeito em SDR, sem saída HDR nativa.
- **Laboratório automático** protege textos e elementos do jogo e adapta o tratamento de compressão e detalhes à capacidade do aparelho nos perfis compatíveis.
- **Geração de quadros** oferece 30 → 60 FPS no modo automático ou personalizado. Deixe os FPS de exibição em Automático e mantenha as proteções de desempenho e temperatura ligadas. A interpolação pode acrescentar atraso. A fluidez depende do vídeo, do aparelho e da tela.

### Como interpretar os avisos

| Indicação | Recursos |
| --- | --- |
| **Em avaliação** | 30 → 45 FPS, estabilidade temporal, superamostragem, saída FSR em 4K, Remote Play em 1440p, microfone, áudio de baixa latência, toque nativo Xbox e USB direto. A compatibilidade varia conforme o aparelho e a sessão. |
| **Experimental** | 60 → 90 ou 120 FPS, reconstrução neural, Saída direta, MediaCodec assíncrono, captura USB exclusiva, Xbox Nano, preferência IPv6 e bypass de região. Podem ocorrer falhas ou engasgos. |
| **Suporte futuro** | H.264 High, H.265/HEVC, VP9 e AV1 são preferências reservadas. Atualmente o xCloud só negocia H.264 padrão e H.264 Main. |

A **Saída direta** envia o vídeo ao Android sem filtros nem geração de quadros. Se o menu ficar invisível na TV, abra-o, segure **Y** por um segundo e solte para exportar o diagnóstico. Esse atalho está em avaliação. Para voltar aos filtros, selecione **Vídeo › Renderizadores › Renderizador Nativo**.

## Galeria

Abra uma seção para ver as telas. Algumas capturas mostram interfaces anteriores. Os diagnósticos usam dados de demonstração e o QR Code é ilustrativo.

<details>
<summary><strong>Acesso, biblioteca e amigos</strong> (10)</summary>

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/transition-startup.png" alt="Abertura" /><br />Abertura</td>
    <td width="50%"><img src="docs/screenshots/settings-tabs.png" alt="Configurações" /><br />Configurações</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/login.png" alt="Conta Microsoft" /><br />Conta Microsoft</td>
    <td width="50%"><img src="docs/screenshots/qr-login.png" alt="Login por QR Code" /><br />Login por QR Code</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/catalog-all-games.jpg" alt="Biblioteca" /><br />Biblioteca</td>
    <td width="50%"><img src="docs/screenshots/search.png" alt="Pesquisa" /><br />Pesquisa</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/game-details.png" alt="Ficha do jogo" /><br />Ficha do jogo</td>
    <td width="50%"><img src="docs/screenshots/title-controls.png" alt="Controles neste jogo" /><br />Controles neste jogo</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/friends.png" alt="Amigos" /><br />Amigos</td>
    <td width="50%"><img src="docs/screenshots/friend-game.png" alt="Jogo do amigo" /><br />Jogo do amigo</td>
  </tr>
</table>

</details>

<details>
<summary><strong>Temas e idiomas</strong> (30)</summary>

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-cyber-blue.jpg" alt="Azul Cibernético" /><br />Azul Cibernético</td>
    <td width="50%"><img src="docs/screenshots/theme-volcanic-red.jpg" alt="Vermelho Vulcânico" /><br />Vermelho Vulcânico</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-prestige-gold.jpg" alt="Dourado Prestígio" /><br />Dourado Prestígio</td>
    <td width="50%"><img src="docs/screenshots/theme-industrial-orange.jpg" alt="Laranja Industrial" /><br />Laranja Industrial</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-galaxy-purple.jpg" alt="Roxo Galáxia" /><br />Roxo Galáxia</td>
    <td width="50%"><img src="docs/screenshots/theme-platinum-silver.jpg" alt="Prata Platina" /><br />Prata Platina</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-xbox-360.png" alt="Xbox 360 — Blades (2005)" /><br />Xbox 360 — Blades (2005)</td>
    <td width="50%"><img src="docs/screenshots/theme-xbox-one.png" alt="Xbox One" /><br />Xbox One</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-xbox-series.png" alt="Xbox Series X|S" /><br />Xbox Series X|S</td>
    <td width="50%"><img src="docs/screenshots/theme-xbox-original.png" alt="Xbox Original" /><br />Xbox Original</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-xbox-360-nxe.png" alt="Xbox 360 — NXE (2008)" /><br />Xbox 360 — NXE (2008)</td>
    <td width="50%"><img src="docs/screenshots/theme-xbox-360-metro.png" alt="Xbox 360 — Metro (2011)" /><br />Xbox 360 — Metro (2011)</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-ps4.png" alt="PlayStation 4" /><br />PlayStation 4</td>
    <td width="50%"><img src="docs/screenshots/theme-ps5.png" alt="PlayStation 5" /><br />PlayStation 5</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-xbox-360-search.png" alt="Pesquisa — Xbox 360 — Blades" /><br />Pesquisa — Xbox 360 — Blades</td>
    <td width="50%"><img src="docs/screenshots/theme-xbox-360-settings.png" alt="Configurações — Xbox 360 — Blades" /><br />Configurações — Xbox 360 — Blades</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-xbox-360-nxe-search.png" alt="Pesquisa — Xbox 360 — NXE" /><br />Pesquisa — Xbox 360 — NXE</td>
    <td width="50%"><img src="docs/screenshots/theme-xbox-360-nxe-settings.png" alt="Configurações — Xbox 360 — NXE" /><br />Configurações — Xbox 360 — NXE</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-xbox-360-metro-search.png" alt="Pesquisa — Xbox 360 — Metro" /><br />Pesquisa — Xbox 360 — Metro</td>
    <td width="50%"><img src="docs/screenshots/theme-xbox-360-metro-settings.png" alt="Configurações — Xbox 360 — Metro" /><br />Configurações — Xbox 360 — Metro</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-xbox-one-search.png" alt="Pesquisa — Xbox One" /><br />Pesquisa — Xbox One</td>
    <td width="50%"><img src="docs/screenshots/theme-xbox-one-settings.png" alt="Configurações — Xbox One" /><br />Configurações — Xbox One</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-xbox-series-search.png" alt="Pesquisa — Xbox Series X|S" /><br />Pesquisa — Xbox Series X|S</td>
    <td width="50%"><img src="docs/screenshots/theme-xbox-series-settings.png" alt="Configurações — Xbox Series X|S" /><br />Configurações — Xbox Series X|S</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-xbox-original-search.png" alt="Pesquisa — Xbox Original" /><br />Pesquisa — Xbox Original</td>
    <td width="50%"><img src="docs/screenshots/theme-xbox-original-settings.png" alt="Configurações — Xbox Original" /><br />Configurações — Xbox Original</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-ps4-settings.png" alt="Configurações — PlayStation 4" /><br />Configurações — PlayStation 4</td>
    <td width="50%"><img src="docs/screenshots/theme-ps5-settings.png" alt="Configurações — PlayStation 5" /><br />Configurações — PlayStation 5</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/language-english.png" alt="Inglês" /><br />Inglês</td>
    <td width="50%"><img src="docs/screenshots/language-japanese.png" alt="Japonês" /><br />Japonês</td>
  </tr>
</table>

</details>

<details>
<summary><strong>Transmissão, fila e imagem</strong> (18)</summary>

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/gameplay-notifications.png" alt="Painel Ocultar notificações durante o jogo, com controle de ativação e autorização do Não Perturbe" /><br />Painel Ocultar notificações durante o jogo, com controle de ativação e autorização do Não Perturbe</td>
    <td width="50%"><img src="docs/screenshots/queue-hades-ii.jpg" alt="Fila" /><br />Fila</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/video-settings.png" alt="Vídeo e transmissão" /><br />Vídeo e transmissão</td>
    <td width="50%"><img src="docs/screenshots/stream-resolution.png" alt="Resolução" /><br />Resolução</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/video-modes.png" alt="Modo de vídeo" /><br />Modo de vídeo</td>
    <td width="50%"><img src="docs/screenshots/game-menu.png" alt="Menu da partida" /><br />Menu da partida</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/queue-xbox-360.png" alt="Fila — Xbox 360 — Blades" /><br />Fila — Xbox 360 — Blades</td>
    <td width="50%"><img src="docs/screenshots/queue-xbox-one.png" alt="Fila — Xbox One" /><br />Fila — Xbox One</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/queue-xbox-series.png" alt="Fila — Xbox Series X|S" /><br />Fila — Xbox Series X|S</td>
    <td width="50%"><img src="docs/screenshots/queue-xbox-original.png" alt="Fila — Xbox Original" /><br />Fila — Xbox Original</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/queue-xbox-360-nxe.png" alt="Fila — Xbox 360 NXE" /><br />Fila — Xbox 360 NXE</td>
    <td width="50%"><img src="docs/screenshots/queue-xbox-360-metro.png" alt="Fila — Xbox 360 Metro" /><br />Fila — Xbox 360 Metro</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/image-settings.png" alt="Imagem" /><br />Imagem</td>
    <td width="50%"><img src="docs/screenshots/image.png" alt="Ajustes básicos" /><br />Ajustes básicos</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/fsr-settings.png" alt="AMD FSR" /><br />AMD FSR</td>
    <td width="50%"><img src="docs/screenshots/fsr-output.png" alt="Saída do FSR" /><br />Saída do FSR</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/image-adjustments.png" alt="Ajustes da imagem" /><br />Ajustes da imagem</td>
    <td width="50%"><img src="docs/screenshots/aspect-ratio.png" alt="Proporção" /><br />Proporção</td>
  </tr>
</table>

</details>

<details>
<summary><strong>Controles físicos, toque e HUDs</strong> (21)</summary>

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/controls.png" alt="Controles" /><br />Controles</td>
    <td width="50%"><img src="docs/screenshots/physical-controls.png" alt="Controle físico" /><br />Controle físico</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/mouse-keyboard.png" alt="Mouse e teclado" /><br />Mouse e teclado</td>
    <td width="50%"><img src="docs/screenshots/gyro-settings.png" alt="Giroscópio" /><br />Giroscópio</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/rumble-settings.png" alt="Vibração" /><br />Vibração</td>
    <td width="50%"><img src="docs/screenshots/native-touch-gyro.png" alt="Giroscópio com toque nativo" /><br />Giroscópio com toque nativo</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/xbox-guide-touch.png" alt="Guia Xbox" /><br />Guia Xbox</td>
    <td width="50%"><img src="docs/screenshots/nano-cloud-connect.png" alt="Xbox Nano" /><br />Xbox Nano</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/native-touch-fortnite.jpg" alt="Fortnite no celular com toque nativo Xbox" /><br />Fortnite no celular com toque nativo Xbox</td>
    <td width="50%"><img src="docs/screenshots/hud-call-of-duty-gameplay.jpg" alt="Call of Duty" /><br />Call of Duty</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/hud-forza-gameplay.jpg" alt="Corrida" /><br />Corrida</td>
    <td width="50%"><img src="docs/screenshots/hud-battlefield-6-gameplay.jpg" alt="Battlefield 6" /><br />Battlefield 6</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/hud-ea-fc-attack-gameplay.jpg" alt="Futebol em ataque" /><br />Futebol em ataque</td>
    <td width="50%"><img src="docs/screenshots/hud-ea-fc-defense-gameplay.jpg" alt="Futebol em defesa" /><br />Futebol em defesa</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/hud-hades-gameplay.jpg" alt="Hades II" /><br />Hades II</td>
    <td width="50%"><img src="docs/screenshots/hud-editor.png" alt="Editor" /><br />Editor</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/hud-settings.png" alt="Ajustes do HUD" /><br />Ajustes do HUD</td>
    <td width="50%"><img src="docs/screenshots/touch-modes.png" alt="Modo de toque" /><br />Modo de toque</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/quick-controls.png" alt="Controles rápidos" /><br />Controles rápidos</td>
    <td width="50%"><img src="docs/screenshots/hud-cod-options.png" alt="CoD" /><br />CoD</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/hud-football-scheme.png" alt="Esquema de futebol" /><br />Esquema de futebol</td>
  </tr>
</table>

</details>

<details>
<summary><strong>Áudio, rede e preferências</strong> (12)</summary>

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/audio-settings.png" alt="Áudio e microfone" /><br />Áudio e microfone</td>
    <td width="50%"><img src="docs/screenshots/microphone-settings.png" alt="Microfone opcional" /><br />Microfone opcional</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/audio-gain.png" alt="Ganho de áudio" /><br />Ganho de áudio</td>
    <td width="50%"><img src="docs/screenshots/transmission-profile.png" alt="Perfil da transmissão" /><br />Perfil da transmissão</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/network-analysis.png" alt="Teste de rede" /><br />Teste de rede</td>
    <td width="50%"><img src="docs/screenshots/session-data.png" alt="Uso de dados" /><br />Uso de dados</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/network-settings.png" alt="Rede e sessão" /><br />Rede e sessão</td>
    <td width="50%"><img src="docs/screenshots/ip-preference.png" alt="IPv4 e IPv6" /><br />IPv4 e IPv6</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/session-options.png" alt="Opções por jogo" /><br />Opções por jogo</td>
    <td width="50%"><img src="docs/screenshots/bitrate-options.png" alt="Teto de bitrate" /><br />Teto de bitrate</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/server-region.png" alt="Região do servidor" /><br />Região do servidor</td>
    <td width="50%"><img src="docs/screenshots/session-language.png" alt="Idioma da sessão" /><br />Idioma da sessão</td>
  </tr>
</table>

</details>

<details>
<summary><strong>Diagnósticos, atalhos e compatibilidade</strong> (8)</summary>

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/session-timeline.png" alt="Linha do tempo" /><br />Linha do tempo</td>
    <td width="50%"><img src="docs/screenshots/startup-timing.png" alt="Início da partida" /><br />Início da partida</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/session-report.png" alt="Resumo pós-partida" /><br />Resumo pós-partida</td>
    <td width="50%"><img src="docs/screenshots/diagnostic-settings.png" alt="Preferências do diagnóstico" /><br />Preferências do diagnóstico</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/library-settings.png" alt="Biblioteca e conta" /><br />Biblioteca e conta</td>
    <td width="50%"><img src="docs/screenshots/shortcut-fortnite.png" alt="Entrada por atalho" /><br />Entrada por atalho</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/compatibility.png" alt="Modo de compatibilidade" /><br />Modo de compatibilidade</td>
    <td width="50%"><img src="docs/screenshots/light-codec.png" alt="Codec de vídeo" /><br />Codec de vídeo</td>
  </tr>
</table>

</details>

## Licença

Cliente independente, sem afiliação com a Microsoft ou o Xbox. O código original usa a [licença MIT](LICENSE). Consulte os [avisos de terceiros](THIRD_PARTY_NOTICES.md). Marcas, nomes e artes dos jogos pertencem aos respectivos titulares.
