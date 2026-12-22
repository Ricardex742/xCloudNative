<div align="center">
  <img src="app/src/main/res/drawable-nodpi/brand_logo.png" width="112" alt="Logo xCLOUD" />
  <h1>xCLOUD</h1>
  <p><strong>Seus jogos. Na sua tela.</strong></p>
  <p>Cliente Android independente para Xbox Cloud Gaming, com transmissão nativa e interface para Android TV, Google TV e celulares.</p>
  <p><a href="#conta-e-biblioteca">Biblioteca e amigos</a> · <a href="#aparência-e-temas">Temas</a> · <a href="#idiomas-do-aplicativo">Idiomas</a> · <a href="#transmissão-e-fila">Transmissão</a> · <a href="#imagem-e-tela">Imagem</a> · <a href="#controles-e-periféricos">Controles</a> · <a href="#touch-nativo">Touch nativo</a> · <a href="#controles-de-toque">HUDs</a><br /><a href="#áudio-e-microfone">Áudio</a> · <a href="#rede-e-preferências">Rede</a> · <a href="#estatísticas-e-diagnósticos">Diagnósticos</a> · <a href="#atalhos-na-tela-inicial">Atalhos</a> · <a href="#compatibilidade">Compatibilidade</a></p>
</div>

![Menu inicial do xCLOUD com a aba Voltar a jogar](docs/screenshots/home-return-to-play.jpg)

## Telas do aplicativo

A galeria reúne capturas dos menus nativos, da fila e de partidas. As telas de diagnóstico usam dados de demonstração. O QR Code é ilustrativo.

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/transition-startup.png" alt="Abertura — Restauração da sessão com a identidade do aplicativo." /><br /><strong>Abertura</strong> — Restauração da sessão com a identidade do aplicativo.</td>
    <td width="50%"><img src="docs/screenshots/settings-tabs.png" alt="Configurações com as abas Geral, Vídeo, Imagem, Rede, Controles e Áudio." /><br /><strong>Configurações</strong> — Abas fixas com navegação por toque e controle.</td>
  </tr>
</table>

## Conta e biblioteca

- Login direto na página oficial da Microsoft pelo próprio aparelho, com QR Code como alternativa e restauração da sessão salva. Celulares priorizam o login direto; TVs e boxes mantêm o QR Code em primeiro lugar.
- Perfil Xbox com avatar e identificação do plano. O app consulta as assinaturas da conta Xbox e exibe **Free** para contas sem Game Pass.
- **Conta e amigos › Trocar conta** permite adicionar contas Microsoft e voltar a um login salvo neste aparelho. **Comprar horas de jogo** abre a compra oficial do Xbox e oferece QR Code na TV.
- **Tempo restante de nuvem** abaixo da assinatura, com selos do plano e do saldo que acompanham cada tema, consultado no serviço Xbox: horas disponíveis, ilimitado ou indisponível quando não há confirmação. Atualiza ao entrar, retornar da partida ou usar **Conta e amigos › Atualizar tempo restante**; não é uma contagem regressiva local. Pode ser exibido nas estatísticas durante a partida; com o painel visível, a consulta se renova a cada cinco minutos. **Detalhes do tempo restante** informa o motivo de uma consulta indisponível, sem expor dados da conta.
- **Voltar a jogar** com o histórico da conta no Xbox Cloud Gaming.
- Favoritos separados por conta e salvos no aparelho.
- **Game Pass**, **Transmita seu jogo**, **Adições recentes** e **Todos os jogos**.
- Catálogos oficiais com nomes, capas e identificação das edições.
- Segure uma capa ou pressione **A** sobre ela para abrir os detalhes. A tela usa arte desfocada do jogo ao fundo e reúne editora, ano, descrição, classificação brasileira, avisos de conteúdo e capturas quando disponíveis. O rodapé reúne jogo na nuvem, opções da partida, loja, favoritos e o ícone de seta para criar um atalho. Um toque curto na capa inicia o jogo diretamente.
- **Conquistas** mostra a lista do jogo e o Gamerscore no cartão de detalhes. Selecione uma linha para expandir a descrição, o progresso e a porcentagem de jogadores que desbloquearam a conquista, quando o Xbox informa esses dados.
- **Controles neste jogo** mostra o suporte informado pelo Xbox para controle físico, toque e mouse e teclado. A tela indica se há um controle conectado e abre os ajustes de entrada.
- **Amigos jogando agora** mostra na ficha do jogo o gamertag e a foto de perfil dos amigos que o Xbox informa estarem online naquele título.
- **Melhor DNS para a sessão** fica em **Opções das partidas** e só afeta a localização do servidor de sinalização do xCloud. Testa o DNS do sistema e, se necessário, compara até cinco provedores (Cloudflare, Google, Quad9, AdGuard e OpenDNS). O app guarda a escolha por rede e servidor por até cinco minutos e resolve o nome novamente quando solicitado. Com VPN, DNS privado ativo ou rede somente IPv6, usa o DNS do Android. O ping da partida depende da rota de mídia selecionada pelo WebRTC.
- Ao iniciar uma partida na nuvem, um aviso confirma o início. Quando o Xbox informa o prazo, o aviso mostra o tempo restante e o menu da partida mantém uma contagem atualizada enquanto está aberto.
- Selos de Game Pass e Xbox Series X|S conforme a inclusão e otimização informadas pelo catálogo.
- Pesquisa por nome, tolerando diferenças de acentos, pontuação e marcas.
- Navegação **A–Z** e filtro por gênero nas galerias. **Jogar com toque** reúne os jogos que anunciam toque ou têm layout oficial identificado.
- Em **Pesquisa › Jogos**, filtro experimental por **Adquiridos**, **Não adquiridos** ou **Propriedade não confirmada**, usando as licenças da conta. O filtro se aplica ao catálogo disponível no app; acesso por assinatura não comprova propriedade. Consultas incompletas ou indisponíveis ficam sem confirmação.
- Informações detalhadas e avisos do catálogo em **Configurações › Biblioteca e conta › Informações do catálogo**.
- Navegação por controle ou toque e cache de imagens do catálogo.
- **Amigos** fica em **Geral › Conta e amigos**, no guia Series X|S e no menu da partida. Mostra avatar, presença e atividade informados pelo Xbox, com atualização manual. Quando o jogo é identificado no catálogo, **Abrir jogo na nuvem** inicia uma sessão própria.

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/login.png" alt="Conta Microsoft — Tela de entrada do aplicativo." /><br /><strong>Conta Microsoft</strong> — Tela de entrada do aplicativo.</td>
    <td width="50%"><img src="docs/screenshots/qr-login.png" alt="Login por QR Code — Autorização pelo celular." /><br /><strong>Login por QR Code</strong> — Autorização pelo celular.</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/catalog-all-games.jpg" alt="Biblioteca do xCLOUD com a aba Todos os jogos selecionada." /><br /><strong>Biblioteca</strong> — Todos os jogos, com capas, selos e categorias.</td>
    <td width="50%"><img src="docs/screenshots/search.png" alt="Pesquisa — Busca por nome usando o teclado." /><br /><strong>Pesquisa</strong> — Busca por nome usando o teclado.</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/game-details.png" alt="Ficha de jogo com capa, informações e ações do catálogo." /><br /><strong>Ficha do jogo</strong> — Detalhes, conquistas e atalhos.</td>
    <td width="50%"><img src="docs/screenshots/title-controls.png" alt="Painel Controles neste jogo com os tipos de entrada disponíveis." /><br /><strong>Controles neste jogo</strong> — Consulte o suporte a entradas antes de abrir a partida.</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/friends.png" alt="Menu de amigos com presença e atividade de demonstração." /><br /><strong>Amigos</strong> — Presença e atividade, com atualização manual.</td>
    <td width="50%"><img src="docs/screenshots/friend-game.png" alt="Detalhes de um amigo de demonstração com opção de abrir o jogo em uma sessão própria." /><br /><strong>Jogo do amigo</strong> — Acesso ao título identificado no catálogo, em sua própria sessão.</td>
  </tr>
</table>

## Aparência e temas

- O tema **xCLOUD** usa **Verde** por padrão. Em **Cores**, oferece **Azul Cibernético**, **Vermelho Vulcânico**, **Dourado Prestígio**, **Laranja Industrial**, **Roxo Galáxia** e **Prata Platina**.
- **Xbox Series X|S › Cores** oferece azul, vermelho, roxo, laranja e prata, além da cor padrão. O cartão de detalhes acompanha a paleta e o estilo do dashboard selecionado.
- Dashboards nativos opcionais, com composição e navegação próprias:
  - **Xbox 360 — Blades de 2005:** lâminas metálicas curvas, abas com títulos destacados, painel claro, pesquisa acima do perfil e lista de jogos.
  - **Xbox 360 — NXE de 2008:** navegação vertical, cartões em perspectiva, horizonte e piso reflexivo.
  - **Xbox 360 — Metro de 2011:** navegação por texto, coluna verde de atalhos e mosaico assimétrico de jogos.
  - **Xbox One:** blocos retangulares, destaque grande para o jogo selecionado, catálogo em mosaico e contorno branco de seleção.
  - **Xbox Series X|S:** arte panorâmica do jogo quando disponível, navegação por ícones vetoriais, relógio, jogo selecionado ampliado na faixa horizontal e atalhos ilustrados para a biblioteca.
  - **Xbox Original:** núcleo verde luminoso, categorias em menus e biblioteca em listas. A abre a categoria; B retorna ao menu.
  - **PlayStation 4:** fundo azul com ondas, abas de jogos recentes, Todos os jogos, Biblioteca e Favoritos, faixa de capas quadradas, barra de início e título do jogo abaixo. Inclui variante noturna, fila e painéis azuis.
  - **PlayStation 5:** arte panorâmica do jogo, seletor compacto, botão de jogar com opções, cartões de controles, imagem e tempo de nuvem, e centro de controle inferior durante a partida. Inclui variante noturna e painéis escuros.
- Os temas PlayStation usam Views, Canvas e o mesmo catálogo nativo dos Xbox. O app funciona em paisagem; os temas adaptam tamanhos e textos à área útil do celular. A apresentação acompanha pesquisa, fila, preparação, retorno ao catálogo, configurações e atalhos da partida.
- Logos das gerações Xbox, selos Game Pass/Series vetoriais e marcadores de favoritos com acabamento correspondente ao tema, mantendo a identificação informada pelo catálogo.
- Pesquisa e configurações com painéis, fontes, campos e foco próprios para cada dashboard; One, Series e Metro organizam as categorias de configuração em blocos.
- **Fundo dinâmico** opcional nos temas de console: Automático, Ativado ou Desativado. Automático respeita economia de energia, animações do sistema, pouca memória e interfaces acima de 1440p. Ativado mantém um movimento leve e reduz a frequência em aparelhos modestos ou em economia de energia. O movimento pausa durante partidas e enquanto o catálogo não está visível. No Series e PS5, a própria arte panorâmica do jogo se move quando disponível.
- **Ajuda e diagnóstico › Memória e última saída do app** mostra o uso de memória atual e o último encerramento do processo registrado pelo Android 11 ou superior.
- **Personalização do Series X|S** em Aparência e temas: galeria com seis fundos vetoriais próprios, artes panorâmicas disponíveis no catálogo, categorias, prévia e favoritos de fundos independentes dos jogos favoritos.
- **Oficiais Xbox:** artes da galeria pública do Xbox, nas versões disponibilizadas para console, com pesquisa, páginas e carregamento somente das miniaturas visíveis. A coleção participa dos favoritos e da troca automática.
- **Recriações animadas:** efeitos próprios de partículas, luz, névoa, ondas, fogo e deformação localizada sobre as artes reais. Escolha **Animar esta arte** para testar um efeito na prévia antes de aplicar. A galeria também reúne interpretações procedurais de fundos Xbox, com núcleos orgânicos, nebulosas e outros motivos. As recriações ficam identificadas; os arquivos de animação originais do console não estão incluídos.
- A arte permanece fixa nos efeitos de partículas, luz e névoa; água e deformação localizada podem alterar regiões da imagem. Apenas a prévia e o fundo visível são animados. Em aparelhos com pouca memória, Automático mantém o fundo estático; a ativação manual usa menos elementos e uma frequência reduzida. As animações pausam durante partidas.
- **Troca automática de fundos** ao abrir o aplicativo, a cada hora, diariamente ou semanalmente, usando favoritos ou uma coleção. A escolha permanece salva; a troca pausa durante a partida e é atualizada no retorno ao menu.
- **Guia lateral opcional** à esquerda ou à direita, com perfil e atalhos do aplicativo. Na partida, reúne os ajustes e diagnósticos disponíveis. O menu central continua como padrão.
- **Biblioteca completa em grade**, opcional no Series X|S, mantendo a Home em faixa horizontal. Os selos Game Pass e Series podem ser exibidos ou ocultados separadamente nesse tema.
- Escolha o layout em **Configurações › Aparência e temas › Tema do aplicativo**. Em **Cores**, você pode escolher as variantes do xCLOUD, PS4 e PS5. O app lembra a cor de cada tema.
- Aplicação imediata e escolha salva no aparelho, inclusive ao reabrir o app.
- Cores dos menus, catálogo, destaques e janelas; as artes e a imagem do jogo mantêm suas cores.

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-cyber-blue.jpg" alt="Tema Azul Cibernético, com fundo azul escuro e destaques ciano." /><br /><strong>Azul Cibernético</strong></td>
    <td width="50%"><img src="docs/screenshots/theme-volcanic-red.jpg" alt="Tema Vermelho Vulcânico, com fundo vermelho escuro e destaques vermelhos." /><br /><strong>Vermelho Vulcânico</strong></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-prestige-gold.jpg" alt="Tema Dourado Prestígio, com fundo escuro e destaques dourados." /><br /><strong>Dourado Prestígio</strong></td>
    <td width="50%"><img src="docs/screenshots/theme-industrial-orange.jpg" alt="Tema Laranja Industrial, com fundo grafite e destaques laranja." /><br /><strong>Laranja Industrial</strong></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-galaxy-purple.jpg" alt="Tema Roxo Galáxia, com fundo roxo escuro e destaques violeta." /><br /><strong>Roxo Galáxia</strong></td>
    <td width="50%"><img src="docs/screenshots/theme-platinum-silver.jpg" alt="Tema Prata Platina, com fundo cinza escuro e destaques prateados." /><br /><strong>Prata Platina</strong></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-xbox-360.png" alt="Captura real do menu Xbox 360 Blades, com lâminas laterais, perfil e lista de jogos." /><br /><strong>Xbox 360 — Blades (2005)</strong></td>
    <td width="50%"><img src="docs/screenshots/theme-xbox-one.png" alt="Captura real do menu Xbox One, com destaque do jogo selecionado e biblioteca em blocos." /><br /><strong>Xbox One</strong></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-xbox-series.png" alt="Captura real do menu Xbox Series X|S, com arte panorâmica e faixa horizontal de jogos." /><br /><strong>Xbox Series X|S</strong></td>
    <td width="50%"><img src="docs/screenshots/theme-xbox-original.png" alt="Captura real do menu Xbox Original, com biblioteca em lista, capa selecionada e núcleo verde." /><br /><strong>Xbox Original</strong></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-xbox-360-nxe.png" alt="Captura real do menu Xbox 360 NXE, com categorias verticais e jogos em perspectiva." /><br /><strong>Xbox 360 — NXE (2008)</strong></td>
    <td width="50%"><img src="docs/screenshots/theme-xbox-360-metro.png" alt="Captura real do menu Xbox 360 Metro, com mosaico de jogos e atalhos verdes." /><br /><strong>Xbox 360 — Metro (2011)</strong></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-ps4.png" alt="Home nativa PlayStation 4, com abas de catálogo, capas quadradas e título abaixo da seleção." /><br /><strong>PlayStation 4</strong></td>
    <td width="50%"><img src="docs/screenshots/theme-ps5.png" alt="Home nativa PlayStation 5, com arte panorâmica, faixa de jogos e cartões de acesso rápido." /><br /><strong>PlayStation 5</strong></td>
  </tr>
</table>

Pesquisa e configurações acompanham a identidade de cada console:

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-xbox-360-search.png" alt="Pesquisa no tema Xbox 360 — Blades." /><br /><strong>Pesquisa — Xbox 360 — Blades</strong></td>
    <td width="50%"><img src="docs/screenshots/theme-xbox-360-settings.png" alt="Configurações no tema Xbox 360 — Blades." /><br /><strong>Configurações — Xbox 360 — Blades</strong></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-xbox-360-nxe-search.png" alt="Pesquisa no tema Xbox 360 — NXE." /><br /><strong>Pesquisa — Xbox 360 — NXE</strong></td>
    <td width="50%"><img src="docs/screenshots/theme-xbox-360-nxe-settings.png" alt="Configurações no tema Xbox 360 — NXE." /><br /><strong>Configurações — Xbox 360 — NXE</strong></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-xbox-360-metro-search.png" alt="Pesquisa no tema Xbox 360 — Metro." /><br /><strong>Pesquisa — Xbox 360 — Metro</strong></td>
    <td width="50%"><img src="docs/screenshots/theme-xbox-360-metro-settings.png" alt="Configurações no tema Xbox 360 — Metro." /><br /><strong>Configurações — Xbox 360 — Metro</strong></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-xbox-one-search.png" alt="Pesquisa no tema Xbox One." /><br /><strong>Pesquisa — Xbox One</strong></td>
    <td width="50%"><img src="docs/screenshots/theme-xbox-one-settings.png" alt="Configurações no tema Xbox One." /><br /><strong>Configurações — Xbox One</strong></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-xbox-series-search.png" alt="Pesquisa no tema Xbox Series X|S." /><br /><strong>Pesquisa — Xbox Series X|S</strong></td>
    <td width="50%"><img src="docs/screenshots/theme-xbox-series-settings.png" alt="Configurações no tema Xbox Series X|S." /><br /><strong>Configurações — Xbox Series X|S</strong></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-xbox-original-search.png" alt="Pesquisa no tema Xbox Original." /><br /><strong>Pesquisa — Xbox Original</strong></td>
    <td width="50%"><img src="docs/screenshots/theme-xbox-original-settings.png" alt="Configurações no tema Xbox Original." /><br /><strong>Configurações — Xbox Original</strong></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/theme-ps4-settings.png" alt="Configurações nativas no tema PlayStation 4." /><br /><strong>Configurações — PlayStation 4</strong></td>
    <td width="50%"><img src="docs/screenshots/theme-ps5-settings.png" alt="Configurações nativas no tema PlayStation 5." /><br /><strong>Configurações — PlayStation 5</strong></td>
  </tr>
</table>

## Idiomas do aplicativo

- **Português (Brasil)** como padrão, com 15 opções de idioma e região disponíveis sem baixar pacotes.
- Troca em **Configurações › Geral › Aparência e temas › Idioma do aplicativo**, na tela de login ou no menu da partida.
- Aplicação imediata e preferência salva no aparelho, sem reiniciar o app ou desconectar a partida.
- Chinês simplificado para China continental e Singapura; chinês tradicional para Taiwan, Hong Kong e Macau.
- Nomes dos idiomas exibidos em sua forma nativa, para facilitar a volta ao idioma desejado.
- O app solicita títulos e descrições do catálogo no idioma dos menus. O conteúdo disponível depende da loja. Para mudar o idioma da partida, use **Rede › Idioma do jogo** e confira se está editando **Este jogo** ou **Padrão das partidas**.

| País ou região | Idioma |
|---|---|
| Brasil | Português |
| Estados Unidos | Inglês |
| Espanha | Espanhol |
| França | Francês |
| Alemanha | Alemão |
| Itália | Italiano |
| Japão | Japonês |
| Coreia do Sul | Coreano |
| China continental | Chinês simplificado |
| Singapura | Chinês simplificado |
| Taiwan | Chinês tradicional |
| Hong Kong | Chinês tradicional |
| Macau | Chinês tradicional |
| Rússia | Russo |
| Turquia | Turco |

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/language-english.png" alt="Tela de login do aplicativo em inglês, com acesso ao seletor de idioma." /><br /><strong>Inglês</strong> — Troca de idioma disponível antes do login.</td>
    <td width="50%"><img src="docs/screenshots/language-japanese.png" alt="Tela de login do aplicativo em japonês, mantendo o tema verde." /><br /><strong>Japonês</strong> — Menus e textos no idioma escolhido.</td>
  </tr>
</table>

## Transmissão e fila

- Reprodução nativa por WebRTC/H.264, com preferência por decodificação de hardware.
- Perfis solicitados de **720p, 1080p, 1080p HQ e 1440p (2560×1440)**.
- Pedido de qualidade enviado ao Xbox pelo canal de controle. A resolução recebida depende da assinatura, do jogo e do serviço e pode ser menor que a escolhida.
- Modos **Menor atraso**, **Adaptativo** e **Compatibilidade — TVs mais fracas**.
- Em **Configurações › Vídeo › Codec**, o xCloud atualmente só negocia **H.264 padrão** e **H.264 Main**. O app oferece Main quando o decodificador de hardware declara suporte ao perfil e à resolução solicitada a 60 FPS. Confira o perfil recebido no diagnóstico da partida.
- **H.264 leve** e **Compatibilidade** solicitam o perfil Baseline do H.264 em 720p, com até 6 Mbps no Automático. Um limite manual de bitrate pode substituir esse valor.
- **H.264 High**, **H.265 (HEVC)**, **VP9** e **AV1** estão disponíveis como preferências experimentais para o caso de a Microsoft oferecer suporte no futuro. Selecionar uma delas hoje mantém a transmissão do xCloud em H.264.
- Em **Configurações › Vídeo › Renderizadores**, escolha **Renderizador Nativo** para usar filtros e geração de quadros. A **Saída direta** experimental envia o vídeo H.264 do decodificador à tela sem esses efeitos. Pode ser testada em tela cheia no xCloud e no Remote Play a partir do Android 7. A compatibilidade depende do decodificador do aparelho. No Android 7 a 9, a identificação de hardware é uma estimativa.
- Com a Saída direta selecionada, **Vídeo › Testes de desempenho › MediaCodec assíncrono** permite comparar o processamento por eventos com o modo padrão na partida seguinte. Se o aparelho recusar a inicialização por eventos, o app tenta o modo padrão. Se a Saída direta falhar, **Usar compatibilidade na próxima abertura** solicita o Nativo em 720p para uma tentativa e preserva os ajustes salvos.
- Ao escolher **H.265** com a Saída direta ou o modo Compatibilidade, o app pede confirmação antes de mudar para o Renderizador Nativo no modo Adaptativo.
- **Fluidez da apresentação opcional** em Adaptativo, com fila de um quadro pendente e descarte de quadros substituídos. Pode acrescentar atraso; Menor atraso e Compatibilidade usam apresentação imediata.
- Fila com arte do jogo, estimativa do serviço, tempo aguardado e cancelamento. Os seis dashboards Xbox têm telas de espera próprias, acompanhando o visual do tema escolhido.
- Recuperação de vídeo por solicitação de quadro-chave, decoder e superfície de exibição. O diagnóstico preserva o estado de input anterior à substituição da transmissão e identifica o canal encerrado.
- Reconexão manual da transmissão na mesma sessão Xbox. Sessões confirmadas como encerradas pelo serviço orientam o retorno ao catálogo; a reconexão não cria uma nova partida ou fila.
- Menu da partida com ajustes e desconexão para retornar ao catálogo.
- **Salvar sessão** retorna ao catálogo e permite retomar a partida enquanto o Xbox a mantiver aberta. Em celulares compatíveis, **Miniplayer** abre o vídeo na janela flutuante do Android e restaura a imagem à proporção escolhida ao voltar à tela cheia.
- **Ocultar notificações durante o jogo** fica em **Configurações › Geral** no Android 10 ou superior. Com acesso ao Não Perturbe, silencia notificações comuns e oculta seus banners enquanto a partida estiver em tela cheia. As mensagens ficam na central de notificações e a regra permite chamadas, alarmes e áudio do jogo.

![Painel Ocultar notificações durante o jogo, com controle de ativação e autorização do Não Perturbe](docs/screenshots/gameplay-notifications.png)

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/queue-hades-ii.jpg" alt="Hades II na fila — Arte do jogo, estimativa do Xbox e etapas da conexão." /><br /><strong>Fila</strong> — Hades II aguardando uma vaga, com estimativa do Xbox e etapas da conexão.</td>
    <td width="50%"><img src="docs/screenshots/video-settings.png" alt="Vídeo e transmissão — Modo de vídeo, codec e resolução." /><br /><strong>Vídeo e transmissão</strong> — Modo de vídeo, codec e resolução.</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/stream-resolution.png" alt="Resolução — Perfis 720p, 1080p, 1080p HQ e 1440p." /><br /><strong>Resolução</strong> — Perfis 720p, 1080p, 1080p HQ e 1440p.</td>
    <td width="50%"><img src="docs/screenshots/video-modes.png" alt="Modo de vídeo — Menor atraso, adaptativo e compatibilidade." /><br /><strong>Modo de vídeo</strong> — Menor atraso, adaptativo e compatibilidade.</td>
  </tr>
  <tr>
    <td colspan="2" align="center"><img src="docs/screenshots/game-menu.png" width="70%" alt="Menu da partida — Atalhos para controle, estatísticas, áudio, vídeo, amigos e configurações." /><br /><strong>Menu da partida</strong> — Atalhos para controle, estatísticas, áudio, vídeo, amigos e configurações.</td>
  </tr>
</table>

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/queue-xbox-360.png" alt="Captura real da preparação da partida no tema Xbox 360 — Blades." /><br /><strong>Fila — Xbox 360 — Blades</strong></td>
    <td width="50%"><img src="docs/screenshots/queue-xbox-one.png" alt="Captura real da preparação da partida no tema Xbox One." /><br /><strong>Fila — Xbox One</strong></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/queue-xbox-series.png" alt="Captura real da preparação da partida no tema Xbox Series X|S." /><br /><strong>Fila — Xbox Series X|S</strong></td>
    <td width="50%"><img src="docs/screenshots/queue-xbox-original.png" alt="Captura real da preparação da partida no tema Xbox Original." /><br /><strong>Fila — Xbox Original</strong></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/queue-xbox-360-nxe.png" alt="Captura real da preparação da partida no tema Xbox 360 — NXE." /><br /><strong>Fila — Xbox 360 NXE</strong></td>
    <td width="50%"><img src="docs/screenshots/queue-xbox-360-metro.png" alt="Captura real da preparação da partida no tema Xbox 360 — Metro." /><br /><strong>Fila — Xbox 360 Metro</strong></td>
  </tr>
</table>

## Imagem e tela

- Upscaling nativo do Android.
- Proporção original, 16:9, 18:9, 21:9, 16:10, 4:3, esticar e zoom.
- Troca de proporção durante o jogo pelo menu da partida, com aplicação imediata.
- Original preserva o quadro recebido; Esticar preenche a tela com deformação; Zoom preenche com corte, mantendo a proporção.
- Ajustes de nitidez, saturação, brilho e contraste durante a partida.
- **AMD FSR 1.0.2 experimental**, com ampliação EASU e nitidez RCAS, RCAS adaptativo ou USM por luminância; em resolução nativa, aplica somente o realce escolhido.
- Saída do FSR em **Automático, 1440p ou 4K experimental**, com proteção para retorno à escala padrão.
- Em TVs, o **Renderizador Nativo** mantém a saída em **1920×1080** quando recebe vídeo Full HD em tela cheia 16:9, com **Upscaling nativo** ativado, saída automática e apresentação automática ou a 60 FPS. Isso vale com a geração de quadros desligada ou em **60 → limite da tela**, inclusive quando o painel aceita somente 60 Hz. A TV precisa aceitar a saída solicitada. A fluidez depende da transmissão, do decodificador e da GPU da TV.
- **Imagem › Perfil de imagem** oferece **Imagem original**, **Perfil leve**, **AMD FSR 1.0.2**, **HDR10+ simulado**, **Dolby Vision Bright** e **Dolby Vision Dark**. O menu de upscaling permite escolher a escala do aparelho ou o FSR.
- No **Renderizador Nativo**, **Dolby Vision Bright** abre as sombras para ambientes iluminados. **Dolby Vision Dark** mantém sombras mais profundas e realces suaves para ambientes escuros. Os dois simulam o efeito em SDR, aquecem os meios-tons neutros e reduzem o tom amarelado em áreas frias, como céu e metal. Preservam o preto e o branco puros. A nitidez nesses dois perfis realça o detalhe de luminosidade e atenua pequenas manchas de cor da compressão. O ajuste de brilho distribui a medição pela cena para reduzir oscilações ao passar por grades e cercas.
- **HDR10+ simulado** ajusta o contraste à proporção de sombras e luzes na cena. Realça cores moderadas e limita o ganho em tons de pele e áreas muito claras. Os três perfis simulam esses efeitos em SDR, sem saída HDR nativa ou envio de metadados à tela. Em **Cores da imagem › Simulação em SDR**, é possível trocar o perfil sem mudar o escalador. A intensidade em 0% desativa o efeito.
- **Imagem original** pausa a nitidez e os ajustes de cor sem apagar suas preferências. Para apagar os ajustes, escolha **Restaurar imagem original**. A comparação dividida permite conferir o tratamento no mesmo quadro.
- Em resolução nativa, o perfil **AMD FSR** usa nitidez adaptativa e um ajuste de contraste do app para destacar formas maiores. Ao combinar o FSR com uma simulação em SDR, a simulação controla o contraste. O app lembra a intensidade do FSR e a intensidade compartilhada pelas três simulações ao alternar entre perfis.
- A **nitidez** usa os pixels vizinhos para diferenciar pequenos blocos de compressão de linhas finas e limitar halos. Com **Filtros adicionais › Automático**, o FSR também suaviza divisões entre blocos durante a ampliação. O Laboratório de imagem protege traços finos ao estabilizar a imagem em movimento. A comparação mantém o lado original sem tratamento.
- A correção espacial usa o quadro atual. A estabilização e a reconstrução temporais usam o quadro anterior quando o movimento e as cores são compatíveis. Esses recursos não esperam o próximo quadro. A qualidade em movimento depende também do vídeo recebido.
- O **Laboratório automático** dos três perfis de cor em SDR começa com proteção de textos e do HUD. Com fluidez estável e memória disponível, pode acrescentar detalhe local, restauração e superamostragem de 1,25×. Reduz os efeitos em caso de quedas persistentes, aquecimento ou pouca memória. Em **Imagem › Filtros e desempenho › Laboratório de imagem**, desative o automático para retomar os ajustes manuais. A geração de quadros continua opcional.
- A **reconstrução temporal** pode aproveitar o quadro anterior na ampliação com FSR. No Laboratório automático do HDR10+ simulado e dos dois perfis Dolby Vision, pode estabilizar áreas uniformes em resolução nativa e reconstruir detalhes quando o próprio renderer amplia a imagem. O diagnóstico mostra `temporal resolve=stabilize` em 1:1 e `temporal resolve=upscale` na ampliação. A escala posterior da Surface Android ocorre fora do filtro. O recurso entra após um período de fluidez estável em aparelhos com memória disponível. Ele descarta correspondências incertas, respeita o HUD e recua se a fluidez cair. A geração de quadros permanece independente.
- Para combinar um efeito com FSR ou com o Laboratório de imagem, use **Cores da imagem › Simulação em SDR**. Ajuste a intensidade de 0% a 100%. A **Saída direta** mantém as preferências salvas e deixa os filtros inativos.
- Compare **imagem original, tratada ou dividida no mesmo quadro**. A comparação suspende a geração de quadros até a próxima partida.
- Tratamento opcional com **RCAS adaptativo ou USM na luminância**, limite de halos e proteção contra ruído.
- **Debanding com dithering**, limpeza seletiva de compressão, reconstrução de cor nas bordas e antialiasing ajustáveis.
- **Estabilização temporal** com alinhamento por movimento estimado da imagem em fontes de até 1080p, busca local como alternativa, descarte de histórico em mudanças de geometria e rejeição de mudanças de cena. A geração de quadros suspende esse histórico temporal durante a sessão.
- **Reconstrução neural experimental** na luminância, com buffers half-float verificados e fonte de até 1080p; disponibilidade efetiva mostrada no diagnóstico.
- Em **Configurações › Imagem › Salvar ajustes em**, escolha **Padrão do xCloud** ou **Padrão do Remote Play**. Cada modo guarda seu perfil, intensidade, nitidez, cores, proporção, upscaling, filtros e laboratório de imagem. O backup de **Imagem** inclui os dois padrões e os ajustes individuais.
- Durante a partida, **Imagem e tela** edita o modo em uso. No xCloud, escolha **Salvar ajustes em › Este jogo** para personalizar o título na conta atual. Voltar a **Padrão do xCloud** remove os ajustes exclusivos desse jogo. O Remote Play usa o mesmo padrão para todos os jogos do console.
- **Imagem › Upscaling e tratamento** reúne o método de ampliação e os ajustes de nitidez. Com o método padrão, escolha **Upscaling nativo**. Com um escalador ativo, use **Saída do escalador**.
- Em **Nitidez › Automático**, o app ajusta a nitidez nativa ao aparelho. A **Nitidez simples** do perfil tem prioridade quando você escolhe um valor acima de 0%. O Perfil leve e o FSR mantêm o próprio controle de intensidade.
- **Imagem › Filtros e desempenho** reúne o Laboratório, os filtros adicionais, a geração de quadros e a proteção de desempenho da imagem. Em **Filtros adicionais › Automático**, o app ajusta a limpeza de compressão, os degradês, as bordas e o antialiasing conforme o aparelho. Ajustar um nível manualmente ativa o modo personalizado.
- O tratamento automático considera a memória livre, a resolução, o suporte gráfico e a cadência de vídeo. Com folga, pode aplicar estabilidade temporal, reconstrução neural, detalhes do FSR ou restauração e superamostragem do Laboratório. A escolha depende do perfil. **Imagem original** mantém o vídeo neutro e **Perfil leve** evita as novas etapas pesadas. A TV em Full HD fixo e as sessões com interpolação priorizam a entrega dos originais.
- Em **Intensidade dos detalhes** do FSR, escolha **Automático** para testar o nível conforme o desempenho ou **0%** para manter essa etapa desligada. O Laboratório permite alternar entre ajuste automático e valores manuais nos perfis compatíveis.
- A **Proteção de desempenho** pode pausar a limpeza automática quando o aparelho deixa de acompanhar o vídeo recebido. Na saída Full HD fixa da TV, o app mantém a intensidade do perfil e a nitidez escolhida. A nitidez automática também continua ativa, salvo em caso de economia de energia, aquecimento ou pressão de memória. Em outras configurações, o app pode reduzir a resolução local sem alterar as preferências salvas.

### Geração de quadros

Em **Configurações › Imagem › Geração de quadros**, use o **Renderizador Nativo** e deixe **FPS de exibição** em **Automático**. O modo e as taxas selecionadas entram em vigor na próxima partida. A interpolação é experimental e pode acrescentar atraso ou artefatos.

- **Desativado** entrega apenas os originais.
- **Automático** é a seleção inicial em instalações novas. Estima a cadência do conteúdo, inclusive de jogos a 30 FPS transmitidos com quadros repetidos a 60 FPS. Com movimento estável, pode acrescentar um intermediário entre dois originais. A entrada de 30 FPS permite até 60 FPS e a de 60 FPS permite até 120 FPS, respeitando a taxa ativa da tela. Em cortes e cenas paradas, o app prioriza os originais.
- **Personalizado** libera **FPS de origem** (automático, 30 ou 60), **FPS de destino** (limite da tela ou um teto compatível de 60, 90 ou 120), **Multiplicador** (automático, 1,5× ou 2×) e duas proteções. Com 1,5×, a meta máxima é de 45 FPS para entrada de 30 ou de 90 para entrada de 60. O multiplicador automático pode reduzir os extras sob alerta térmico.
- **Proteção de desempenho** reduz o trabalho da interpolação. Se a sobrecarga persistir, pausa por dois segundos e tenta novamente sem interromper o vídeo. Para usar 30 → 60 sem essa suspensão, selecione **Personalizado › FPS de origem › 30 FPS** e desligue apenas essa proteção. O app continua descartando intermediários fora do prazo.
- **Proteção térmica da geração** vem ligada e pode ser alterada no modo personalizado a partir do Android 10. O app reduz a busca de movimento sob alerta leve persistente, limita os extras ou pausa sob alerta moderado e pausa sob alerta grave. Desligar essa proteção exige confirmação e pode aumentar o aquecimento, o consumo e o atraso dos comandos. O nível crítico e a economia de energia ainda pausam a geração.
- As estatísticas distinguem a meta dos quadros gerados e dos envios ao renderizador. A apresentação física depende do Android e da tela. A interpolação local mantém a taxa de simulação do jogo no servidor.

- Preferência por uma taxa de atualização compatível com a apresentação do vídeo.

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/image-settings.png" alt="Aba Imagem com perfil, nitidez, cores e comparação." /><br /><strong>Imagem</strong> — Perfil, nitidez, cores e comparação.</td>
    <td width="50%"><img src="docs/screenshots/image.png" alt="Ajustes básicos — Nitidez e saturação do vídeo." /><br /><strong>Ajustes básicos</strong> — Nitidez e saturação do vídeo.</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/fsr-settings.png" alt="AMD FSR — Explicação e ativação do filtro experimental." /><br /><strong>AMD FSR</strong> — Explicação e ativação do filtro experimental.</td>
    <td width="50%"><img src="docs/screenshots/fsr-output.png" alt="Saída do FSR — Automático, 1440p e 4K experimental." /><br /><strong>Saída do FSR</strong> — Automático, 1440p e 4K experimental.</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/image-adjustments.png" alt="Ajustes da imagem — RCAS, nitidez, brilho, contraste e saturação." /><br /><strong>Ajustes da imagem</strong> — RCAS, nitidez, brilho, contraste e saturação.</td>
    <td width="50%"><img src="docs/screenshots/aspect-ratio.png" alt="Proporção — Formato original, proporções fixas, esticar e zoom." /><br /><strong>Proporção</strong> — Formato original, proporções fixas, esticar e zoom.</td>
  </tr>
</table>

## Controles e periféricos

- Controles USB, Bluetooth e dongles reconhecidos pelo Android.
- Perfis por controle com zonas mortas, sensibilidade, curvas dos analógicos, inversão, gatilhos e remapeamento.
- O app reconhece L2 e R2 digitais automaticamente e preserva a pressão dos gatilhos analógicos. Se um controle digital anunciar eixos que não respondem, abra **Perfis de controle**, escolha o controle e ative **Gatilhos digitais**. Se o gatilho também acionar A, LB ou RB, use **Filtro de gatilhos duplicados**.
- Coop local com até quatro controles, quando aceito pelo jogo e pela sessão.
- Mouse e teclado nativos nos jogos compatíveis ou emulação de controle.
- Giroscópio opcional para mira, com sensibilidade, inversão vertical e ativação por LT, LB ou contínua. Selecione o aparelho ou um controle com sensor reconhecido pelo Android 12 ou superior. **Testar giroscópio** mostra amostras e a resposta do analógico.
- **Teste do Xbox Nano** guia a verificação experimental do Cloud Connect. O vínculo com a conta e o Wi-Fi é feito nos aplicativos oficiais do Xbox.
- O **Guia Xbox**, nas sessões compatíveis, oferece botões de toque para navegação pelo guia.
- Opção experimental de giroscópio junto ao toque nativo Xbox.
- Vibração nos dispositivos compatíveis, teste USB/XInput opcional e vibração do celular no toque.
- **USB direto — experimental:** leitura de botões, analógicos e gatilhos Xbox 360/XInput no próprio app, com navegação, perfis e vibração na mesma conexão. Requer Android 8 ou posterior e autorização USB; começa desativado. Inclui painel de teste e captura curta de pacotes para diagnóstico. A compatibilidade depende do protocolo do receptor.
- Pesquisa com teclado dentro do aplicativo quando o USB direto está ativo, sem precisar injetar comandos no sistema Android.

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/controls.png" alt="Controles — Preferências de coop local, vibração e toque." /><br /><strong>Controles</strong> — Preferências de coop local, vibração e toque.</td>
    <td width="50%"><img src="docs/screenshots/physical-controls.png" alt="Controle físico — Acesso à calibração e ao remapeamento." /><br /><strong>Controle físico</strong> — Acesso à calibração e ao remapeamento.</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/mouse-keyboard.png" alt="Mouse e teclado — Entrada nativa ou emulação de controle." /><br /><strong>Mouse e teclado</strong> — Entrada nativa ou emulação de controle.</td>
    <td width="50%"><img src="docs/screenshots/gyro-settings.png" alt="Giroscópio — Modo de mira e sensibilidade do movimento." /><br /><strong>Giroscópio</strong> — Modo de mira e sensibilidade do movimento.</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/rumble-settings.png" alt="Vibração — Opções para o controle e para o celular." /><br /><strong>Vibração</strong> — Opções para o controle e para o celular.</td>
    <td width="50%"><img src="docs/screenshots/native-touch-gyro.png" alt="Giroscópio com toque nativo — Ativação experimental quando há sensor." /><br /><strong>Giroscópio com toque nativo</strong> — Ativação experimental quando há sensor.</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/xbox-guide-touch.png" alt="Botões virtuais para navegar no Guia Xbox." /><br /><strong>Guia Xbox</strong> — Comandos de navegação por toque.</td>
    <td width="50%"><img src="docs/screenshots/nano-cloud-connect.png" alt="Painel experimental Teste do Xbox Nano para o Cloud Connect." /><br /><strong>Xbox Nano</strong> — Instruções para verificar o controle na sessão.</td>
  </tr>
</table>

## Touch nativo

- Toque nativo Xbox nos jogos que anunciam suporte no catálogo, incluindo **Fortnite**.
- Quando a sessão disponibiliza layouts oficiais, use o editor para ajustar posições e tamanhos. A seleção manual permite escolher entre os layouts oferecidos para a partida.
- Os toques são enviados ao jogo, que apresenta seus próprios botões e gestos, sem o HUD virtual do aplicativo.
- Se a sessão continuar sem os metadados necessários ao toque, o app oferece aguardar ou usar seu HUD virtual na mesma partida; a troca depende da escolha do usuário.
- Abrir os ajustes do HUD preserva o modo de toque atual. Em uma sessão iniciada com toque nativo, é possível usar o HUD temporariamente para menus e voltar ao toque nativo pelo mesmo painel.
- **Usar toque nativo nesta partida** fica no primeiro nível do menu quando a conexão já negociou esse suporte. **Modo de toque da próxima partida** abre diretamente a seleção entre Automático, toque nativo, controle virtual e desativado; mudar essa preferência não reinicia a sessão atual.
- No celular, **Automático** prioriza o toque nativo quando disponível; a opção **Toque nativo Xbox — experimental** permite selecioná-lo manualmente nos títulos compatíveis.
- Mapeamento dos toques conforme a área do vídeo, incluindo os modos Original, Esticar e Zoom.
- Manutenção experimental do transporte de toque nativo v8 durante períodos sem interação, com relatórios vazios que não geram comandos no jogo.
- Giroscópio opcional junto ao toque nativo, em aparelhos com sensor e jogos que aceitem essa combinação de entradas.

![Fortnite no celular com toque nativo Xbox](docs/screenshots/native-touch-fortnite.jpg)

O suporte depende do jogo e da sessão. Ter um layout de controle virtual na nuvem não significa ter toque nativo direto. Jogos com vídeo 16:9 podem apresentar barras laterais em celulares largos.

## Controles de toque

- Controle Xbox virtual e layouts para tiro, corrida, futebol e ação.
- HUDs para Call of Duty, Forza, EA SPORTS FC/FIFA e Hades.
- Movimento com múltiplos dedos, câmera por arrasto e pedais nos jogos de corrida.
- Alternância manual entre ataque e defesa no futebol, com esquemas Clássico e Alternativo.
- Aplicação do esquema de futebol com restauração dos comandos, mantendo posições e tamanhos personalizados.
- No CoD, arrasto no botão de mira, opção de mirar ao atirar e corrida ao estender o analógico na direção de Correr.
- Editor de posição, tamanho, opacidade, comandos combinados e gestos por jogo.
- **Mostrar / ocultar controle virtual** no primeiro nível do menu da partida, mantendo o botão de menu acessível no celular.
- **Ocultação automática opcional por jogo**, em **HUD e controles deste jogo › Ocultar automaticamente**: após 10 segundos sem toque, ao usar um controle físico ou nas duas situações. Vem desativada. Botões segurados permanecem ativos até serem soltos; um toque revela os controles novamente sem acionar um comando no jogo. O botão de menu permanece visível.

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/hud-call-of-duty-gameplay.jpg" alt="Call of Duty durante uma partida com o HUD virtual do aplicativo." /><br /><strong>Call of Duty</strong> — Gameplay com analógico virtual, mira, disparo e ações na tela.</td>
    <td width="50%"><img src="docs/screenshots/hud-forza-gameplay.jpg" alt="Corrida — Direção, acelerador, freio e marchas." /><br /><strong>Corrida</strong> — Direção, acelerador, freio e marchas.</td>
  </tr>
  <tr>
    <td colspan="2" align="center"><img src="docs/screenshots/hud-battlefield-6-gameplay.jpg" width="70%" alt="Battlefield 6 durante uma partida com o HUD de tiro do aplicativo." /><br /><strong>Battlefield 6</strong> — Gameplay com movimento, mira, disparo e ações do HUD de tiro.</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/hud-ea-fc-attack-gameplay.jpg" alt="Futebol em ataque — Passes, chute, enfiada e corrida." /><br /><strong>Futebol em ataque</strong> — Passes, chute, enfiada e corrida.</td>
    <td width="50%"><img src="docs/screenshots/hud-ea-fc-defense-gameplay.jpg" alt="Futebol em defesa — Marcação, bote, carrinho e troca de jogador." /><br /><strong>Futebol em defesa</strong> — Marcação, bote, carrinho e troca de jogador.</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/hud-hades-gameplay.jpg" alt="Hades II durante uma partida com ataque, especial, feitiço e esquiva no HUD." /><br /><strong>Hades II</strong> — Ataque, especial, feitiço e esquiva.</td>
    <td width="50%"><img src="docs/screenshots/hud-editor.png" alt="Editor — Posição, tamanho, comandos combinados e gestos." /><br /><strong>Editor</strong> — Posição, tamanho, comandos combinados e gestos.</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/hud-settings.png" alt="Ajustes do HUD — Layout, opacidade e sensibilidade por jogo." /><br /><strong>Ajustes do HUD</strong> — Layout, opacidade e sensibilidade por jogo.</td>
    <td width="50%"><img src="docs/screenshots/touch-modes.png" alt="Modo de toque — Detecção automática, HUD virtual ou toque nativo." /><br /><strong>Modo de toque</strong> — Detecção automática, HUD virtual ou toque nativo.</td>
  </tr>
  <tr>
    <td colspan="2" align="center"><img src="docs/screenshots/quick-controls.png" width="70%" alt="Menu da partida com ações diretas para ocultar o controle virtual, restaurar toque nativo e escolher o modo da próxima partida." /><br /><strong>Controles rápidos</strong> — Mostrar ou ocultar o HUD e acessar o modo de toque no primeiro nível.</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/hud-cod-options.png" alt="Opções de mira e corrida do HUD de CoD" /><br /><strong>CoD</strong> — mirar ao atirar e corrida por gesto, configuráveis por jogo.</td>
    <td width="50%"><img src="docs/screenshots/hud-football-scheme.png" alt="Seleção do esquema Alternativo no HUD de futebol" /><br /><strong>Esquema de futebol</strong> — aplicar Clássico ou Alternativo e restaurar os comandos sem mover os botões.</td>
  </tr>
</table>

As posições, tamanhos, ações e gestos podem ser ajustados por jogo. No futebol, a alternância entre ataque e defesa é manual.

## Áudio e microfone

- Reprodução estéreo com gerenciamento de foco de áudio do Android.
- **Perfil de áudio opcional:** Padrão ou Baixa latência experimental, independente do modo de vídeo e aplicado na próxima partida. A opção solicita baixa latência à saída do Android 8 ou superior; o sistema pode ignorar o pedido. Padrão preserva o comportamento anterior.
- Ganho ajustável até 300%, com redução adaptativa de picos.
- Microfone opcional com permissão ao ativar e início em mudo.
- Controle de mudo durante a sessão.

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/audio-settings.png" alt="Áudio e microfone — Ganho local e disponibilidade do microfone." /><br /><strong>Áudio e microfone</strong> — Ganho local e disponibilidade do microfone.</td>
    <td width="50%"><img src="docs/screenshots/microphone-settings.png" alt="Microfone opcional — Habilitação para as próximas partidas, iniciando em mudo." /><br /><strong>Microfone opcional</strong> — Habilitação para as próximas partidas, iniciando em mudo.</td>
  </tr>
  <tr>
    <td colspan="2" align="center"><img src="docs/screenshots/audio-gain.png" width="70%" alt="Ganho de áudio — Seleção do volume local até 300%." /><br /><strong>Ganho de áudio</strong> — Seleção do volume local até 300%.</td>
  </tr>
</table>

## Rede e preferências

- Abas fixas **Geral**, **Vídeo**, **Imagem**, **Rede**, **Controles** e **Áudio**. A aba Geral dá acesso a aparência, conta e diagnóstico.
- **X no canto superior** fecha os ajustes e retorna ao jogo ou catálogo. **Voltar/B** sobe um nível, preservando as escolhas; encerrar a partida é uma ação separada e pede confirmação.
- Na pesquisa, **segurar X do controle** limpa o campo; o botão visível de limpar continua disponível.
- Teto de bitrate solicitado em Automático ou entre 1 e 50 Mbps, salvo por jogo.
- **Vídeo** reúne resolução, renderizador, codec e fluidez. Em **Testes de desempenho**, você pode experimentar outro decoder H.264 ou a sincronização por fence. A cadência do controle neutro fica em **Controles › Controle físico** e a opção **Pular análise de áudio** em **Áudio**.
- **Vídeo › Perfil da transmissão** oferece **Balanceado**, **Economia de dados**, **Priorizar latência**, **Priorizar qualidade** e **Personalizado**. Escolha o padrão ou ajuste um jogo. No perfil personalizado, resolução, proporção, quadros, bitrate e adaptação à conexão têm controles próprios.
- Escolha entre as regiões oferecidas à conta.
- **Bypass de região experimental**, opcional e desativado por padrão, disponível antes do login e em **Rede › Rede avançada**. Oferece Brasil, Estados Unidos, Japão, Coreia do Sul e Polônia como referência no login do xCloud. O acesso depende da resposta do Xbox.
- **Este jogo / Padrão das partidas** indica a origem dos ajustes de transmissão, região e idioma do jogo. Cada campo pode voltar a herdar o padrão individualmente.
- Idioma solicitado ao jogo configurável por partida, incluindo **Chinês simplificado (`zh-CN`)**. A escolha é independente do idioma da interface e vale na próxima sessão; o jogo pode usar suas próprias configurações.
- Modo automático IPv4/IPv6 e opções de preferência por uma família de rede.
- **Testar conexão** funciona no catálogo e na partida. Fora da partida, mede a resposta HTTPS da região e baixa uma amostra de referência por cerca de 10 segundos. Na partida, usa leituras do WebRTC, incluindo bitrate, RTT e perda de pacotes.
- **Comparar regiões** mostra a referência HTTPS e, quando houver amostras recentes, o RTT observado nas partidas por região.
- **Uso de dados** mostra o total da sessão e permite configurar um aviso. **Só Wi-Fi ou cabo** restringe a transmissão a essas conexões e oferece retomada quando a rede voltar e o Xbox ainda mantiver a sessão aberta.

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/transmission-profile.png" alt="Perfil da transmissão com opções de imagem e rede." /><br /><strong>Perfil da transmissão</strong> — Ajustes globais ou por jogo.</td>
    <td width="50%"><img src="docs/screenshots/network-analysis.png" alt="Painel nativo mostrando o teste de rede em andamento." /><br /><strong>Teste de rede</strong> — Acompanhe a análise por etapas.</td>
  </tr>
  <tr>
    <td colspan="2" align="center"><img src="docs/screenshots/session-data.png" width="70%" alt="Painel Uso de dados com consumo da sessão, política de rede e avisos." /><br /><strong>Uso de dados</strong> — Acompanhe o tráfego da partida e defina um aviso.</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/network-settings.png" alt="Rede e sessão — Família de rede e opções por jogo." /><br /><strong>Rede e sessão</strong> — Família de rede e opções por jogo.</td>
    <td width="50%"><img src="docs/screenshots/ip-preference.png" alt="IPv4 e IPv6 — Automático e preferências por família de rede." /><br /><strong>IPv4 e IPv6</strong> — Automático e preferências por família de rede.</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/session-options.png" alt="Opções por jogo — Bitrate, região e idioma da sessão." /><br /><strong>Opções por jogo</strong> — Bitrate, região e idioma da sessão.</td>
    <td width="50%"><img src="docs/screenshots/bitrate-options.png" alt="Teto de bitrate — Automático ou limite manual solicitado." /><br /><strong>Teto de bitrate</strong> — Automático ou limite manual solicitado.</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/server-region.png" alt="Região do servidor — Exemplo com uma região oferecida à conta de demonstração." /><br /><strong>Região do servidor</strong> — Exemplo com uma região oferecida à conta de demonstração.</td>
    <td width="50%"><img src="docs/screenshots/session-language.png" alt="Idioma da sessão — Idioma solicitado ao jogo, separado da interface." /><br /><strong>Idioma da sessão</strong> — Idioma solicitado ao jogo, separado da interface.</td>
  </tr>
</table>

## Estatísticas e diagnósticos

- Na TV com **Renderizador Nativo**, clique em **L3 e R3 juntos** no controle principal para marcar um atraso sem abrir o menu. Em **Ajuda e diagnóstico → Marcador de atraso**, você pode desativar a marcação ou escolher dois botões entre L3, R3, LB, RB, A, B, X e Y. Durante a partida, essa opção fica em **Personalizar estatísticas**. Os dois cliques também chegam ao jogo. O app confirma a marcação na tela e guarda as três últimas no diagnóstico em JSON. Aguarde pelo menos nove segundos entre marcações e quatro segundos antes de encerrar a partida para completar a última janela.
- Resolução e codec recebidos, FPS decodificados e bitrate.
- RTT, jitter, perda de pacotes, buffer, descartes e tempo de decodificação.
- **Painel de atalhos da partida** com ícones e nomes para controle virtual, estatísticas, áudio, vídeo, amigos e configurações. O acesso no celular tem área de toque de pelo menos 48 dp e permanece disponível com o HUD oculto ou toque nativo.
- **Ordenar menu** permite arrastar uma ação pelo toque ou usar o direcional com o controle. **Editar atalhos** configura as até quatro ações fixadas na barra da partida.
- **Botão Xbox — experimental** envia um pressionamento e uma soltura pelo canal de controle. A abertura do guia e os recursos sociais disponíveis dependem da sessão Xbox.
- Estatísticas durante a partida com ativação manual pelo atalho ou INFO/F10, alternando diretamente entre mostrar e ocultar. Segure o atalho de estatísticas para abrir a personalização diretamente.
- **Estatísticas personalizáveis:** escolha individual de FPS do vídeo, ping/RTT, bitrate, resolução recebida, codec, decodificação, jitter, perda, buffer, descartes, agendador de input e tempo restante de nuvem (incluindo ilimitado). O padrão mostra apenas FPS, ping e bitrate; o modo completo continua disponível.
- Posição nos quatro cantos, tamanho do texto e opacidade do fundo ajustáveis. As escolhas ficam salvas e cada partida começa com o painel oculto.
- **Recuperar imagem** pelo menu da partida: recria a exibição e solicita a recuperação do decodificador sem encerrar a sessão Xbox.
- **Recarregar transmissão — experimental:** tenta reconstruir áudio, vídeo e controles na mesma sessão Xbox, mantendo sua manutenção ativa e sem solicitar outra partida ou nova fila. A reconexão depende da sessão ainda estar disponível e da resposta do serviço. O microfone retorna mudo; uma tentativa malsucedida oferece nova tentativa e saída explícita.
- Resumo local pós-partida com médias, picos, pausas observadas e recuperações.
- **Histórico de diagnósticos** guarda até dez partidas com vídeo. A **Linha do tempo da sessão** permite alternar entre as métricas registradas, consultar mínimo, média e máximo e localizar eventos de rede, imagem e reconexão.
- **Início da partida** mostra o tempo até a primeira imagem, as etapas de conexão e o tempo de preparo dos filtros. A opção **Exportar diagnóstico** também está disponível para tentativas de abertura sem vídeo que tenham dados registrados.
- Motivo do encerramento em destaque, quando identificado.
- Diagnóstico do HUD com idade dos toques, opções do layout e último controle identificado.
- Perfil de áudio solicitado e última amostra de codec, jitter, buffer WebRTC, alvo e perdas do áudio, separados das métricas de vídeo. Esses valores não medem o atraso dos alto-falantes nem o sincronismo completo.
- Último diagnóstico salvo no aparelho e exibição automática opcional.

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/session-timeline.png" alt="Gráfico de RTT e eventos na linha do tempo da sessão demonstrativa." /><br /><strong>Linha do tempo</strong> — Variação da métrica escolhida ao longo da sessão.</td>
    <td width="50%"><img src="docs/screenshots/startup-timing.png" alt="Medição demonstrativa das etapas até a primeira imagem da partida." /><br /><strong>Início da partida</strong> — Etapas e exportação do diagnóstico.</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/session-report.png" alt="Resumo pós-partida — Métricas de rede e vídeo com dados de demonstração." /><br /><strong>Resumo pós-partida</strong> — Métricas de rede e vídeo com dados de demonstração.</td>
    <td width="50%"><img src="docs/screenshots/diagnostic-settings.png" alt="Preferências do diagnóstico — Abertura automática e consulta ao último resumo." /><br /><strong>Preferências do diagnóstico</strong> — Abertura automática e consulta ao último resumo.</td>
  </tr>
</table>

## Atalhos na tela inicial

- Atalhos instaláveis para abrir jogos diretamente no xCLOUD, no celular e na TV.
- Pressione uma capa por alguns instantes ou use **View** no catálogo para abrir as opções do atalho. Também há **Atalho do jogo selecionado** no primeiro nível de Configurações e **Atalho na tela inicial** no menu da partida e no guia Series X|S.
- Canal de favoritos nos launchers compatíveis.
- **Jogados recentemente na TV** oferece um canal com capas dos jogos na nuvem abertos no aparelho. Ative em **Configurações → Geral → Jogados recentemente na TV**. O app mostra quantos jogos foram publicados no canal. A tela inicial da TV decide se exibe a fileira. Se o pedido não for autorizado e houver jogos recentes, use **Instalar atalho do jogo** para escolher um deles e confirmar a instalação em Aplicativos.
- **Fixar na tela inicial** quando o launcher oferecer suporte, ou **Instalar atalho do jogo** por meio da confirmação do Android. A disponibilidade e a posição do atalho dependem do launcher.
- Restauração da sessão e entrada na fila ao abrir um atalho.

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/library-settings.png" alt="Biblioteca e conta — Acesso ao menu Atalhos dos favoritos." /><br /><strong>Biblioteca e conta</strong> — Acesso ao menu Atalhos dos favoritos.</td>
    <td width="50%"><img src="docs/screenshots/shortcut-fortnite.png" alt="Fortnite entrando por atalho — Preparação da sessão com a arte do jogo." /><br /><strong>Entrada por atalho</strong> — Fortnite durante a preparação da sessão pelo atalho.</td>
  </tr>
</table>

## Compatibilidade

- Android 7.0 ou superior, incluindo Android TV, Google TV e celulares compatíveis.
- **Ajuste para pouca memória:** novas instalações em aparelhos com cerca de 1 GB de RAM ou heap limitado começam em 720p com H.264 leve. Capas, fundos e carregamentos usam um orçamento menor; o fundo dinâmico em Automático fica estático. As configurações de vídeo já salvas são preservadas e continuam editáveis.
- Interface adaptada para navegação pelo controle e por toque.
- Recursos experimentais e suporte a periféricos dependem do aparelho, do driver, do jogo e do serviço.
- A disponibilidade dos jogos depende da conta, região, assinatura ou licença exigida pelo Xbox Cloud Gaming.

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/compatibility.png" alt="Modo de compatibilidade — Opção de vídeo para dispositivos mais modestos." /><br /><strong>Modo de compatibilidade</strong> — Opção de vídeo para dispositivos mais modestos.</td>
    <td width="50%"><img src="docs/screenshots/light-codec.png" alt="Tela de codecs com os perfis H.264 atuais e as opções experimentais." /><br /><strong>Codec de vídeo</strong> — Perfis H.264 e opções experimentais.</td>
  </tr>
</table>

## Licença

O código original do projeto está sob a [licença MIT](LICENSE). Bibliotecas, fontes e componentes de terceiros mantêm suas próprias licenças; consulte os [avisos de terceiros](THIRD_PARTY_NOTICES.md). A licença do código não concede direitos sobre nomes, marcas ou artes de jogos de terceiros.

---

Cliente independente, sem afiliação com Microsoft ou Xbox. Nomes, marcas e artes dos jogos pertencem aos respectivos titulares.
