# Contexto técnico para continuidade no Codex

Leia este arquivo junto com `AGENTS.md`. O usuário pediu explicitamente um resumo no repositório para continuar o trabalho em outro ambiente. Aqui estão decisões técnicas e pendências; gravações, conversas literais, dados de conta e diagnósticos pessoais completos continuam privados.

## Recursos Android e Remote Play em validação

- A validação local cobre o protocolo de pareamento em sockets de teste, a liberação dos comandos após reconectar, os perfis e comandos remotos com dados simulados, a distribuição de jogadores, o HUD de tablet e a importação seletiva por conta. Ainda é preciso validar sessões reais.
- Em Vídeo › Renderizadores, a consulta de H.264 por hardware e modos a 60 FPS lê as capacidades declaradas pelo Android. A Surface, a negociação com o serviço e o decoder escolhido só são confirmados na sessão. A seleção da Saída direta permanece explícita.
- Em Áudio, o medidor de microfone é local e temporário. Na partida, pressionar para falar depende de permissão e chatStream. O WebRTC mantém a captura da sessão. O painel tenta obter o AudioTrack do módulo WebRTC instalado para rotear a saída e aplicar efeitos só àquela sessão de áudio. Revalidar o acesso ao atualizar a biblioteca. Conferir troca de headset, pausa, eco e voz com duas contas em hardware.
- Os perfis de console podem priorizar candidatos ICE locais por até 450 ms antes das alternativas, pedir 1440p experimental e usar só tela. Com vídeo abaixo de 1440p por 15 s, a sessão remota pede 1080p. O Xbox controla a resolução recebida. O Guia dá acesso a grupos de voz no console. As ações explícitas de energia e de abrir jogos instalados usam XCCS com autorização Xbox Live e exigem validação em console real.
- O perfil do controle aceita um ajuste específico por jogo e conta. A identificação independente de motores de gatilho depende de quatro vibradores expostos pelo Android 12 ou superior. Para parear o HUD do celular com a TV, usar a mesma sub-rede IPv4 privada e confirmar o código na TV. O protocolo local autentica comandos com chaves efêmeras e exige estado neutro após reconexão. Validar perda de Wi-Fi, foco e coop em aparelhos.
- O backup v1 usa categorias selecionáveis, prévia, mesclagem ou substituição. Favoritos exigem o identificador derivado da mesma conta. Credenciais, autorizações, histórico de sessão e áudio de microfone ficam fora do arquivo. Testar os seletores de arquivos e Downloads em Android TV.
- O espaçamento adicional do HUD é opcional em Vídeo › Tablet e tela externa. As posições existentes são preservadas por padrão, inclusive em 1280×720. A apresentação externa opcional reutiliza a superfície EGL com o Renderizador Nativo. Validar conexão, retirada do cabo, rotação e retomada em tablet. Os testes locais e a automação de inicialização não substituem as verificações físicas.

## Oferta de nuvem

O cliente usa XGPUWEB no login, na renovação e na consulta do catálogo. A opção experimental CLOUDGAMING foi retirada. Preferências antigas de oferta são ignoradas e os tokens de conta continuam válidos para tentar o login normal. O diagnóstico de conexão copia o estágio, o status HTTP e o código sanitizado do serviço. **Ajuda e diagnóstico › Testar conexão** consulta o país estimado pela Cloudflare e a autorização XGPUWEB sem abrir jogo.

## Custo dos filtros em TV no Renderizador Nativo

- Na 0.50.36, com Proteção de fluidez e imagem tratada, `TvFilterBudget` observa a cadência de envios EGL em relação ao vídeo recebido e ao limite da apresentação. Quatro segundos abaixo de 94% em primeiro plano com amostras válidas e perda de até 0,5% permitem baixar o tamanho da Surface do vídeo. As etapas em 16:9 são 1080p, 900p, 810p e 720p. A preferência de intensidade, a resolução negociada, a janela, o mapeamento do toque e a Saída direta permanecem independentes.
- Depois da redução, o ajuste automático evita tentar novamente os tamanhos caros para o mesmo perfil. O app volta ao dimensionamento normal se o sistema rejeitar a Surface reduzida. A proteção anterior ainda pode retirar etapas se o custo continuar alto. Em TV, o FSR conserva RCAS na grade de saída menor. Linha Clara e Pulso de Cor compartilham as amostras com a nitidez simples em escala nativa ou reduzida, inclusive quando o deslocamento subpixel sozinho não produziria efeito.
- A curva compacta de HDR ou Dolby Vision simulado sem outros filtros espaciais ou nitidez usa uma leitura do vídeo e derivadas para proteger contornos em TVs compatíveis. O medidor de cena do perfil Cinema permanece separado. Sem derivadas, o programa mantém os vizinhos do modo compacto. O JSON de saúde inclui `imageFilter` opcional com o perfil efetivo configurado, intensidade, escalador, nitidez simples, nível do Laboratório, dimensões da Surface e redução. Comparar `receivedRate`, `decodedRate` e `submittedFps` na mesma janela. Envios EGL não medem a atualização física do painel.
- Na reconstrução da 0.50.36 passaram 211 testes JVM selecionados, a verificação dos artefatos de execução e 15 idiomas. Mesa passou em 294 verificações de tratamento, 346 de FSR, 26 do Laboratório, 9 do ajuste básico e nos testes dos perfis espaciais. Robolectric cobre a redução com os seis perfis ajustáveis em 1%, a volta a 0%, a nitidez simples e a manutenção das coordenadas. Ainda é preciso validar a fluidez, a perda de detalhe e o custo de redimensionar a Surface em TV física.

## Simulações em SDR no Renderizador Nativo

- `ImageTreatmentSettings` guarda a curva e a intensidade por aparelho ou jogo. A escolha em Perfil de imagem inicia em 75% com a escala padrão e preserva a nitidez simples, a cor manual e as preferências do Laboratório. Cores da imagem › Simulação em SDR mantém o escalador e os filtros escolhidos. A comparação original, a Compatibilidade e a Saída direta ignoram a simulação.
- `spatial.glsl` combina a curva de luminância, a proteção de traços finos e o ganho de cor limitado pela margem RGB. A curva fixa usa uma passagem. Com escalador externo, o tratamento ocorre na entrada e pode exigir uma textura intermediária. O modo compacto economiza quatro amostras por pixel. O diagnóstico registra `sdr_tone` e `SDR_TONE/detail`. O app mantém saída SDR.
- `ImageLabSettings.autoToneLab` vem ativado para as duas simulações e acompanha o escopo de imagem do aparelho ou jogo. `ToneLabController` usa a resolução recebida, o tamanho de saída, a margem de memória acima do limite do Android, capacidade GLES, filtros, modo de energia e estado térmico (API 29+). A cadência de submissões EGL frente aos quadros recebidos é um indicador de desempenho do conjunto, sem medir tempo de GPU ou FPS físicos.
- O modo compacto preserva o HUD no shader. Em condições favoráveis, após janelas estáveis de 6, 9 e 16 s, são tentados detalhe local, restauração com máscara automática e superamostragem 1,25×. HDR simulado usa mais restauração que Dolby Vision simulado e a nitidez simples reduz o ganho residual. Uma queda local sustentada por 4 s bloqueia o nível lento até reiniciar o perfil ou a sessão. O limite térmico volta ao compacto e exige novas janelas estáveis após resfriar. O diagnóstico `SDR_LAB/AUTO` mostra o nível escolhido, o teto e os ajustes. O relatório GLES indica o que a GPU aceitou. Geração de quadros e reconstrução neural não são ativadas pelo ajuste automático.
- A simulação de cinema usa uma estimativa de luminância da própria imagem SDR. `SceneLuminance` mede 8 × 6 pontos no recorte do decoder no máximo a cada 80 ms. Alterna duas texturas RGBA de 1 × 1, com suavização exponencial de 320 ms e tolerância a pequenas variações, sem leitura de pixels pela CPU. A medição volta ao estado inicial após troca de curva, comparação original, mudança de tamanho ou intervalo acima de 200 ms. `SDR_SCENE/GPU` sinaliza a curva adaptativa e `SDR_SCENE/FALLBACK` indica a curva fixa quando a medição falha. HDR simulado mantém a curva fixa.
- O ganho de cor e as curvas de luminância têm limites distintos para que tons vivos ainda recebam o efeito. A proteção de primárias puras e dos traços do HUD permanece. O Perfil leve e o RCAS do FSR combinam a nitidez manual com a do perfil usando as mesmas amostras, sem uma segunda passagem. Sob carga, a nitidez simples é retirada antes de desativar a curva compacta.
- Na 0.50.35, passaram 197 testes JVM selecionados, verificação dos artefatos de execução, lint sem erros ou novos avisos e validação de 15 idiomas. Em Mesa, passaram 260 verificações de tratamento, 346 de FSR, 26 do Laboratório e os testes de perfis espaciais e ajuste básico. A medição de cena foi testada com recorte, transições, ruído e tons de cinza. Validar em hardware real a leitura do HUD, as gradações, a estabilidade nas trocas de iluminação, a cadência e o custo por quadro.

## Nitidez simples nos perfis de imagem

O controle **Nitidez simples**, acessível em Vídeo e em Imagem e tela durante a partida, guarda um nível de 0 a 100% compartilhado entre os perfis. Em 0%, o perfil usa a nitidez habitual. Acima de 0%, o acabamento simples reutiliza a etapa de nitidez do FSR e dos filtros avançados. Linha Clara e Pulso de Cor adicionam o contraste local do vídeo de entrada na própria passagem de ampliação, inclusive em TV QHD. A proteção de fluidez pode suspender o ajuste durante a sessão sem apagar a preferência. A fluidez com o ajuste ativo na TCL P755 depende de validação física.

## Protótipo de apresentação direta

O Laboratório de imagem no catálogo oferece uma comparação fora da partida. O mesmo clipe AVC 1080p60 passa pelo renderer WebRTC original, por MediaCodec diretamente na SurfaceView e pela nitidez simples a 100%, todos com superfície 1080p. FSR 1.0.2 (intensidade 50%), Linha Clara e Pulso de Cor (100%) são comparados com saída 1440p. Duas passagens em ordem inversa usam o mesmo decoder. A leitura de um marcador mede a idade observada do quadro até PixelCopy e o PSNR usa um quadro de referência. A medição de CPU ocorre em outro trecho, sem cópias. Os tempos não medem o painel nem a resposta do controle. A leitura do marcador nas duas bordas detecta inversão vertical. O resultado sinaliza a orientação observada e compara a imagem na orientação exibida. A saída direta em partidas Xbox e o desempenho na TV física permanecem a validar.

## Perfis Linha Clara e Pulso de Cor

- Na variante adaptativa fora da TV, com orçamento completo, o shader reutiliza o centro e os quatro vizinhos para realçar traços com resíduo moderado e vizinhos opostos semelhantes. O ganho de cor do Pulso de Cor acompanha a mesma máscara e a margem RGB. A variante compacta e a recuperação após recusa do driver usam o cálculo anterior. O teste GLES compara as duas variantes em linhas, textura, ruído, texto sintético, fundos e bordas saturadas.
- Os perfis usam ampliação espacial em uma passagem na GPU com filtros de nove amostras calibrados para 4:3, 3:2 e 2:1 de ampliação. Para outras proporções ou drivers que recusam o filtro calibrado, usam um ajuste adaptativo mais leve. Pulso de Cor aplica também nitidez, contraste e saturação com proteção ligada aos limites dos canais RGB.
- A revisão 0.50.2 muda as posições das amostras e os coeficientes para 3:2 e 2:1. A interpolação bilinear da GPU amplia a área coberta por cada amostra e permite manter nove leituras. O programa de GPU é especializado para a proporção ativa e a seleção é refeita quando as dimensões mudam. A validação gráfica cobre posições fracionárias, bordas e preservação de cores planas.
- Em Android TV, uma entrada de 1920×1080 com saída efetiva de 2560×1440 usa quatro amostras bilineares calibradas. Pulso de Cor também consulta o pixel original para ajustar o detalhe. Com a proteção de fluidez habilitada, uma queda sustentada pode trocar para interpolação leve na mesma resolução antes de reduzir o buffer. A recusa do programa calibrado pelo driver também aciona o filtro leve. O diagnóstico identifica a etapa ativa. A saída QHD manual em TVs com orçamento de memória restrito exige espaço suficiente para os buffers e processamento em uma passagem. A cadência de uma partida na TCL P755 ainda precisa de validação física.
- O seletor reaproveita a preferência de método de imagem existente. A intensidade de 0% restaura a escala padrão e o modo Compatibilidade desativa os dois perfis. A mesma proteção de fluidez e a mesma comparação de imagem do menu se aplicam aos novos perfis. A estabilidade e a cadência em aparelhos físicos precisam de medição durante partidas.

## Rodada 1 de estabilidade após a v0.50.0

- A branch `feat/round-1-stability` parte de `v0.50.0`. O painel de abertura usa os marcos de `PlaybackTimeline`, registra a origem de lançamento e permite copiar ou exportar JSON sem credenciais nem mensagens brutas do serviço. A negociação sinaliza a falha antes de aguardar a limpeza da alocação.
- Uma falha transitória de ICE ou de canal pode iniciar uma tentativa automática por sessão. A tentativa reutiliza a alocação Xbox e passa pela recarga de transporte existente. Cancelamento, retorno manual e estados terminais continuam separados. Para um erro identificado de codec ou renderização, a compatibilidade aplica H.264 Baseline em 720p na próxima abertura do mesmo jogo.
- O giroscópio permite fixar a fonte ou usar seleção automática, ajustar ambos os eixos e calibrar em repouso. A calibração fica no aparelho e é associada ao sensor. A tela de teste acompanha reconexões do controle e só anuncia a fonte ativa após a primeira amostra.
- A rodada é validada com testes JVM, sinalização simulada e capturas nativas. A abertura do título no Xbox Cloud Gaming e a troca de controles com sensores físicos precisam de verificação em jogo. Nenhum novo APK do aplicativo foi empacotado nesta rodada.

## Rodada 2 de HUD e Remote Play

- A branch `feat/round-2` parte da rodada 1. **HUD › Biblioteca de HUDs** duplica o layout virtual do jogo, oferece uma galeria de layouts do aplicativo e usa o seletor de arquivos Android para importar e exportar JSON versionado. A prévia usa a geometria e o desenho do HUD em jogo. Aplicar grava uma cópia anterior por título, disponível para restauração.
- **Reprodução remota › Perfil do console** guarda resolução, teto de bitrate e opção de microfone por console e conta. A sessão usa o fluxo Home existente. Quando habilitado, o microfone começa mudo e depende de o Xbox confirmar o canal de voz antes da ativação manual.
- O diagnóstico guarda por console o tipo da última rota de vídeo observada, o RTT quando disponível e o horário. A classificação usa o par selecionado pelo WebRTC e os prefixos da rede ativa para reconhecer uma conexão local. Endereços e identificadores de rede não são gravados.
- **Conectar em espera** usa a autorização e a sessão Home já existentes. A reação do HDMI-CEC, o áudio de grupo nos dois sentidos e a transferência de HUD entre aparelhos físicos precisam de validação com Xbox, TV e Android reais.

## Rodada 3 de captura e modo retrato

- A branch `feat/round-3` parte da rodada 2. **Capturar imagem** salva em PNG um quadro original decodificado ou o vídeo exibido com o tratamento atual. A imagem contém somente o vídeo. Android 10 ou superior usa `Pictures/xCLOUD`. As versões anteriores usam o seletor de arquivos.
- **Gravação da partida** usa um encoder H.264 de hardware em até 720p e 30 FPS, com AAC quando há PCM disponível no fluxo de reprodução WebRTC. A gravação usa a imagem original e finaliza ao sair da partida, ao entrar no miniplayer ou ao recarregar a transmissão. O MP4 é salvo em `Movies/xCLOUD` ou pelo seletor de arquivos.
- **Orientação da partida** alterna entre retrato e paisagem no celular ou tablet. Retrato mantém a proporção original do vídeo e coloca o HUD abaixo. As duas orientações guardam posições e versões anteriores por jogo e compartilham a biblioteca. Sair do miniplayer reaplica a orientação da partida.
- O encoder, a sincronização de áudio, a fluidez durante gravação e as transições com PiP ainda precisam de validação em aparelhos físicos.

## Rodada 4 de atualização, geração de quadros e presença na inicial

- A branch `feat/round-4` parte da rodada 3. **Configurações › Ajuda e diagnóstico › Verificar atualização** consulta a release estável do GitHub. A comparação é numérica. O botão abre o endereço oficial do APK quando o arquivo correspondente à release está publicado. A instalação fica com o Android.
- O **Laboratório de imagem** tem um teste opt-in de 60 → até 120 FPS. Ele exige apresentação automática, tela operando a pelo menos 120 Hz, GLES 3 e cadência estável de quadros distintos. Usa o interpolador atual com prazo menor. Economia de energia, aquecimento, queda de cadência de desenho, tela em modo incompatível e comparação podem suspender o processamento. Os testes locais verificam ordem e prazo de submissão. Fluidez, atraso e temperatura precisam de medição em aparelho físico.
- No Renderizador Nativo, **60 → limite da tela** requer apresentação automática e vídeo a 60 FPS com quadros distintos. Com ajuste de tela, a janela pede o modo útil mais rápido na resolução física atual. O interpolador usa a taxa efetivamente concedida, até 120 FPS, e mantém os originais quando ela cai a 60 Hz. Em 90 Hz, calcula um intermediário a cada dois pares elegíveis. A Saída direta permanece fora desse caminho.
- No modo de limite da tela, o custo da GPU reduz a carga e descarta intermediários atrasados sem desativar a geração por desempenho. A taxa efetiva considera tanto o modo físico quanto o limite informado ao app. Na entrada nominal de 60 FPS, cinco intervalos consecutivos de quadros distintos confirmam a cadência. O tempo entre quadros determina quantos intermediários cabem na meta.
- O interpolador pode iniciar em espera e retomar depois que a tela, a janela, a economia de energia ou o estado térmico do Android permitirem. O nível MODERATE ou superior suspende a síntese. A retomada reconstrói o histórico de movimento. Uma escolha que exige outro interpolador passa a valer na próxima partida. O JSON aceita os campos opcionais `sourceFps` (modo de entrada) e `thermalStatus` (nível Android de 0 a 6). Validar em aparelho físico as mudanças de modo, de temperatura e de cadência.
- Os programas de textura de entrada e de quadros gerados são mantidos separadamente no contexto EGL. O caminho de 30 FPS aceita um intervalo curto de 18 a 20 ms após um atraso compensado se o par somar de 62 a 71 ms. O teste de movimento preserva imagens estáticas e ruído esparso. Trocar o perfil de imagem mantém a geração já habilitada.
- Para 30 → 60, o agendamento do original considera a conclusão da síntese e limita a retenção a 21 ms no caminho de 30 FPS nativos. O JSON em `health.samples[].frameGeneration` separa a taxa da tela, a meta de interpolação e os contadores do transporte da meta base do vídeo. Validar cadência, artefatos e latência em aparelhos físicos com 60, 90 e 120 Hz. Envios ao EGL não medem a apresentação física.
- O cliente usa o decoder de hardware pelo WebRTC e já inclui fallback por software. Em **Avançado**, o decoder H.264 alternativo pode testar outro componente de hardware em modo Adaptativo. Antes de integrar outro motor, comparar esses caminhos em TV e TV Box no mesmo jogo, rede e resolução. Registrar o primeiro quadro, a estabilidade, o componente efetivo e a recuperação após congelamento.
- Em **Voltar a jogar**, o cartão selecionado usa a presença do Xbox para exibir quem está online no jogo correspondente. A inicial e a ficha reaproveitam a consulta recente pelo ID do título. O painel da inicial encerra a consulta ao perder foco ou sair da seção. A presença fica em memória no catálogo da conta.

## Guia adicional de temas e compilação

Leia também `CODEX_THEME_BUILD_CONTEXT.md`. Ele documenta a arquitetura nativa dos Xbox, os limites dos protótipos PS4/PS5, a integração HTML posterior, a restauração da base e o processo de build/assinatura. O adiamento abaixo descreve o escopo da entrega original de navegação; consulte o pedido atual do usuário antes de iniciar outro trabalho de temas.

## Objetivo atual e limites

O Remote Play está em desenvolvimento na branch `feat/remote-play`, criada a partir de `feat/quick-settings-navigation` em `ef56126`. Consulte a seção “Remote Play experimental” ao final para os pontos de integração e o roteiro de validação.

Manter a navegação simplificada e os atalhos nativos da partida. O usuário retomou PS4/PS5 e pediu seguir `CODEX_THEME_BUILD_CONTEXT.md`, usando as simulações apenas como referência visual e a arquitetura nativa dos Xbox. `html-ps4-home.jpg` e `html-ps5-home.jpg` orientam a composição da home. Fotos reais continuam como apoio dos painéis. Priorizar a composição dos consoles em home, fila, transições e painéis internos. Não recuperar a integração HTML/WebView descartada.

O usuário prefere execução autônoma, comunicação em português e conclusões baseadas em evidência. Não pedir novamente autorização para ações já incluídas no pedido. Não dizer que um problema foi resolvido em aparelho real apenas porque testes locais passaram.

## Estado do projeto

- Cliente Android nativo de Xbox Cloud Gaming, Kotlin, Activity/Views nativas, WebRTC M137. Android mínimo API 24; compatibilidade Android 10 e TV é importante.
- Repositório: `Ricardex742/xCloudNative`.
- Última release pública confirmada: **v0.50.0**. O README descreve os recursos atuais do aplicativo.
- Esta implementação está na branch `feat/quick-settings-navigation`, baseada em `fix/primary-controller-startup-order` (`2482b45e35c5c89acf70d274e0544c1b8a1ffb05`). Inclui, portanto, a correção experimental de ordem dos controles descrita abaixo.
- Versão no código desta branch **0.40.16-network-indicator**, versionCode **111**, usando a identidade de atualização existente.
- Não presumir que a branch foi publicada ou que há release nova: conferir `git status`, remotos e releases no ambiente atual.

## Implementação da navegação

Arquivos principais:

- `ui/dashboard/GameMenuPanel.kt` define os atalhos da sessão ativa e a confirmação de saída. `ui/dashboard/GameShortcutBar.kt` apresenta essas ações em uma barra horizontal quando aberta pela seta no celular. A TV e os atalhos físicos continuam usando os painéis do tema. As configurações da próxima partida ficam no catálogo.
- `ui/dashboard/PlaybackSettingsPanel.kt`: seis categorias: Vídeo e conexão; Controles e toque; Áudio e microfone; Aparência e temas; Conta e amigos; Ajuda e diagnóstico. A página de vídeo usa abas para imagem/tela, rede/sessão e avançado, evitando duas árvores duplicadas.
- `ui/dashboard/ConsoleDialogs.kt`: X no cabeçalho fecha diretamente, sem chamar callbacks de Voltar. Voltar/B retorna ao pai. Restaura foco do item ao retornar a menus. Segurar X do controle limpa somente o campo de pesquisa, sem enviar a busca.
- `ui/GameTouchView.kt`: o acesso ao menu é uma seta nativa em um círculo pequeno, com nome acessível e alvo de 48×48 dp. Fica fora do recorte e aparece também com toque nativo ou HUD oculto. Preservar solturas de contatos e botões ao abrir menus e durante edição.
- `ui/dashboard/SessionOptionsPanel.kt` e `settings/SessionOptions.kt`: seletor Este jogo/Padrão das partidas no mesmo painel, indicação de herança por campo e suporte a `zh-CN` no idioma **do jogo**, separado do idioma da interface.
- `ui/MainActivity.kt`: liga os painéis ao jogo ativo, aplica alterações que podem mudar ao vivo e mantém marcações de próxima sessão. Ações de substituir catálogo/trocar conta ficam indisponíveis dentro da partida.
- `QuickSettingsNavigationTest.kt`, `SessionOptionsTest.kt` e testes de UI existentes cobrem navegação e persistência. As capturas geradas usam dados de demonstração em `app/build/reports/navigation`.

Não copiar cegamente o painel de referência: ele usa alguns ícones sem texto, mas nossa navegação precisa funcionar com toque, D-pad, controle físico e acessibilidade.

### Idioma do jogo e herança

O comentário sobre ausência de chinês simplificado era sobre idioma **solicitado ao jogo**, não sobre menus do app. A interface já tinha chinês simplificado. A lista de sessão não tinha `zh-CN` e a normalização substituía códigos fora da lista por `pt-BR`.

O relato de idioma voltando ao padrão não foi reproduzido para um idioma válido: inglês permaneceu salvo após mudar bitrate/região e recriar a Activity. Foi reproduzida uma confusão de escopo: alterar só o bitrate de um jogo salvava também idioma e região em um snapshot completo. Depois, mudar o padrão geral não afetava esse jogo.

A implementação nova salva exceções **por campo** na UI, sem apagar snapshots antigos. Esses snapshots continuam sendo exceções explícitas; o usuário pode retornar cada campo à herança ou restaurar os três. A API `save` completa foi mantida para compatibilidade. Contas e jogos continuam separados. Não apagar preferências antigas automaticamente nem inferir que uma escolha explícita era acidental.

Idioma, região e teto de bitrate são pedidos ao serviço para a **próxima sessão**. O jogo pode ignorar a solicitação de idioma e usar opções próprias. Resolução, codec, FPS solicitados e dados efetivamente recebidos também devem continuar distinguidos.

### Botão Xbox

Menu local, lista de amigos e guia remoto Xbox são funções diferentes. O renderer nativo sozinho não prova que o guia é impossível. O protocolo de controle já mapeia `KEYCODE_BUTTON_MODE` para o bit Nexus (`2`).

O atalho experimental envia pressionamento/soltura explicitamente pelo input da sessão, com proteção contra troca de geração/cliente. **Não está confirmado que todas as sessões abram o guia ou ofereçam convites, notificações e parties.** Não anunciar esses recursos como implementados. Nunca enviar botões de jogo automaticamente para esconder falhas de inicialização.

## Genshin: pendência independente dos menus

Os testes pessoais que motivaram o trabalho ocorreram em aparelhos Samsung/Android 16 e LG LM-K200/Android 10, com perfis diferentes de vídeo e rede. O problema mais reproduzido foi a inicialização do Genshin sem interação:

- No cliente oficial e no XStreaming, o jogo abre sem tocar. Outro jogo com toque nativo também abriu sem tocar no nosso cliente.
- No nosso cliente, toque nativo frequentemente precisava de interação logo na entrada. Controle virtual teve resultados variáveis: houve sucesso sem tocar e falhas em outras tentativas.
- Algumas sessões continuam ativas, mas ficam na capa/logotipo ou carregamento. FPS do decoder perto de 60 e bitrate muito baixo não provam que o jogo avançou: uma imagem estática pode continuar recebendo quadros.
- Em falhas rápidas, o trace passou de `Active/true` para `Closed/true` e `Closed/false` aproximadamente 2–2,5 s após o início; cerca de um segundo depois veio `KickForClosedGame`. Os canais estavam abertos no primeiro diagnóstico. Isso ajuda a distinguir encerramento informado pelo serviço de fechamento local de canais, mas **não identifica sozinho a causa do fechamento do título**.
- `TITLE_ACTIVATION/CONFIRMED` confirma uma etapa do protocolo, não que o jogo chegou a uma tela jogável.
- Pacotes neutros de manutenção, inicialização do slot de toque e remoção/adição de gamepad com atraso de cerca de 500 ms não resolveram consistentemente. Não repetir esses experimentos como se fossem correções comprovadas.
- A classificação das mensagens de touch controls e o comportamento de respostas automáticas foram investigados nas versões 0.37.x. Uma melhora em uma tentativa não foi confirmação suficiente nas seguintes.
- Algumas tentativas também apresentaram `ICE_FAILED` e `KEEPALIVE/TIMEOUT`; são observações de transporte diferentes do encerramento rápido `KickForClosedGame`.

Comparar a implementação do XStreaming é autorizado pelo pedido anterior, mas não afirmar equivalência sem examinar a sequência real de handshake/input/mensagens. Preservar diagnósticos e falhas explícitas. A entrega de navegação não pretende resolver essa inicialização.

## Fila após trocar o modo de controle

Outro relato: terminar uma partida, mudar HUD/toque nativo nas configurações e iniciar outra podia deixar a tela **Aguardando uma vaga**, estimativa **menos de 1 min**, sem avançar. Sair e entrar novamente na fila permitia tentar de novo. É na partida seguinte, não uma troca dentro do jogo.

A causa ainda não foi confirmada. Examinar encerramento da alocação anterior, cancelamento das tarefas e estado de sessão/polling. Estimativa de fila não é prazo garantido. Não implementar reinício automático que perca a posição ou trate todos os casos demorados como erro. Preservar a escolha de controle e distinguir sessão anterior, nova fila e transporte.

## Call of Duty: controle físico e ordem dos slots

Relato separado: controle físico funcionava nos menus e em outros jogos, mas não em Call of Duty; recarregar transmissão fazia funcionar. Havia um GameSir e um controle remoto Bluetooth; slots virtuais não devem ser contados automaticamente como quatro controles físicos reais.

Foi identificada uma diferença concreta entre primeira conexão e reload: controles secundários podiam ser anunciados enquanto o primário ainda estava em remoção/reinserção inicial. A correção experimental de base introduz uma barreira para registrar o primário antes dos secundários:

- `webrtc/GamepadConnections.kt`: gate do primário e registro pendente ordenado.
- `webrtc/XCloudWebRtcClient.kt`: anúncios secundários aguardam o registro primário antes do pump.
- Trace `GAMEPAD_ORDER` para observar a sequência aceita.

APK de teste anterior: `0.38.1-input-order`, versionCode 90. **A confirmação final do usuário na TV ainda estava pendente.** Evitar alterar essa ordem ao implementar atalhos. Não confundir o botão Xbox acionado pelo usuário com input automático durante a inicialização.

## Recursos já acrescentados antes desta etapa

- Tempo restante consultado no Xbox, incluindo ilimitado; não inferir ilimitado apenas por assinatura Ultimate. HTTP 400 de playtime foi observado nas versões anteriores; resultados posteriores confirmaram ilimitado.
- Selos de assinatura e saldo adaptados aos temas existentes. Estatísticas podem incluir saldo de nuvem; consulta a cada cinco minutos enquanto estão visíveis. Não é contagem regressiva local garantida.
- HUD por jogo, ocultação automática opcional (desativada por padrão), retorno sem apertar um comando, toque nativo quando negociado e seleção de modo para a próxima partida.
- Amigos: presença e atividade, com abertura do título em **sessão própria**. Entrar na mesma partida/grupo do amigo ainda não está implementado.
- Atalhos por jogo no launcher, pin quando suportado e APK de atalho para ambientes que exigem instalação.
- Quinze idiomas/regiões da interface com recursos offline. Manter as traduções completas e os placeholders consistentes.
- Temas Xbox e personalização preservados. PS4/PS5 usam cenas próprias, Kotlin, Views e Canvas; incluem variantes noturnas. Os protótipos HTML continuam como referências externas ao APK.

## Temas PlayStation nativos

- As cenas `PS4` e `PS5` são acrescentadas ao enum existente; as preferências anteriores continuam por nome. `PS4_NIGHT` e `PS5_NIGHT` reaproveitam a geometria com paletas próprias.
- O catálogo permanece no mesmo `RecyclerView`, adaptador, IDs estáveis e serviços. A biblioteca nativa permite acessar todas as categorias. As opções ao lado de Jogar no PS5 abrem os grupos de controles e vídeo já existentes, sem outra árvore de configurações.
- A geometria da faixa PS5 deve ser recalculada quando o catálogo assíncrono muda de tamanho, inclusive ao limpar/pesquisar; a biblioteca acompanha a faixa sem depender de girar/redimensionar a tela. Os testes aguardam o worker real e a devolução do foco antes de enviar D-pad após retomar.
- Fundos usam `ConsoleScenePainter`/`ConsoleThemeBackdrop` e a política de movimento/ciclo de vida existente. Arte usa o cache, limites e cancelamento de `PosterLoader`. Não criar WebView, cache ou decoder próprios para os temas.
- Painéis usam `ConsolePanelSkin` em todos os níveis. A fila mantém estimativa e etapas do serviço; as transições mostram estados reais. O menu da partida segue nativo: guia lateral PS4 e centro inferior PS5; fechar não encerra e desconectar exige confirmação.
- Corrigido um ramo inalcançável da tentativa nativa anterior: o cartão PlayStation era sobrescrito por `bindConsole` e acabava usando o cartão genérico. A rotina própria deve ser aplicada dentro do binding de console. Manter as verificações de geometria e de restauração exata do tema Verde.
- Testes `NativePlayStationSurfacesTest` cobrem TV, celular, retrato, 48 dp, fila sem arte, transições, grupos de ajustes, níveis profundos nos 15 idiomas, foco, navegação rápida e pausa do fundo sem rebind do catálogo. Os menus da partida são exercitados em celulares de alta densidade, nas duas orientações; HUD, X, Voltar e botões de retomar/encerrar devem permanecer acessíveis. Menu/Start na home abre os ajustes; o perfil tem seu painel próprio.
- Não há aparelho acessível por ADB neste ambiente; o usuário também não conhece um disponível. Frame time/jank, memória e interação física na TV/celular continuam pendentes. Não tratar testes JVM nem capturas nativas como essa confirmação.
- Fotos usadas para composição: [home PS4](https://www.gamesradar.com/ps4-external-hard-drive-transfer-games/), [ajustes PS4](https://www.techsolutions.support.com/how-to/how-to-fix-video-issues-on-a-playstation-4-10745), [home e centro PS5, PlayStation Blog](https://blog.de.playstation.com/2021/01/11/playstation-5-tipps-und-tricks-zum-control-center/) e [ajustes PS5](https://www.tomsguide.com/how-to/how-to-enable-120hz-on-ps5). Após os prints enviados pelo usuário, a home PS4 usa marca à esquerda, abas de catálogo, faixa de capas e título abaixo; a PS5 usa destaque e três cartões inferiores. Os cartões abrem grupos existentes e mostram somente plano/quota reais, com indisponível/consultando/ilimitado distintos. Ajustes usam listas nativas em tela cheia, ícones e separadores. As fotos são referências externas, sem inclusão no APK. Não afirmar fidelidade pixel a pixel sem comparação equivalente de conteúdo, resolução e fonte.
- Referências oficiais adicionais: [guia PS4, área de conteúdo e funções](https://www.playstation.com/content/dam/global_pdc/en/corporate/support/manuals/ps4-docs/cuh-2202ab-cuh-2208ab-cuh-2216a/EN_PS4_CUH-2216AB_QSG_Web.pdf) e [apresentação da interface PS5](https://blog.playstation.com/2020/10/15/first-look-playstation-5s-next-generation-user-experience/). Os temas não implementam serviços PSN.

## Revisão de desempenho anterior

Uma revisão de cerca de 197 arquivos de produção identificou oportunidades a medir antes de mudanças amplas: cancelamento durante leitura do corpo HTTP, limites de JSON, tamanho das bibliotecas nativas/ABIs, escrita de preferências no input, reutilização de serviços, alocações na thread de input e decomposição da Activity. Não foi autorizada uma reescrita geral indiscriminada nem foram implementadas todas essas sugestões.

Manter o app leve: evitar WebViews novos, bibliotecas de interface adicionais ou efeitos pesados para atalhos. Preservar o caminho de input separado da renderização. Testes de desempenho locais são evidência do cenário medido, não prova de latência física.

## Verificação e entrega em outro ambiente

- Ferramentas esperadas: JDK 21, Gradle 8.7, Android SDK 34. O fluxo de CI está em `.github/workflows/build-apk.yml`.
- Executar `python3 scripts/verify_translations.py`, os testes em `scripts/tests`, `:app:testDebugUnitTest`, `:app:lintDebug` e verificações de shader quando pertinentes.
- Examinar as capturas novas em TV, celular paisagem e retrato, incluindo temas claros e foco de controle. Back e X têm semânticas diferentes.
- Para APK instalável como atualização, usar a assinatura permanente preparada por `scripts/prepare_signing.py`, com o segredo autorizado do ambiente/CI. O SHA-256 esperado do certificado está em `signing/certificate-sha256.txt`. **Não gerar uma chave temporária nem remover a validação para contornar falta de acesso.**
- Não publicar gravações, diagnósticos pessoais ou esteiras privadas de pesquisa. README documenta funções e caminhos atuais, não conversas pessoais.
- Conferir ao final os testes realmente executados e o estado da branch. Este arquivo não substitui os resultados atuais nem confirma publicação remota.

## Build de teste nativo conferido

Referência anterior da versão 0.40.0/código 95; este artefato antecede a revisão de celular descrita abaixo.

- Branch: `feat/quick-settings-navigation`; código compilado: `1921c6df4e7c6810b72f0860b5ba4a8b9883a93c`. As atualizações posteriores de contexto/prévias não alteram esse código do aplicativo.
- [Build 44229022903](https://github.com/Ricardex742/xCloudNative/actions/runs/44229022903): concluído com sucesso e `headSha` conferido. **817 testes JVM**, zero falhas/erros/ignorados; lint, traduções, proteção da assinatura e verificações de filtros/reconstrução/laboratório aprovados no workflow existente, sem alterações nele.
- APK efetivamente baixado e verificado: `com.xcloud.tclnative`, **0.40.0-native-ps**, código **95**, mínimo Android API **24**. A identidade de atualização permanente foi confirmada criptograficamente.
- Certificado SHA-256: `efd33d9a3122ab5df2a7f0932e80b8fb51449bb1d3206fddc300b2766db73107`.
- APK SHA-256: `eb4f4a57cb47890831c9a8fe0ac98108f6dc2b94edcf694d0ac34cf073cc6ce0`.
- [Download do artefato](https://github.com/Ricardex742/xCloudNative/actions/runs/44229022903/artifacts/14395265788): ZIP com APK, SHA-256 e metadata. O digest do ZIP também foi comparado ao informado pelo GitHub.
- As quatro prévias PlayStation do README foram extraídas das capturas Android nativas desse build, com catálogo/perfil de demonstração; não são os prints HTML enviados como referência.
- Validação em TV/celular real continua **pendente**: não há dispositivo conectado por ADB. Testes JVM, capturas e contadores de invalidação/rebind não medem jank, memória nem latência física no aparelho. Este APK é de teste na feature branch; não foi incorporado à main nem publicado como release.

## Revisão nativa da área útil em celular

Esta seção registra a revisão anterior, entregue no código 96. A composição em paisagem foi corrigida novamente na seção “Composição dos consoles e janelas imersivas”, abaixo; não recuperar o layout separado de celular como padrão.

- A Activity continua declarada somente em paisagem no manifesto. Capturas históricas em retrato são testes extras de componentes, não um modo oferecido pelo app.
- PS4/PS5 usam dp/sp em celulares (menor dimensão abaixo de 600 dp, excluindo TV). A composição de referência continua no caminho de TV. `ConsoleLayout.kt` centraliza ajuste limitado do texto, incluindo fallback API 24/25, sem trabalho por quadro.
- “Todos os jogos” tem aba própria e abre diretamente o catálogo completo. “Biblioteca” mantém o seletor das demais categorias; recentes e favoritos continuam separados. Preservar os IDs e a seleção do adaptador compartilhado.
- Título principal, legenda da capa e identificação da plataforma têm áreas separadas. Fila e transições reservam o espaço dos textos finais; os painéis permitem rótulos maiores e mantêm alvos de 48 dp. A decoração de um painel não deve ultrapassar seus limites.
- O X físico fecha os painéis do contexto, assim como o × do cabeçalho; a pesquisa mantém a exceção já existente de segurar X para limpar o campo. B/Voltar continua retornando um nível, com foco da categoria restaurado após processar o evento nativo de cancelamento.
- `PlayStationPhoneReviewTest` gera capturas Android/Robolectric em paisagem a 1280×720, 1520×720 e 2400×1080, com densidades reais de teste e áreas úteis menores simulando barras/recortes. Exercita os quatro temas, home, favoritos, busca, perfil, seis grupos de ajustes, níveis profundos, fila, preparação, saída e retorno; verifica também fonte ampliada, 15 idiomas, catálogo completo, toque, D-pad, A/Enter, B, X, contraste com arte clara e carregamento limitado de imagens. As barras e o recorte são simulados; isso não é captura de um aparelho físico.
- Cache, paralelismo limitado, cancelamento de imagens e pausa do fundo durante gameplay/ocultação permanecem nos componentes compartilhados. Não foram acrescentados WebView, bibliotecas de interface, decoder ou novos workflows. O workflow existente recebeu os ajustes de recursos e download descritos abaixo.
- Sem aparelho ADB nem aceleração de emulador neste ambiente. Medições de jank/frame time, consumo de memória e uso real do controle continuam pendentes; os testes automatizados não confirmam fluidez física nem resolvem as pendências de Genshin, fila ao trocar controles ou ordem do controle no CoD.

- A faixa vazia do PS5 reserva largura para a mensagem de busca sem resultados. Jogar/favoritar ficam ocultos sem seleção e reaparecem quando chegam resultados; o adaptador invalida a geometria de ambas as cenas PlayStation após mudanças assíncronas de tamanho. Os testes cobrem os estados vazio, preenchido e retorno.
- Nos celulares, os pedidos de capas usam o tamanho da capa selecionada exibida; mantêm a política compartilhada de cache e cancelamento. Os atalhos de recentes e biblioteca têm descrições acessíveis diferentes.

- A execução completa no CI exige limitar a retenção dos gráficos/sandboxes do Robolectric: processo de testes único, heap de 1 GiB, renovado a cada oito classes, com liberação explícita do Canvas das capturas. Kotlin compila no processo do Gradle no workflow. São limites do processo de build/teste; a política de memória do Android não foi aumentada. Assinatura, testes, lint e verificações de filtros permanecem obrigatórios.

## Build da revisão de celular conferido

- Branch: `feat/quick-settings-navigation`; código compilado: `410da834db94b3af9a30c5438c2efee6af686da3`. Atualizações posteriores somente de documentação não alteram o APK identificado aqui.
- [Build 44320037015](https://github.com/Ricardex742/xCloudNative/actions/runs/44320037015): sucesso, com SHA de origem conferido. **822 testes JVM**, zero falhas/erros/ignorados; lint, traduções, proteção da assinatura e os cinco verificadores de filtros/reconstrução/laboratório aprovados.
- [Download do artefato](https://github.com/Ricardex742/xCloudNative/actions/runs/44320037015/artifacts/14435206827): ZIP com APK, SHA-256 e metadata. APK efetivamente baixado: `com.xcloud.tclnative`, **0.40.1-theme-review**, código **96**, mínimo API **24**, ARM32/ARM64. O código anterior distribuído era 95.
- Assinatura permanente confirmada novamente no arquivo baixado; certificado SHA-256: `efd33d9a3122ab5df2a7f0932e80b8fb51449bb1d3206fddc300b2766db73107`.
- APK SHA-256: `1e0d33f56b1625869ac8662bfdd95cd11e65469bb5b125655ccc4b67f4a7fdf5`. ZIP SHA-256: `501210826d7bc2e0e861246ae379efd98729423ef1b3faddf21e2a95ab0b025a`, comparado ao digest informado pelo GitHub.
- Capturas Android nativas foram abertas e inspecionadas durante as correções e novamente nos relatórios do build final. A matriz nova gera 440 capturas em quatro temas e quatro áreas úteis de celular em paisagem, com barras/recorte simulados. Inclui títulos longos, catálogo vazio, ajustes, fila e menu da partida. Nenhum HTML de tema integra o APK.
- O workflow existente limita os processos de compilação/teste e baixa dependências GPU por mirrors HTTPS oficiais do Ubuntu, com chave padrão e prazos limitados. As verificações de shader e assinatura não foram removidas.
- Sem dispositivo ADB ou aceleração de emulador disponíveis. Desempenho, memória e controle físico no aparelho continuam pendentes; não tratar os resultados acima como confirmação dessas medições. APK de teste da feature branch, sem merge na main ou release pública.

## Composição dos consoles e janelas imersivas

- Foram comparados os caminhos das sete paletas simples e dos seis dashboards Xbox: grade genérica; lista/esfera Original; painéis Blades; faixa NXE; mosaico Metro; destaque One; catálogo e atalhos Series. Todos usam os mesmos modelos, Views, adaptador, carregamento de arte e ciclo de sessão. A identidade visual pertence à cena e não deve criar outro mecanismo de catálogo/configurações.
- PS4/PS5 em paisagem usam a mesma abordagem de composição de referência 1280×720 dos Xbox. A densidade Android não deve trocar a home por outra disposição: PS4 mantém Iniciar na capa selecionada, título e plataforma abaixo; PS5 mantém destaque, descrição e Jogar à esquerda, e três cartões inferiores. “Todos os jogos” continua separado de Biblioteca. As referências são os dois prints e protótipos fornecidos; adaptações em retrato permanecem apenas como cobertura extra de componentes.
- `ConsoleHitTargets` amplia a região de toque de controles compactos sem aumentar seu desenho; a escolha nas margens sobrepostas usa o controle mais próximo. Encaminha as margens antes do `ScrollView`, preservando a prioridade de outro controle visível sob o toque. O foco é obtido em DOWN: um `TextView` focável em modo de toque podia consumir o primeiro UP somente para obter foco, sem acionar o botão. O teste da margem do X usa um gesto nativo e verifica o fechamento no primeiro toque. A delegação é retirada ao voltar a outros temas; cliques, cancelamento e acessibilidade continuam nas Views reais.
- A fila PlayStation usa o mesmo canvas de referência: arte, estimativa/etapas reais, confirmação, atualização, cancelar e nota. O bloco opaco foi removido; as etapas usam linhas discretas. Cancelar mantém sua área de toque, com desenho menor. Isso não resolve a pendência independente de fila após trocar controles.
- Ajustes, seletores, amigos e menus profundos passam pelo mesmo `ConsoleDialog`/`ConsolePanelSkin`: azul do protótipo PS4, superfícies escuras sóbrias PS5, texto e linhas proporcionais. A lista e o guia PS4 são compactos, com regiões ampliadas de toque; seis categorias devem caber na área de celular em português. Traduções maiores continuam podendo rolar, com indicador visível. X, B/Voltar, ações e restauração de foco preservam as semânticas existentes.
- `ui/ImmersiveWindow.kt` aplica modo imersivo na Activity e em todas as janelas próprias, incluindo login: antes/depois de mostrar e quando recuperam foco. API 30+ usa também `WindowInsetsController`; API 24–29 mantém fullscreen/hide-navigation/immersive-sticky. Abrir um painel não deve revelar as barras do Android. Gestos de borda continuam sob controle do sistema, com barras transitórias.
- `ConsoleFidelityReviewTest` acrescenta comparação de todos os temas em paisagem, usando arte de demonstração dos protótipos somente nos recursos de teste. Gera home, ajustes, níveis internos e fila/menus PlayStation; verifica seis categorias visíveis, composição das ações, tamanho do círculo e toque no menu. Inclui testes de imersão em API 28/30/34. `PlayStationPhoneReviewTest` inclui também uma área imersiva 1280×600 com recorte lateral simulado. A inspeção de imagens continua obrigatória além das asserções.
- Não foram acrescentados bibliotecas de UI, WebView de tema, decoder, cache ou timers decorativos. Limites de arte e pausa durante gameplay/ocultação continuam compartilhados. Não há dispositivo ADB ou KVM neste ambiente; validação física e medições de desempenho permanecem pendentes.

## Build da composição e imersão conferido

- Branch: `feat/quick-settings-navigation`; fonte compilada: `3302564d4b9da35858e8fe131e1629c9118d7037`. Atualizações posteriores somente de documentação não alteram este APK.
- [Build 44361124859](https://github.com/Ricardex742/xCloudNative/actions/runs/44361124859): sucesso, SHA e branch conferidos. **828 testes JVM**, zero falhas/erros/ignorados nos XMLs baixados; lint, 15 idiomas, oito testes de proteção da assinatura e os cinco verificadores de filtros/reconstrução/laboratório aprovados.
- [Download do artefato](https://github.com/Ricardex742/xCloudNative/actions/runs/44361124859/artifacts/14455856933): ZIP com APK, SHA-256 e metadata. Arquivo efetivamente baixado: `com.xcloud.tclnative`, **0.40.2-console-layout**, código **97**, mínimo API **24**, target **34**, ARM32 e ARM64, 60.318.511 bytes. Código superior ao 96 anteriormente distribuído.
- A assinatura permanente foi conferida novamente no APK baixado; certificado SHA-256: `efd33d9a3122ab5df2a7f0932e80b8fb51449bb1d3206fddc300b2766db73107`.
- APK SHA-256: `28a81b09c8a1f7732cd16ee2419b508a4a00e59aa84e3e31aa096008eb380135`. ZIP SHA-256: `943220b20882d7d1162077ebb8ae4aee082634fa9cad46d035fe001ed1bc7c17`, comparado ao digest informado pelo GitHub. O ZIP dos relatórios também foi baixado e teve o digest conferido.
- A matriz de comparação gerou 161 capturas; a revisão de celular, 526. As superfícies de PS4/PS5 e a comparação com os demais temas foram abertas e inspecionadas durante as correções. Capturas do CI final foram abertas novamente, incluindo composição com arte dos protótipos, título longo sem imagem, seis categorias, fila e guia lateral. São renderizações Android/Robolectric, com áreas úteis e recortes simulados, não capturas de um aparelho físico.
- As quatro prévias PlayStation do README foram atualizadas com capturas nativas de demonstração. As imagens dos protótipos usadas nos testes não integram o APK; a ausência de HTML/JS de tema e de fixtures no pacote foi conferida.
- O código permanece na feature branch. Não houve incorporação à main nem release pública. Sem aparelho disponível: jank/frame time, memória, aplicação do modo imersivo no aparelho e interação física permanecem pendentes; as pendências independentes de Genshin/fila/CoD continuam válidas.

## Estabilização da sessão e distribuição

- Versão de teste **0.40.3-session-stability**, código **98**, na branch `feat/quick-settings-navigation`. A variante `release` usa a mesma identidade permanente e tem depuração desabilitada. O pipeline de publicação exige essa variante, além da origem na main. A variante debug continua disponível para diagnóstico.
- A política de backup exclui credenciais OAuth e diagnósticos, inclusive na transferência de dispositivo para Android 12+. Preferências comuns seguem as regras de backup do sistema.
- O cancelamento das requisições passa a permanecer ligado ao socket durante a leitura do corpo HTTP. Catálogo e APIs menores têm orçamentos de corpo separados, após descompressão. A previsão de fila roda com uma consulta por vez e não bloqueia o polling do estado.
- Uma nova tentativa aguarda a limpeza das anteriores. Um atalho para outro jogo enquanto há sessão ou fila ativa pede confirmação. Atalhos sem sessão ativa usam o mesmo fluxo de abertura do catálogo. O diagnóstico registra origem do lançamento, idioma solicitado e tipo da fonte primária, sem IDs do controle.
- O sinal de primeiro vídeo e o watchdog usam o callback do EGL após a submissão do buffer na superfície. A pausa do app suspende o watchdog de imagem e o retorno começa uma nova janela de observação. O hook usa o callback de `SurfaceEglRenderer` da versão WebRTC M137 e tem teste de integração do registro. Submissão EGL não é prova de apresentação pelo compositor.
- A ordem experimental do slot zero e a ausência de comandos de jogo artificiais durante a inicialização foram preservadas. Rejeições de anúncio de controles secundários não confirmam a alteração local do slot. A prioridade inicial no CoD e a abertura sem interação no Genshin ainda precisam ser reproduzidas em aparelho.
- Restam validação em TV/celular, instalação como atualização, backup/restauração reais e medições de latência e desempenho. Mudanças de orçamento de mídia e refatorações de maior alcance continuam pendentes.
- Os testes de previsão pendente e lançamentos sucessivos falharam na base `dfdfef7` nos cenários esperados e passaram no código da versão 98.
- [Build 44374564350](https://github.com/Ricardex742/xCloudNative/actions/runs/44374564350), commit de código `b23d4ae404c6644cd7163bd22b624ae0ebd86b59`. **836 testes JVM** sem falhas, erros ou ignorados, lint, 10 testes Python, 15 idiomas e cinco validadores de GPU em software aprovados.
- [Artefato de teste do Actions](https://github.com/Ricardex742/xCloudNative/actions/runs/44374564350/artifacts/14462301341), com `app-release.apk`. O arquivo baixado tem pacote `com.xcloud.tclnative`, versão **0.40.3-session-stability**, código **98**, minSdk **24**, targetSdk **34**, ARM32/ARM64 e x86/x86_64. O manifesto empacotado tem as referências às duas regras de backup e a depuração está desabilitada.
- Certificado permanente SHA-256 `efd33d9a3122ab5df2a7f0932e80b8fb51449bb1d3206fddc300b2766db73107`. APK SHA-256 `64cf845753a3e05a983dc1e3f5d32ffaf561763e3d915409f5da5e3f6c4f5db1`. ZIP SHA-256 `4a7fab75386f2f90de5cd82c2948e0a6e4d037aa04e881fa8cfd369de0afac09`, igual ao digest do Actions.

## Segunda etapa do plano de otimização

- Favoritos são gravados em I/O e em ordem de solicitação. A interface lê um snapshot compartilhado por conta, atualizado após a gravação durável. Uma falha mantém a seleção anterior. Enquanto o catálogo está pausado, a escrita pode concluir sem atualizar a UI oculta.
- A pausa de uma tela continua cancelando seus pedidos e soltando as imagens exibidas. As capas decodificadas seguem no cache compartilhado e nos limites existentes. Em aparelhos classificados como restritos, a submissão do primeiro vídeo libera esse cache. Pressão de memória continua acionando a limpeza.
- O envio de controles reutiliza os snapshots de slots por ciclo e serializa slots na mesma ordem do protocolo, sem ordenar um mapa por pacote. O teste sintético a 250 Hz na JVM HotSpot 21 mediu cerca de 1.136 para 360 bytes alocados por ciclo com quatro controles. Os pacotes de referência permaneceram idênticos. Esse cenário não mede latência ou uso de memória do app em Android.
- As estatísticas continuam sendo coletadas enquanto a partida está ativa. O overlay só recebe atualização periódica com a Activity visível. Ganho de áudio de até 100% pula o trabalho do limitador local. A cópia PCM interna do AAR continua porque o callback é fixado na criação do módulo e suporta mudanças de ganho durante a partida.
- APKs auxiliares cancelados explicitamente antes da instalação são descartados. A criação de novos atalhos limpa APKs gerados há mais de um dia, preservando o pacote pendente e a janela para o instalador ler um arquivo recém-entregue.
- A versão de teste mantém o APK universal e a minificação anterior. Na versão 98, as bibliotecas x86 e x86_64 somam 28.031.544 bytes no APK. Uma variante ARM separada ou minificação exige validação de instalação, compatibilidade e atualização. CPU, GC, jank, underruns e memória continuam pendentes em aparelhos reais.
- [Build 44413085513](https://github.com/Ricardex742/xCloudNative/actions/runs/44413085513), commit de código `948321d787da0687ab562aead6eee3ee36ca6e41`. **839 testes JVM** sem falhas, erros ou ignorados. Lint, 10 testes Python, traduções e cinco validadores de GPU em software aprovados. As capturas locais de Favoritos PS4/PS5 em paisagem com barras simuladas foram abertas para inspeção.
- [Artefato da versão 99](https://github.com/Ricardex742/xCloudNative/actions/runs/44413085513/artifacts/14479531841). O APK baixado tem pacote `com.xcloud.tclnative`, versão **0.40.4-performance**, código **99**, minSdk **24**, targetSdk **34**, ARM32/ARM64 e x86/x86_64. A depuração está desabilitada e o certificado permanente foi conferido.
- Certificado SHA-256 `efd33d9a3122ab5df2a7f0932e80b8fb51449bb1d3206fddc300b2766db73107`. APK SHA-256 `31a0a1b34eb35914c03c08963f7eb8f9b37d412a38fdaec21f43d013b4c496be`. ZIP SHA-256 `44195b27cae62929f939721cefdd365751cbac135b20717ea48165ff9827b6ff`, igual ao digest do Actions.

## Terceira etapa do plano de otimização

- Cada alocação de streaming possui identidade, região, resolução, idioma e estado de negociação próprios. Pedidos e limpeza permanecem associados à tentativa de origem. Uma resposta atrasada não pode encerrar a alocação substituta, mesmo com o mesmo caminho em outra região.
- A renovação de credenciais é serializada por conta e invalidada ao sair ou trocar de login. A nova conta pode prosseguir enquanto uma resposta da anterior ainda está pendente. O catálogo e a abertura por atalho usam o contexto da conta autenticada.
- O coordenador de reprodução aguarda a limpeza da tentativa anterior, controla a espera do primeiro quadro e ordena a liberação do vídeo, WebRTC e alocação. As chamadas da Activity que operam sobre Views e EGL mantêm sua afinidade de thread.
- O catálogo nativo usa regras testáveis de foco por tema, com restauração por chave do jogo. A escala de referência é compartilhada entre home, diálogos, fila e transições. A comparação em Robolectric encontrou 525 de 530 capturas de celular idênticas à versão 99. As cinco diferenças inspecionadas são destaques de foco em Favoritos e a ordem de carregamento das capas de teste. As capturas de PS4 e PS5 abertas incluíram paisagem em 1280×600, 2400×1080 com insets simulados e referência de TV de 1280×720.
- [Build 44417706399](https://github.com/Ricardex742/xCloudNative/actions/runs/44417706399), commit `177c010d8e7c7c8c192a41301977404005409047`. **848 testes JVM** sem falhas, erros ou ignorados. Lint, traduções, verificações Python e cinco validadores gráficos em software aprovados. Controle físico, partida no serviço e desempenho em aparelho continuam pendentes.
- [Artefato do APK 100](https://github.com/Ricardex742/xCloudNative/actions/runs/44417706399/artifacts/14480547335). O arquivo baixado foi conferido com o SHA-256 do build, depuração desabilitada, pacote `com.xcloud.tclnative` e certificado permanente. A versão é **0.40.5-session-architecture**. APK SHA-256 `b2d0fb190d3cbcdba0408ad45274b3ee9b73549ac9e6e0ef431bb579dde44771`. ZIP SHA-256 `a2b4cc725b3e74fe6777f84294cd8eb32907005d0bc0315daf4dee4ef8e71e31`.

## Quarta etapa do plano de otimização

- Cada tentativa mede marcos relativos ao mesmo relógio monotônico. O diagnóstico diferencia abertura pelo catálogo e por atalho, solicitação PLAY, fila confirmada, provisionamento, negociação, primeiro quadro recebido no track e primeira submissão aceita no EGL. Reconexões têm seu próprio epoch, resolução e codec observado pelo RTC. O armazenamento retém o primeiro transporte e os três mais recentes.
- RTT, jitter, buffer e decodificação reportam p50, p95 e p99 das últimas 120 amostras válidas no primeiro plano. Os percentis descrevem amostras por intervalo do WebRTC. A latência física, o sincronismo A/V e a resposta completa do controle continuam dependendo de instrumentação em aparelho.
- Em Ajuda e diagnóstico, Último diagnóstico, a ação Exportar diagnóstico usa o seletor de arquivos do Android para salvar JSON. A exportação usa campos tipados e exclui identidade da conta, título e texto livre. Relatórios anteriores continuam legíveis.
- Os testes de smoke cobrem manifesto de celular/TV, falha antes do primeiro quadro, transporte rejeitado, descarte de callback de uma Surface antiga e exportação. A captura de conexão usa o mesmo relógio de teste da fila. O roteiro em `scripts/smoke_device.md` descreve o fluxo com APK e aparelho. Nenhum dispositivo ADB estava disponível para a execução física.
- O gate de lint cobre APIs, permissões e flags de receptores dinâmicos. O modo `-Pxcloud.lintAudit :app:lintDebug` gera o relatório amplo XML/HTML. O relatório local registrou sete erros em recursos, internacionalização e componentes Android. As exceções de receptores USB correspondem a fluxos protegidos pela versão do SDK, com registro explícito não exportado no Android 13 ou superior.
- [Build 44423087739](https://github.com/Ricardex742/xCloudNative/actions/runs/44423087739), commit `5c7a813fc578362a16354d5b0b094737c9c0af87`. **856 testes JVM** sem falhas, erros ou ignorados. Lint, traduções, testes Python e cinco validadores gráficos em software aprovados.
- [Artefato do APK 101](https://github.com/Ricardex742/xCloudNative/actions/runs/44423087739/artifacts/14484171405). O APK baixado foi conferido com o SHA-256 do build, depuração desabilitada, pacote `com.xcloud.tclnative` e certificado permanente. A versão é **0.40.6-playback-diagnostics**. APK SHA-256 `a50d2cd202f74bec1a08f0b82ba909d8fbb554ce3adadef009e9756592a79034`. ZIP SHA-256 `0bcd4f7cc9bd4c408e81ed06599f3dd9cb56839b8b9c2d59c79c567b1743203a`.

## Quinta etapa do plano de otimização

- A geração de quadros continua opcional. Após 12 comparações que confirmam imagens distintas a 13–20 ms, o modo experimental entrega os originais diretamente e pula até 48 consultas de assinatura. A consulta é retomada no primeiro quadro com intervalo fora dessa faixa. O histórico de interpolação é invalidado ao entrar na pausa. Preservar a sincronização das texturas entre contextos EGL até obter evidência em hardware.
- Quando o WebRTC não fornece um horário de apresentação positivo, o interpolador pode usar o instante monotônico de chegada do quadro ao app. A mudança entre as duas fontes reinicia o histórico. A confirmação de cadência, a detecção de quadros repetidos e os limites de processamento continuam necessários. O diagnóstico conta os quadros analisados com o relógio local. Os testes JVM exercitam a geração com essa origem de tempo. A cadência e a fluidez em aparelho físico exigem validação.
- Quando a cadência de entrada confirma 30 FPS nativos, a comparação de luminância fica na GPU. A máscara pula o cálculo de movimento em cena parada ou em corte e mantém o quadro anterior até o próximo original. O pareamento de duplicatas em fluxo de 60 FPS continua usando leitura da miniatura. A cópia do decoder termina antes de devolver a textura à origem e a sincronização do quadro gerado entre contextos EGL continua ativa.
- O P95 de 8 ms orienta a redução para texturas de 720p e 540p no modo 30 → 60 FPS. Na rota de 30 FPS nativos, o interpolador mantém a qualidade mínima se o prazo dos quadros intermediários e a cadência do renderer forem respeitados. Atrasos repetidos, custo extremo ou queda sustentada do renderer suspendem o gerador. Os temporizadores e os contadores do diagnóstico ajudam a diferenciar leitura da assinatura, geração na GPU e descarte. Cadência, qualidade visual e atraso dependem de validação em aparelhos físicos.
- Um replay JVM com scheduler e backend sintéticos comparou a versão 101 e a candidata. Com 240 quadros distintos a 60 FPS, as consultas caíram de 240 para 52 e todos os originais foram entregues em ordem. Os replays de 30 FPS nativos e 30 FPS duplicados a 60 mantiveram os mesmos totais entregues e gerados. Esses números contam chamadas e quadros do fixture, sem medir GPU, consumo ou apresentação em aparelho.
- O replay de pacing, a 30 e 60 FPS com variação de chegada definida, entregou todos os 240 quadros em cada opção. O p95 do erro de intervalo caiu de 6 para 0 ms com pacing suave, que acrescentou 10 ms de espera local no p95. A resolução, pós-processamento e modo Compatibilidade são avaliados separadamente no roteiro em `scripts/smoke_device.md`. O pacing suave exige o perfil Adaptativo.
- O diagnóstico pós-partida separa texto de entrada e texto de áudio/vídeo, cada um com limite próprio. Isso preserva a linha de áudio mesmo quando o bloco de controles é longo. O relatório e o JSON trazem quadros RTP observados, decodificados, descartados e submissões totais ao EGL. A exportação permanece restrita a dados estruturados.
- O diagnóstico identifica os tipos HDR anunciados pelo Android. A confirmação de HDR, Dolby Vision, baixa latência de TV, sincronismo A/V e desempenho físico depende da negociação, do pipeline e de aparelhos. O ADB não listou dispositivo disponível para a candidata.
- [Build 44450815018](https://github.com/Ricardex742/xCloudNative/actions/runs/44450815018), commit `0279bb7b832e83fb417b7fdef5e7aa7f0cbdcd46`. **861 testes JVM** sem falhas, erros ou ignorados. Lint, traduções, testes Python e cinco validadores gráficos em software aprovados.
- [Artefato do APK 102](https://github.com/Ricardex742/xCloudNative/actions/runs/44450815018/artifacts/14495469805). O APK baixado foi conferido com o SHA-256 do build, depuração desabilitada, pacote `com.xcloud.tclnative` e certificado permanente. A versão é **0.40.7-streaming-lab**. APK SHA-256 `81e30736f2dc528f340fb4cee7550fb13071eb48ceec7a0631898e88d42d3996`. ZIP SHA-256 `8831083683b918af3eeb753c3b91119b56d6c7ee94c125c9227dabe42f7bc27e`.

## Sexta etapa do plano de otimização

- O pacote 102 inferia `android.hardware.wifi` como obrigatório pela permissão de estado de rede. A versão 103 torna Wi-Fi opcional para catálogos que filtram aparelhos pelo manifesto. O build verifica a declaração no APK.
- [Build 44453124428](https://github.com/Ricardex742/xCloudNative/actions/runs/44453124428), commit `2eccc9037ec669e4b59c3af66b7f7f9032736b21`. **861 testes JVM** sem falhas, erros ou ignorados, lint obrigatório, traduções, 10 testes de assinatura e cinco verificadores gráficos em software aprovados. A análise ampliada do lint manteve os sete erros já registrados.
- A reexecução local com o mesmo código de reprodução aprovou a suíte e gerou 530 capturas da matriz de celular e 161 da matriz de composições. A inspeção de PS4/PS5 incluiu paisagem com barras e recortes simulados e referência de TV. Sete replays sintéticos de 216.000 quadros terminaram com zero referências pendentes de buffers simulados.
- [Artefato do APK 103](https://github.com/Ricardex742/xCloudNative/actions/runs/44453124428/artifacts/14497152475). O ZIP e o APK baixados conferem com o build. O pacote `com.xcloud.tclnative` mantém o certificado permanente, depuração desabilitada, minSdk 24 e targetSdk 34. Foram conferidos os launchers móvel e Leanback, as exclusões de backup e transferência e o alinhamento ELF/ZIP em 16 KiB para ARM64 e x86_64.
- APK SHA-256 `e239293763a1d9ef6a334d97253caff961e4f60cf583d3287fd90b0981fdaa0a`. ZIP SHA-256 `df7e07870a636897207fe455d348f27d352443e90a508d1bb8bcb0a1b2941002`.
- A candidata está na feature branch. O ADB não listou aparelho conectado. Instalação como atualização, runtime de 16 KiB, imersão e controles físicos, partida e fila no serviço, medição térmica e latência até a tela continuam pendentes.

## Foco, catálogo do PS5 e rotação em paisagem

- As abas de PS4 e PS5, inclusive nas variantes Night, reservam margem interna para o contorno de foco. No PS4, o sublinhado indica a aba ativa quando o foco está em outro controle.
- A home do PS5 exibe até cinco jogos por categoria. O botão de grade tem o tamanho da capa comum, acompanha a última capa e abre a lista completa de Todos os jogos. A grade reutiliza o adapter nativo e as miniaturas existentes. Voltar restaura a seleção e o foco do atalho de origem.
- O manifesto usa `userLandscape`. A Activity continua em paisagem e permite os dois sentidos com a rotação automática do Android. Os testes de launcher validam a declaração. A inspeção nativa cobriu 1280×600 e 2400×1080, com barras e recortes simulados. A rotação pelo sensor segue pendente em aparelho real.
- A versão **0.40.9-landscape**, **versionCode 104**, foi compilada no commit `5b5b4de3132dcae61dc774e1517098cc1d129a04`. Passaram **862 testes JVM**, o lint obrigatório, a validação de traduções, assinatura e filtros gráficos. [Build 44541620430](https://github.com/Ricardex742/xCloudNative/actions/runs/44541620430)
- O APK baixado conferiu com o build, com o certificado permanente e depuração desabilitada. O SHA-256 do APK é `62d8980d1e1ecebef754bd6043d0b2150522eed680dc352cd253ec8af64a25e9`. [Artefato assinado](https://github.com/Ricardex742/xCloudNative/actions/runs/44541620430/artifacts/14539094247)

## Recortes em paisagem e atalhos da partida

- `ImmersiveWindow` permite desenhar nas bordas curtas da tela a partir da API 28. Catálogo, fila, preparação e login calculam o conteúdo dentro da área segura. Arte e fundos continuam até as bordas da janela. Painéis próprios, estatísticas e seta do menu respeitam os insets do recorte. A proporção do vídeo continua sob controle do renderer.
- No celular, a seta compacta abre uma lista lateral nativa com rótulos. A interface usa as cores do tema. Imagem e tela usam o modo efetivo da sessão. Áudio inclui volume, ganho e microfone quando negociado. Controles, estatísticas, recuperação e encerramento usam os callbacks da sessão atual. Opções da próxima sessão continuam no catálogo. Teclado e controle mantêm as rotas existentes.
- A comparação móvel usou instruções e imagens oficiais da NVIDIA. O botão da documentação expande a sobreposição de controles no canto superior esquerdo. A documentação de qualidade descreve ajustes que valem na próxima abertura do jogo. [Controles no celular](https://nvidia.custhelp.com/app/answers/detail/a_id/5108) · [Qualidade da transmissão](https://nvidia.custhelp.com/app/answers/detail/a_id/5340)
- Foram inspecionadas capturas nativas de 1280×600 com recorte simulado em ambos os lados. Os testes cobrem janelas, áreas seguras, alvos de toque e escopo dos ajustes da partida. O ADB não listou aparelho conectado.
- A versão **0.40.10-live-menu**, **versionCode 105**, foi compilada no commit `234d4cd67837b381795b7ddb6d05ff90851aac79`. Passaram **864 testes JVM**, lint obrigatório, traduções, testes de assinatura e verificadores gráficos. [Build 44550920846](https://github.com/Ricardex742/xCloudNative/actions/runs/44550920846)
- O ZIP e o APK baixados conferem com o build e o APK mantém a assinatura permanente. SHA-256 do APK `1db60d9af16868e1cf6fea5ca2cfa3171f52c3ee59899551bfbb1715b85eaeae`. [Artefato assinado](https://github.com/Ricardex742/xCloudNative/actions/runs/44550920846/artifacts/14542588757)

## Janela de ponta a ponta em paisagem

- A versão 105 permitia o desenho na borda curta, mas mantinha o ajuste padrão de insets do conteúdo. Em Android 11 ou superior, a Activity e os diálogos de tela inteira solicitam `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`, `fitInsetsTypes=0` e `setDecorFitsSystemWindows(false)`. A compatibilidade anterior usa os flags de layout imersivo. As áreas seguras continuam protegendo os controles e o teclado dos diálogos de tela inteira.
- `WINDOW_GEOMETRY` registra dimensões e posições do decor e do conteúdo, bounds atuais e máximos, insets e política de recorte. O diagnóstico de vídeo mantém a geometria da Surface separada para identificar uma janela menor que a tela física.
- Foram abertas capturas nativas de 2340×1080 com recortes simulados à esquerda e à direita. Os testes também verificam as janelas imersivas, a largura da área do vídeo e os insets da pesquisa com teclado. As tentativas no emulador Android 16 sem aceleração terminaram com falhas durante a instalação. A validação em aparelhos Galaxy continua pendente.
- A versão **0.40.11-fullscreen**, **versionCode 106**, foi compilada no commit `cedb134eca48811b7b2ff4da46f981370781b40e`. A segunda tentativa do Actions passou **865 testes JVM**, lint obrigatório, traduções, assinatura e verificadores gráficos. [Build 44557959908](https://github.com/Ricardex742/xCloudNative/actions/runs/44557959908)
- O APK baixado manteve a assinatura permanente e conferiu com o build. SHA-256 `194aab31bbff5038fe9aab75ab5f4338dafc495c4892aa18916365526f666aaa`. [Artefato assinado](https://github.com/Ricardex742/xCloudNative/actions/runs/44557959908/artifacts/14550630350)

## Barra de atalhos durante a partida

- No celular, a seta abre a barra nativa com Imagem, Áudio, Controles e Mais opções, conforme as ações disponíveis na sessão. Mais opções abre uma lista rolável abaixo da barra com encerramento, estatísticas, diagnóstico, recuperação e controles adicionais quando disponíveis. Encerrar exige confirmação. A composição usa a paleta e os ícones do xCLOUD.
- A janela imersiva usa a área segura da Activity e recebe suas atualizações de recorte. A seta recolhida fica oculta enquanto a barra está aberta. A abertura solta os comandos em andamento. Voltar recolhe a lista ou retorna de um ajuste ao atalho que o abriu. X encerra a navegação no menu.
- O teste nativo `GameShortcutBarTest` passou com recorte simulado, troca de lado do recorte, primeiro toque, busca de foco direcional, A/Enter, B/Voltar, X e confirmação de saída. Foram abertas as três capturas nativas de 2340×1080. O ADB não listou aparelho conectado para validação física.
- A versão **0.40.12-shortcut-bar**, código **107**, foi compilada no commit `98b40c3a586c1b472ec5e4da4614389d0fa312c6`. Passaram **866 testes JVM**, lint obrigatório, as verificações de assinatura, as traduções e os validadores gráficos. [Build 44595940475](https://github.com/Ricardex742/xCloudNative/actions/runs/44595940475)
- O ZIP e o APK baixados conferiram com o build. O APK mantém o certificado permanente, vem com a depuração desabilitada e declara `userLandscape`. SHA-256 do APK `bba37f21e0860155e1944362f777b15ce91f6fa1af482072161b94c4b89c83b9`. [Artefato assinado](https://github.com/Ricardex742/xCloudNative/actions/runs/44595940475/artifacts/14567605523)

## Controle virtual, bitrate e capa na fila

- No celular, a barra exibe Mostrar ou Ocultar controle virtual conforme o estado do HUD. HUD e controles deste jogo fica em Mais opções, logo abaixo de Encerrar partida.
- Bitrate máximo em Mais opções aplica o valor somente à partida atual. Após confirmação, o app renegocia o transporte WebRTC na sessão Xbox existente. O diagnóstico distingue o teto solicitado do bitrate recebido.
- O carregamento do catálogo preserva a capa já resolvida para o jogo em preparação quando uma resposta anterior chega incompleta. A fila tenta as artes alternativas do título se a primeira imagem falhar.
- Passaram 70 testes direcionados, incluindo o fluxo atalho → catálogo → segundo jogo com resposta atrasada e a negociação simulada de bitrate na mesma sessão. As capturas nativas da barra foram verificadas. A confirmação do fluxo de bitrate em uma partida no Xbox Cloud Gaming continua pendente.
- A versão **0.40.13-bitrate-artwork**, código **108**, foi compilada no commit `3ff432d84d0b4d4a90d68dd6a0b6196980fdfa7a`. Passaram 867 testes JVM, lint, traduções e verificações gráficas. [Build 44610112319](https://github.com/Ricardex742/xCloudNative/actions/runs/44610112319)
- O APK baixado mantém o certificado permanente e declara `userLandscape`. SHA-256 `8f0ace935bfe20f387237b3595c71d8918084281eb959e50b0f65ae5f8ca18f8`. [Artefato assinado](https://github.com/Ricardex742/xCloudNative/actions/runs/44610112319/artifacts/14572802610)

## Entrada na TV e retorno pelo atalho

- A seleção de controles no Android TV considera eixos de joystick e botões dedicados antes de reservar uma vaga. O controle direcional pode jogar quando a vaga do jogador 1 está livre. O gamepad pode assumir a vaga ao primeiro comando quando se conecta durante a partida. O registro do novo dispositivo limpa o estado físico de reserva.
- Ao retornar após abrir pelo atalho, a Activity reaproveita a lista validada e a biblioteca da conta. A restauração de foco usa a apresentação existente. Os cartões visíveis aceitam navegação durante a atualização de metadados, e o carrossel Xbox Series recalcula o layout dos cartões cujo tamanho mudou.
- A seleção do jogador 1 com dispositivos simulados e a navegação enquanto chegam metadados têm testes de regressão. A confirmação em uma TV física continua pendente.
- A versão **0.40.14-tv-shortcut**, código **109**, foi compilada no commit `a0f1a09767da287f518de5fe44b5a6072e6a6938`. Passaram 869 testes JVM, lint, traduções e verificações gráficas. [Build 44649562714](https://github.com/Ricardex742/xCloudNative/actions/runs/44649562714)
- O APK baixado mantém o certificado permanente e declara `userLandscape`. SHA-256 `38cdd57830774fccfd42b125387ac53ccbb47d22c2671959f70ed453df70721b`. [Artefato assinado](https://github.com/Ricardex742/xCloudNative/actions/runs/44649562714/artifacts/14590792819)

## Barra personalizada e avisos de rede

- Mais opções → Editar atalhos permite definir até quatro posições, trocar a ordem, deixar posições vazias e restaurar a configuração inicial. As preferências usam IDs estáveis. A barra começa com Imagem, Áudio e Controle virtual, com a quarta vaga livre. Ações fora da barra continuam disponíveis em Mais opções conforme a sessão.
- Avisos de rede é um interruptor direto e opcional que começa desativado. Usa as amostras existentes de RTT, jitter e perda do WebRTC. Três amostras consecutivas fora dos limites locais ativam o aviso. Três amostras de recuperação recolhem o aviso. Reinícios do transporte limpam o estado.
- Tocar no aviso abre Estatísticas da rede. O painel também pode ser aberto em Mais opções ou fixado na barra e mostra RTT, jitter, perda de pacotes e bitrate recebido com as amostras da sessão atual.
- Os testes direcionados cobrem as preferências, as duas rotas do interruptor, os dados ausentes e a navegação do painel. As capturas nativas do menu e do editor foram inspecionadas. O gesto sobre o aviso em uma transmissão no aparelho continua pendente.
- A versão **0.40.15-shortcut-network**, código **110**, foi compilada no commit `f82b77bbbf67deb0d3311e661159aa17c9e114b4`. Passaram 871 testes JVM, lint, traduções e verificações gráficas. [Build 44664772165](https://github.com/Ricardex742/xCloudNative/actions/runs/44664772165)
- O APK baixado mantém o certificado permanente e declara `userLandscape`. SHA-256 `43fb33a56d996033f465200bd6057d76a419f751e5ca65eb737a1f362bc37b48`. [Artefato assinado](https://github.com/Ricardex742/xCloudNative/actions/runs/44664772165/artifacts/14597513473)

## Indicador de qualidade de rede no canto superior direito

- Com Avisos de rede ativo, o indicador mostra três sinais verdes para rede estável, dois amarelos para rede moderada e um vermelho para rede ruim. Um ponto cinza indica que a avaliação ainda está pendente. Usa RTT, jitter e perda da transmissão. A confirmação em três amostras reduz mudanças por picos isolados.
- O painel nativo de Estatísticas da rede tem até 248 dp de largura, altura ajustada ao conteúdo e posição no canto superior direito. O indicador e o painel respeitam o recorte. O toque no indicador e o item em Mais opções continuam abrindo o painel.
- Passaram 55 testes direcionados. As capturas simuladas dos três estados e do painel foram inspecionadas. A nova posição ainda depende de confirmação em aparelho físico.
- A versão **0.40.16-network-indicator**, código **111**, foi compilada no commit `67b0ad29bbae3e6eba600b838b3da4bdcc91842b`. Passaram 872 testes JVM, lint, traduções e verificações gráficas. [Build 44670381233](https://github.com/Ricardex742/xCloudNative/actions/runs/44670381233)
- O APK baixado mantém o certificado permanente e declara `userLandscape`. SHA-256 `c679f17c6875f3de85068c92e2bdffbfb4e01cf397a94be7dee8def4fae6384a`. [Artefato assinado](https://github.com/Ricardex742/xCloudNative/actions/runs/44670381233/artifacts/14600601362)

## Remote Play experimental

- A primeira versão, `0.41.0-remote-play`, código 112, usava um painel **Meus consoles** acessível na navegação do Xbox Series e das paletas simples, na **Biblioteca** PlayStation e em **Conta e amigos**. A interface atual está descrita abaixo.
- `XalAuthenticator.authenticateToRemotePlay` solicita o bearer da oferta `xhome` com o login Xbox da conta. A descoberta consulta os consoles associados a esse bearer. `XCloudSignalingClient` reaproveita o transporte de sinalização com rota própria de sessões home, identidade do console, espera limitada, negociação SDP/ICE e limpeza da alocação. Se a sessão pedir `ReadyToConnect`, a credencial de transferência é solicitada naquele momento. [Referência de autenticação e sinalização](https://github.com/unknownskl/greenlight) · [Referência do cliente Android](https://github.com/Geocld/XStreaming)
- O perfil inicial usa o player nativo, H.264 em 720p ou 1080p, reprodução de áudio, gamepad e controle virtual. Os diagnósticos têm origem `REMOTE_PLAY` e usam o nome genérico Remote Play. Fechar a sessão cancela ou libera a alocação e restaura o painel.
- Passaram 92 testes JVM direcionados, incluindo interface nativa, foco, autenticação, identificação da sessão home, cancelamento durante a criação e a espera, reconexão e regressões de catálogo, atalhos e sinalização cloud. Passaram também o lint obrigatório, os 10 testes Python e a verificação das traduções nos 15 idiomas.
- Na primeira validação física, habilitar **Recursos remotos** no Xbox Series, usar a mesma conta Microsoft no console e no app e começar na mesma rede. Confirmar descoberta, primeiro quadro, áudio, gamepad desde o primeiro comando, cancelamento durante a preparação, desconexão e nova conexão. Em seguida repetir no Android 10 e na Android TV, no Xbox One, em espera e fora da rede local. Os testes automatizados usam um servidor simulado. Compatibilidade e qualidade da conexão com o serviço exigem Xbox físico.
- O APK de teste **0.41.0-remote-play**, código **112**, foi compilado no commit `47c07444754ee620c324fe6a905ab86de3ef8fe2`. Passaram **879 testes JVM**, lint, traduções, testes de assinatura e validadores gráficos. [Build 44753720377](https://github.com/Ricardex742/xCloudNative/actions/runs/44753720377)
- O APK baixado tem pacote `com.xcloud.tclnative`, minSdk 24, targetSdk 34, launcher Android TV e depuração desabilitada. O certificado permanente foi conferido e os hashes correspondem aos do build. APK SHA-256 `b7cfd6b047c576a41129d5db90090b3382755f2def6f38abad128ee9bcb95678`. ZIP SHA-256 `36b2f9c00d680ca51f094610d0bdb78c18a4f35116c49171d5cbbb554c4bc2e0`. [Artefato assinado](https://github.com/Ricardex742/xCloudNative/actions/runs/44753720377/artifacts/14637666132)

### Cabeçalho e guia de configuração

- A versão `0.41.1-remote-setup`, código 113, introduziu **Reprodução remota** pelo seletor **Cloud Gaming**. O seletor devolve o foco ao fechar. A posição atual está abaixo. A tela nativa em tela cheia mostra **Meus consoles** com a conta configurada ou **Prepare-se para jogar** quando a lista está vazia.
- **Configurar console** abre o guia nativo com o caminho de Recursos remotos e as ações de ajuda e configuração no site do Xbox. Ao voltar do guia, **Atualizar** consulta os consoles novamente. O app mantém a transmissão pela sessão nativa `xhome`. [Configuração oficial](https://www.xbox.com/pt-br/play/consoles)
- Nas paletas com o layout genérico, o bloco de perfil ficou mais compacto. A dimensão de referência do avatar passou de 80 para 64. Nome, gamertag, selos e engrenagem acompanham o tamanho do bloco.
- Os testes de interface exercitam o seletor por controle, a preparação com lista vazia, o guia, a volta à tela anterior, a conexão com console de exemplo e as dimensões do perfil. A confirmação em aparelho está pendente.
- O APK da versão 113 foi compilado no commit `50e7e3fac9074e9c58bde5997651f56f9999ec60`. Passaram **881 testes JVM**, lint, traduções, assinatura e validadores gráficos. O arquivo baixado preserva a identidade de atualização, minSdk 24 e launcher Android TV. APK SHA-256 `3b1d4b28b9ba7fbab2b01f4df3208afb0714a4078705f78880e4f7412c0bbeed`. ZIP SHA-256 `a4a68c95a6b0781fbb3202b341cdc898358bee6be6efb0645436e5b185a1749f`. [Build 44760914796](https://github.com/Ricardex742/xCloudNative/actions/runs/44760914796) · [Artefato assinado](https://github.com/Ricardex742/xCloudNative/actions/runs/44760914796/artifacts/14642112286)

### Acesso à Reprodução remota por tema

- Desde **0.41.2-remote-menu**, código 114, o catálogo volta a ocupar o painel inteiro. Nas paletas genéricas, **Cloud Gaming** fica no canto superior direito junto ao perfil compacto. Nos temas Xbox, uma seta abre o mesmo menu ao lado da marca do tema. Nos temas PlayStation, fica junto à marca xCLOUD.
- A ilustração de **Prepare-se para jogar** usa o arquivo oficial `brand_logo.png` no primeiro plano, com o monitor e o console ao fundo.
- A suíte de interface cobre a posição nos layouts genérico e Xbox Series, a abertura do seletor por toque e controle, o fechamento com B e a conexão explícita. A revisão em celular e TV físicos permanece pendente.
- Passaram 17 testes JVM direcionados e lint locais. As capturas nativas simuladas do perfil, do Xbox Series e da preparação foram conferidas. O CI aprovou a suíte completa, os validadores gráficos e a compatibilidade Android 10 e TV no commit `3f5e6f6e960ed280e31fa9eb085f648f565b1ce4`. [Build 44774424433](https://github.com/Ricardex742/xCloudNative/actions/runs/44774424433)
- O APK baixado preserva o certificado permanente e tem minSdk 24, launcher Android TV e depuração desabilitada. APK SHA-256 `4be8fab9628ddbb2c75ebea3470427f6a9da162c9f1af42ab1aef411a07938d0`. ZIP SHA-256 `d6d8b8dee13394024ace7b35fa81e02386b406b72963f55dd3e8c97a13ba4d86`. [Artefato assinado](https://github.com/Ricardex742/xCloudNative/actions/runs/44774424433/artifacts/14649413571)

## Primeiro controle ao entrar por atalho no Android TV

- A versão **0.41.3-tv-shortcut**, código 115, aguarda um comando de gamepad para associar um dispositivo Android ao jogador 1 quando a sessão começa por atalho. O direcional e o OK do controle da TV podem jogar enquanto essa vaga estiver livre. A chegada de um botão identificado como gamepad ou de movimento efetivo no joystick assume a vaga e limpa o estado anterior do direcional.
- Dispositivos que apenas anunciam eixos e enviam estado neutro podem permanecer na lista do Android sem bloquear os controles. Pelo catálogo, um controle identificado durante a navegação ainda pode ser o primeiro da partida. O sinal de registro do jogador 1 no transporte continua independente da descoberta do dispositivo Android.
- O teste de regressão simula uma abertura por atalho com um dispositivo inativo que anuncia joystick, um controle de TV e um gamepad. A reprodução em TV física permanece pendente.
- Passaram 23 testes direcionados e lint localmente. O commit `322975687c96b3f4dfef397e45a1fefcb2bc8094` passou 881 testes JVM, lint, traduções e verificações gráficas. [Build 44817456504](https://github.com/Ricardex742/xCloudNative/actions/runs/44817456504)
- O APK baixado preserva o certificado permanente e declara launcher Android TV, minSdk 24 e depuração desabilitada. APK SHA-256 `9e746c6ac2262a43284a649a61aed80a3634ee9f6f1c0ff1950e8ba945bbe245`. ZIP SHA-256 `bd33249fe7d0cf3793853948b0515b03fa4df1c1d419d262e9a0f08f4e245305`. [Artefato assinado](https://github.com/Ricardex742/xCloudNative/actions/runs/44817456504/artifacts/14670791689)

## Salvar e retomar a sessão aberta

- A versão **0.41.4-saved-session**, código 116, oferece **Salvar sessão** nos atalhos da partida. O catálogo mostra **Retomar sessão**, inclusive depois de entrar direto por um atalho externo. Selecionar outro título exige confirmação.
- O app mantém a alocação Xbox e o transporte atual, interrompe os comandos locais, esconde a superfície e silencia áudio e microfone enquanto o catálogo está à frente. A retomada volta à mesma alocação. Se o transporte cair, usa a recarga existente da mesma sessão. Se a alocação expirar, o botão de retomada é removido.
- Na retomada, o upscaling nativo e o FSR usam as preferências atualizadas. A mudança de resolução envia a solicitação `userRequestedResolutionUpdate` no canal de controle. O tamanho real depende do vídeo devolvido pelo serviço. As opções de vídeo que dependem de outra sessão continuam sujeitas à configuração ativa.
- A sessão existe na Activity e no serviço Xbox. O recurso não cria save do jogo, não pausa o jogo no servidor e não mantém a alocação após o encerramento do processo. Testar alterações de resolução e manutenção da posição com serviço e aparelho reais.
- Passaram 53 testes direcionados e lint locais. O build do commit `e481b68dcc27a542c3bddfbdf67cfcefb3748fde` passou 883 testes JVM, lint, traduções e validadores gráficos. [Build 44847165182](https://github.com/Ricardex742/xCloudNative/actions/runs/44847165182)
- O APK baixado mantém o certificado permanente, minSdk 24, launcher Android TV e depuração desabilitada. APK SHA-256 `9c7c1bab769b404384971a060f0a039c2979a6adb10e371dcc59ab01b7008377`. ZIP SHA-256 `accd531c6de087927885b8413b0fa2d0c769ef877d69c7de013d364e3f83778c`. [Artefato assinado](https://github.com/Ricardex742/xCloudNative/actions/runs/44847165182/artifacts/14683389977)

## Login Microsoft pelo navegador e por QR Code

- A versão **0.41.5-device-login**, código 117, usa a autorização por código de dispositivo também em **Entrar com Microsoft**. A tela mostra o código e permite copiá-lo e abrir a página oficial no navegador do aparelho. O QR Code continua disponível em **Entrar com QR Code**.
- O fluxo anterior enviava uma URI de retorno sem correspondência no cadastro do cliente OAuth. A nova solicitação usa o endpoint de código de dispositivo sem `redirect_uri`. Uma consulta sem credenciais ao endpoint de produção retornou HTTP 200 e uma página de verificação da Microsoft. A aprovação com uma conta real permanece pendente.
- Endereços de aprovação precisam usar HTTPS e um host da Microsoft. O código só vai para a área de transferência após a ação do usuário. As credenciais salvas continuam usando o cliente e a renovação existentes.
- A consulta da aprovação mantém o código ativo durante falhas temporárias de DNS, conexão ou disponibilidade da Microsoft. Usa o intervalo original do provedor como mínimo, aumenta a espera em falhas consecutivas e respeita `Retry-After`. A tela continua exibindo o código até a aprovação ou a expiração. Negativas da Microsoft encerram a tentativa.
- A versão **0.41.7-login-retry**, código 119, passou 887 testes JVM, lint, traduções e verificações gráficas no commit `6a0daad370dbcc294fdb82439f76660cfdd6dc3c`. A retomada com o mesmo código após DNS indisponível foi simulada. A confirmação no aparelho permanece pendente. O APK baixado mantém a assinatura permanente, minSdk 24, launcher Android TV e depuração desabilitada. APK SHA-256 `f8ed930ee9a69ed51dc562bf196fb8ffb20c1077e2484af39cf25e3e8aaf9610`. [Build 44942687302](https://github.com/Ricardex742/xCloudNative/actions/runs/44942687302) · [Artefato assinado](https://github.com/Ricardex742/xCloudNative/actions/runs/44942687302/artifacts/14722218463)
- Passaram 61 testes direcionados e lint localmente. O build do commit `30b8cd6a3bed366d6357d0f713b3b313ddd16f87` aprovou 879 testes JVM, lint, traduções e verificações gráficas. [Build 44913858055](https://github.com/Ricardex742/xCloudNative/actions/runs/44913858055)
- O APK baixado mantém o certificado permanente, minSdk 24, launcher Android TV e depuração desabilitada. APK SHA-256 `44a4c500dcf6819119c1fade6ed200d28b5539e2f2c95b01fcf0068f0a5354f0`. ZIP SHA-256 `7a4b2fc130e4bfffc86de0f2b6eeec08d1957ab7028a17eafe2376d6cc25f8d3`. [Artefato assinado](https://github.com/Ricardex742/xCloudNative/actions/runs/44913858055/artifacts/14710544435)

## Revisão de catálogo e manutenção da sessão

- **Transmita seu jogo** consulta as licenças da galeria ao abrir a aba e prioriza compras confirmadas, seguidas por jogos sem compra confirmada pelo serviço e, por último, licenças indeterminadas. Dentro de cada grupo, usa o título em inglês do Store com comparação alfabética dos EUA e recorre ao nome exibido quando o título em inglês está indisponível. O ✓ e a descrição acessível aparecem somente na compra confirmada para o ID exato do produto.
- A navegação vertical conserva o foco dentro da grade durante a rolagem e restaura pelo identificador do jogo quando as licenças reordenam a aba. A busca do catálogo abre com o teclado recolhido. Confirmar o campo abre o teclado e Voltar/B pode fechá-lo. Segurar X no catálogo limpa a busca aplicada. Dentro da busca, segurar X limpa o campo para edição.
- HTTP 401 no keep-alive do Cloud Gaming permite uma renovação da autorização da mesma conta e nova tentativa na alocação original. A identidade e o endereço da alocação são validados antes de usar a nova autorização. O caso de recuperação é simulado no teste de sinalização. Partida física e comportamento do serviço após uma recusa real seguem sem validação.
- O build de **0.41.6-catalog-session**, código 118, usou o commit `6d6523cc8a09646d5621d8ed191e3ca5770e5701` e aprovou 884 testes JVM, lint, traduções e verificações gráficas. O APK baixado mantém a assinatura permanente, minSdk 24, launcher Android TV e depuração desabilitada. O SHA-256 do APK é `b2c281a1339aced58e0f534a7ab26762227bb262c7d1c22472b5932cfe859c09`. [Build 44917841893](https://github.com/Ricardex742/xCloudNative/actions/runs/44917841893) · [Artefato assinado](https://github.com/Ricardex742/xCloudNative/actions/runs/44917841893/artifacts/14712911886)

## Compras da conta e toque no celular

- A verificação de compras usa o snapshot autenticado de **Content Access**, também usado na consulta de horas. O leitor extrai as licenças diretas da conta por ID de produto. Compra, assinatura e acesso compartilhado têm indicadores próprios. A aba mostra o ✓ para licença de compra confirmada e informa no rodapé quando nenhuma licença foi confirmada. A aplicação a uma conta Xbox real permanece pendente. [Xbox Cloud Gaming](https://www.xbox.com/pt-BR/play)
- Botões e capas do celular executam o clique no primeiro toque completo. O toque usa a entrega nativa do Android para preservar rolagem, cancelamento e toque longo. A navegação por controle continua usando o foco normal.
- A versão **0.41.8-ownership-touch**, código 120, passou 887 testes JVM, lint, traduções e verificações gráficas. O APK baixado foi conferido com a assinatura permanente, minSdk 24, launcher Android TV e depuração desabilitada. O teste de toque usou eventos Android em modo de toque e a compra foi verificada com respostas simuladas. O SHA-256 do APK é `02eb22b28e926777428d0ff96a8b5f3c79af7b44aef34eb85bfcbca72e387886`. [Build 44945749658](https://github.com/Ricardex742/xCloudNative/actions/runs/44945749658) · [Artefato assinado](https://github.com/Ricardex742/xCloudNative/actions/runs/44945749658/artifacts/14724340933)

## Jogos recentes na tela inicial da TV

- Na branch `feat/global-image-sharpness`, a versão **0.50.7-tv-recent** (código 175) oferece **Configurações → Geral → Jogados recentemente na TV**. A ativação pede ao launcher a exibição de um canal Android TV com até dez capas. A seleção usa o histórico local da conta, confirma cada jogo pelo catálogo autorizado e atualiza a ordem no primeiro quadro apresentado de uma partida na nuvem.
- `HomeShortcuts` usa um ID de canal exclusivo para os recentes. Os cartões abrem pelo `GameLaunchLink`, com validação do jogo após autenticação. Sair da conta limpa os cartões e desativar o recurso remove o canal. A integração usa programas de jogo de um canal próprio, de acordo com a API Android TV.
- Quando recentes é o único canal do app, o pedido manual tenta primeiro a API de canal padrão do Android, mesmo que exista uma tela de confirmação registrada. Se o provedor mantiver o canal oculto, o fluxo usa a confirmação do launcher. O app verifica o estado devolvido pelo provedor. A exibição da fileira na TCL P755 ainda depende de teste físico.
- O app anuncia a categoria de jogos e fornece um identificador estável para cada programa. A contagem é consultada no provedor de TV. O app aguarda uma eventual atualização de visibilidade após a confirmação e oferece o instalador de atalho por jogo se a fileira continuar oculta. A lista de serviços de filmes e séries do Google TV é independente deste canal.
- Para validar em aparelho, abra dois jogos até o primeiro quadro, solicite o canal e volte à tela inicial da TV. Confira a ordem, a abertura com o controle e a visibilidade após trocar de conta. O launcher decide a exibição. Na TCL P755, o resultado ainda precisa de confirmação em hardware real.

## Menu da partida, imagem por jogo e recentes na TV

O seletor de resolução usa o canal de controle WebRTC ativo. A resolução recebida vem das estatísticas da transmissão. O perfil do jogo pode herdar os ajustes do aparelho ou guardar uma combinação própria por conta e título. A ficha do catálogo consulta a estimativa de fila por GET na região da partida. O histórico combina recebimento, decodificação e apresentação. O catálogo só mostra o botão de retomada quando há uma sessão salva. Em uma abertura comum, o controle recebe foco no catálogo. Os cartões do canal de recentes continuam abrindo seus jogos pelo atalho do launcher. O comportamento do encoder Xbox e a navegação física do launcher exigem validação em aparelho.

A exportação de diagnóstico em TVs Android 10 ou mais recentes publica JSON em Downloads/xCLOUD pelo MediaStore. O Android móvel continua oferecendo o seletor de documentos e pode gravar em Downloads se o seletor estiver ausente. A exportação ao vivo inclui resolução pedida, recebida e estado do renderer. O comportamento no gerenciador de arquivos de cada TV precisa de validação em aparelho.

A saída direta é opt-in em **Configurações › Vídeo › Renderizadores**, logo acima de **Codec**. O Renderizador Nativo usa o caminho WebRTC/EGL. A Saída direta envia quadros H.264 de hardware do MediaCodec a uma SurfaceView própria, prioriza o decoder em modo de tempo real quando disponível e solicita playout de vídeo de 0 a 40 ms. Perfis de imagem, nitidez, ajustes de cor, filtros e geração de quadros ficam salvos para uso no Renderizador Nativo. A captura estática lê a Surface direta. A gravação e o miniplayer exigem o Renderizador Nativo. Falhas da Surface ou do decoder permitem tentar recarregar a transmissão no mesmo caminho. O diagnóstico registra a cadência de submissão local e o tempo de decodificação pelo PTS. A latência real e o jitter precisam ser medidos em aparelhos físicos.

O seletor está disponível em TVs, celulares e tablets com Android 10 ou superior. A preferência original de TV é reaproveitada nas atualizações. Se a Saída direta estiver selecionada e o aparelho, o modo de janela ou o Remote Play impedir seu uso, a sessão informa a indisponibilidade e a troca para o Renderizador Nativo é explícita.

A Surface da Saída direta usa a camada padrão de vídeo abaixo da janela do app. HUD, menus e indicadores do Android dependem da composição do sistema. A alteração preserva a saída de hardware do MediaCodec e as preferências de baixa latência. O teste de regressão verifica a camada configurada no Android 10. A composição do menu e do volume precisa ser confirmada em TV física.

A troca de resolução em jogo envia o pedido no canal de controle e observa novos quadros. Se a dimensão continuar diferente, o menu oferece renegociar áudio e vídeo na alocação Xbox existente com o perfil selecionado. Essa reconexão interrompe a mídia temporariamente. A resolução recebida continua sendo decidida pelo Xbox e as dimensões de 1080p e 1080p HQ são iguais.

## Estatísticas, fila no catálogo e acesso aos ajustes de vídeo

- O painel de estatísticas verifica se a tela de jogo está em primeiro plano antes de aceitar amostras. Sai da tela ao retornar ao catálogo, guardar a sessão, entrar no miniplayer ou deixar o app. O retorno à mesma partida mantém a escolha do painel. Os indicadores usam cartões compactos, com posição, tamanho e opacidade configuráveis. Os cantos superiores usam o recorte da tela e deixam espaço horizontal para os controles ativos.
- O catálogo mostra um ícone de relógio à esquerda da duração estimada da fila, por exemplo `17s`, junto do jogo selecionado. A consulta reutiliza o título, a conta e a região da ficha do jogo. A seleção precisa estabilizar para iniciar a consulta. Mudanças de título ou de janela descartam respostas pendentes. A indicação some quando a estimativa expira ou o serviço fica sem resposta para o título.
- Renderizadores, Codec, Fluidez e Ajuste automático da tela ficam em **Configurações › Vídeo**, logo abaixo de **Perfil da transmissão**. Os seletores usam as preferências já salvas. A posição do painel, a legibilidade na TV e o retorno de uma partida real ainda dependem de teste no aparelho.
- Cadência reduzida no controle neutro fica em **Configurações › Controles**, junto ao controle físico. A opção usa a mesma preferência de **Testes de desempenho** e vale na próxima partida elegível.
- O tamanho das estatísticas inclui 1 a 10 em passos de 1 e mantém 12, 14, 16, 18, 20 e 24. Os cartões reduzem a largura mínima e o preenchimento ao usar texto menor que 10.
- A proteção de cadência da geração considera amostras no primeiro plano com quadros gerados. Ao detectar queda sustentada no modo 30 → 60, tenta texturas menores antes de suspender. O diagnóstico preserva o primeiro motivo de suspensão por proteção. As verificações de prazo e de energia continuam ativas. A operação no aparelho físico permanece a validar.
- O Laboratório de imagem oferece um modo 30 → até 60 FPS sem suspensão por desempenho. O teste continua tentando depois de sobrecarga ou cadência insuficiente. Texturas menores, descarte individual de quadros fora do prazo, elegibilidade do aparelho e economia de energia continuam aplicáveis. A seleção entra em vigor na próxima partida, e o diagnóstico registra se a suspensão por desempenho está ativa.


## Estabilidade de vídeo e giroscópio

- A classe de vídeo compacta usa RAM reportada pelo Android, com limitação da saída dos escaladores a 1080p, caminho espacial de uma passagem mais leve e nitidez simples para os aparelhos elegíveis. A proteção reduz filtros e ampliação antes de desligar a nitidez simples. O ajuste salvo é mantido.
- Os dois caminhos compartilham a verificação das amostras do MediaCodec. A saída direta usa PTS de apresentação próprios para evitar colisões de timestamps do WebRTC. Tempos antigos de um segundo ou mais ficam no contador de amostras descartadas. A política de rede Padrão usa playout adaptativo em vídeo compacto. Jitter RTP e buffer medido continuam disponíveis no diagnóstico.
- O giroscópio testa outros nós e tipos de sensor compatíveis quando um registro fica sem amostras. Aparelho, controle e conexão real ainda precisam de validação.

## Saída automática dos perfis de imagem

- FSR, Linha Clara e Pulso de Cor usam o ajuste gradual quando a saída do escalador está em Automático e a proteção de desempenho está ligada. A base fica até 1080p. O vídeo compacto começa limitado também pelo quadro recebido. A escala preserva a geometria da imagem.
- A política considera memória, dimensão disponível da tela e cadência de submissão EGL em relação ao vídeo recebido. Pode experimentar saídas maiores durante a partida. Em TV compacta, a exceção de QHD usa o caminho espacial de uma passagem com margem de memória. A tentativa automática de 4K é reservada aos perfis espaciais em TVs com margem para os buffers. Filtros adicionais e geração de quadros restringem os testes.
- Queda sustentada de cadência, erro de tamanho da Surface e limites de energia, temperatura ou memória podem reduzir a saída. Um degrau reprovado fica bloqueado até reinicializar o perfil ou a sessão. O relatório registra `VIDEO_AUTO_QUALITY`, o tamanho solicitado, a Surface e a escala do filtro. As medidas são do app. A qualidade e a cadência do painel ainda exigem teste físico.

## Ciclo de captura do microfone

- O WebRTC controla o gravador e o encoder. A primeira ativação exige permissão Android, confirmação do chat pelo Xbox e sessão em primeiro plano. Silenciar bloqueia a captura pelo módulo de áudio. Preparar, aplicar ou reverter o SDP de voz ocorre fora da thread de interface e é serializado com a liberação do peer. Os parâmetros RTP do sender ficam sob controle do WebRTC. O modo de captura compatível usa VOICE_RECOGNITION com cancelamento de eco e supressão de ruído em software. Automático usa esse caminho em realme com Android 16 ou superior. A seleção vale na próxima partida.
- A validação física precisa cobrir a primeira ativação, alternâncias de mudo e o encerramento da partida com o microfone ativo.

## Gatilhos em controles Android

- Os códigos evdev BTN_TL2 e BTN_TR2 identificam gatilhos mesmo quando o layout Android os traduz para outros botões. Se o controle expuser eixos de gatilho, os eixos preservam valores analógicos. Em controles com gatilhos digitais, o estado persiste até soltar ou reiniciar o controle. O filtro opcional por controle aguarda 24 ms para correlacionar A, LB e RB com um sinal de gatilho do mesmo aparelho. A janela aplica-se aos botões ambíguos no app. Validar o Fire OS e o controle afetado em hardware.

## Continuação de vídeo após retirar o tema experimental

- A base retoma o código anterior ao tema experimental. O número de versão permanece crescente para atualizar instalações que receberam essa rodada. Preferência de tema que já não existe usa o tema padrão.
- O piloto de saída direta já envia H.264 por hardware do MediaCodec a uma SurfaceView. A próxima comparação deve manter resolução, codec e jogo e medir separadamente a espera de entrada do decoder, sua latência por quadro e a cadência de submissão da Surface. Comparar as mesmas condições em EGL ajuda a separar perdas e buffer de rede das esperas locais. Submissão à Surface não mede o painel.
- A geração continua no EGL. Para TV, investigar primeiro a escolha do caminho de 30 FPS nativos quando faltam timestamps e os callbacks têm jitter. Separar tempo de identificação do conteúdo, execução do interpolador, espera da GPU e descarte por prazo. Um perfil leve pode trabalhar em textura menor e manter o quadro original quando a síntese perde o prazo. Validar TCL e Multilaser antes de mudar o padrão ou ampliar a compatibilidade.
- No caminho de 30 FPS nativos, o gerador consulta o resultado de um pixel da máscara de cena após a sincronização da GPU que já existe. Quando a máscara aponta cena parada ou corte, entrega o quadro original à resolução recebida e não apresenta uma cópia reduzida do histórico. O contador `preserved originals` distingue esse caso de uma imagem sintética atrasada. A retomada em movimento tem teste automatizado. O custo da leitura e a estabilidade visual requerem teste físico.
- Quando o WebRTC entrega quadros sem horário de apresentação, a cadência de 30 FPS é confirmada por uma janela de chegadas que tolera oscilações curtas. Dois intervalos seguidos de taxa mais alta retiram essa classificação. Para os 30 FPS confirmados por chegada, o prazo de apresentação usa meio quadro nominal. O relatório conta falhas da geração separadamente das demais expirações. Verificar cadência, atraso e transição 30/60 no aparelho antes de concluir que a tela sustentou 60 FPS.
