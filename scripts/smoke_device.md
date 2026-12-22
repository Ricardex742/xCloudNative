# Smoke em Android e Android TV

Use o APK assinado da branch de teste em um celular e em uma TV, incluindo Android 10 quando disponível. Execute com o catálogo visível, pois a atualização do pacote pode interromper a partida atual.

```sh
adb devices -l
scripts/smoke_device.sh caminho/app-release.apk SERIAL phone --repeats 5 --report phone.json
scripts/smoke_device.sh caminho/app-release.apk SERIAL_DA_TV tv --repeats 5 --report tv.json
```

O script verifica a assinatura, o manifesto e as arquiteturas do APK. Instala como atualização, resolve o launcher e observa a Activity depois de abrir o app a frio, ir ao launcher do sistema e retomar no mesmo processo. Use uma instalação sem conta para medir a abertura com a tela de login nas mesmas condições do CI. Para as rodadas de catálogo e partida, use uma conta e títulos de teste.

1. No catálogo em paisagem, use toque ou D-pad para chegar a Todos os jogos. Selecione um título, abra os ajustes, feche com X ou Voltar e confirme que a seleção voltou ao mesmo jogo.
2. Abra um título pela capa e por um atalho de launcher já instalado. Confira idioma e entrada planejados, controle físico desde o primeiro quadro e saída da fila com Voltar. Repita com outro modo de controle. Abra o último diagnóstico após a desistência e confira a origem e os marcos alcançados.
3. Durante uma partida, abra e feche os atalhos do jogo. Volte ao launcher do sistema e retome a Activity. Confirme que a imagem e o controle retornaram. Repita o teste com Recarregar transmissão e confira os marcos em outra geração do transporte, dentro da mesma tentativa.
4. Encerre a partida, volte ao catálogo e confirme o foco. Em Ajuda e diagnóstico, abra o último relatório e use Exportar diagnóstico para salvar o JSON numa pasta de teste. Confira origem, codec observado quando disponível, estágios e percentis. Cancelar o seletor de arquivos deve preservar o relatório.
5. Se houver tela preta, atraso perceptível ou perda de foco, registre o passo, os marcos do JSON e a ação que recuperou a interface. No relatório pós-partida, `timeline.transports[].incidents` registra a causa e o último marco do transporte, `timeline.transports[].cleanup` registra a liberação ao recarregar e `timeline.cleanup` registra a liberação no encerramento. No JSON de uma tentativa sem vídeo, esses campos ficam na raiz. Para comparar frame pacing e retorno ao catálogo, use Perfetto com as trilhas de UI, escalonamento e SurfaceFlinger suportadas pelo dispositivo.

Os marcos de superfície indicam submissão ao EGL ou à Surface direta. A latência até a exibição física e a latência de ponta a ponta exigem medição no aparelho.

## Comparar perfis de vídeo

Use o mesmo aparelho, título e trecho de jogo em execuções alternadas. Compare 1080p e 720p com Menor atraso e o mesmo codec solicitado. Registre também a resolução e o codec recebidos. Repita primeiro sem pós-processamento. Compare Compatibilidade em separado, pois o perfil também altera o codec, os efeitos e a cadência solicitada.

Para avaliar pacing, faça o par imediato e suave em Adaptativo, com geração e filtros desligados. Para avaliar a geração experimental, faça outro par com a mesma configuração de imagem e conteúdo de origem conhecido, usando material com movimento a 30 FPS, cadência de 60 FPS e menus estáticos. Reabra a partida após mudar a geração. No relatório, compare os quadros RTP, decodificados, descartados e submetidos ao EGL, o número de consultas de assinatura e o trabalho medido no processamento. Os contadores RTP cobrem intervalos válidos observados no primeiro plano. O total EGL cobre toda a tentativa.

Registre a taxa de atualização disponível, a rota de áudio, a temperatura e o consumo quando houver instrumentação. Use Perfetto para cadência de apresentação e câmera de alta velocidade para latência física. A lista HDR do Android informa a capacidade anunciada pela tela. Uma trilha HDR depende de sinalização da origem, negociação, decoder e compositor.


## Linha de base para desempenho

1. Rode o smoke com o APK de referência antes da candidata no mesmo aparelho e com as mesmas animações, temperatura inicial, versão do sistema e condição de login. Use a mesma quantidade de rodadas. Guarde os dois JSONs. Compare medianas e amplitudes de `coldStart`, `resume` e `coldStartPssKiB`. Valores ausentes representam campos que o Android não informou. PSS é uma amostra do processo após abrir a Activity. Os tempos vêm do Activity Manager.
2. Em aparelho físico, faça rodadas alternadas de 30 minutos nas duas versões com o mesmo jogo, controles, rede, região, codec negociado, resolução e efeitos. Faça também ciclos de iniciar, recarregar e sair. Compare crescimento do PSS entre ciclos, pausas de GC, tempo de CPU, atividade de GPU, cadência e tendências de temperatura. Use Perfetto e `dumpsys meminfo com.xcloud.tclnative` nas etapas equivalentes. Registre modelo, API, firmware, RAM, arquitetura e decoder efetivo. Registre energia apenas com medição disponível.
3. Registre encerramentos, ANRs e reinícios do aparelho com a etapa em que ocorreram. Para falhas recuperáveis, conte do primeiro sinal de falha até o vídeo e o controle voltarem. Use os marcos da sessão e uma fonte externa para medir a latência física do comando. Guarde logs de dispositivo em local privado e retire dados de conta antes de compartilhar.

O CI executa abertura e retomada do APK assinado nos emuladores Android 10 e 14, sem conta Xbox. Chips, decodificadores por hardware, HDMI, controles físicos e sessões longas exigem a mesma rodada em hardware real. Variações de tempo ou memória em um emulador não comprovam ganho em aparelhos físicos.

## Comparar os testes de desempenho

Em Vídeo e conexão, abra Avançado e depois Testes de desempenho. Ative uma opção por rodada e inicie uma nova partida com os mesmos ajustes de rede, vídeo e saída. O modo Compatibilidade usa os caminhos já estabelecidos.

- **Decoder H.264.** Em Adaptativo, compare o componente observado, o primeiro quadro e a recuperação na mesma alocação. Registre `DECODER_TRIAL` e `DECODER_RECOVERY`. A escolha de outro hardware exige o perfil negociado e o tamanho de vídeo na lista de capacidades. A preferência aprendida vale na partida atual e só surge após produzir quadro. Repita em firmware que tenha dois componentes capazes e em aparelhos com apenas um.
- **Fence.** Com geração de quadros ativa, compare `GPU_HANDOFF` e `VIDEO_EGL_CADENCE`, além dos contadores de quadros sintéticos e descartes. Use vídeo de movimento conhecido e com cortes. Se o fence não sinalizar na espera de 1 ms, a apresentação usa o quadro original. Se o driver recusar a operação, a produção volta à sincronização padrão. Compare o vídeo exibido e a latência de comando em aparelhos físicos.
- **Controle.** Com toque e entrada nativa de mouse/teclado desligados, compare dez minutos em repouso e dez minutos de uso com o mesmo controle. Registre `INPUT_CADENCE`, `INPUT_EDGE`, CPU da thread xCloud-Input e resposta física do jogo. Envie toques curtos e movimentos imediatamente após o repouso. Confira solturas e o retorno à cadência ativa. Repita com outro slot e com congestionamento reproduzível.
- **Áudio.** Compare a 100% com o mesmo trecho, rota e modo de áudio. `AUDIO_PCM` indica se o módulo registrou o callback. Observe utilização da thread de áudio, alocações, cortes e sincronia. Acima de 100% ao iniciar, o módulo usa o controle de picos. Se o callback estiver desligado, aumentar acima de 100% durante o jogo grava o ganho para a próxima partida. Compare também mute, microfone, Bluetooth e HDMI.

## APK de comparação por arquitetura e R8

Use um diretório ou checkout de teste e guarde uma cópia do APK universal antes de gerar a candidata. Para comparar o R8 independentemente da arquitetura, use apenas `-Pxcloud.trialReleaseShrink=true`. As opções funcionam na variante release. A chave fixa continua necessária para empacotar qualquer APK de distribuição.

```sh
gradle :app:assembleRelease -Pxcloud.trialReleaseAbi=arm64-v8a
python3 scripts/verify_apk_signing.py app/build/outputs/apk/release/app-release.apk \
  --require-nondebuggable --expected-abi arm64-v8a
scripts/smoke_device.sh app/build/outputs/apk/release/app-release.apk SERIAL phone \
  --expected-abi arm64-v8a --report teste-arm64.json
```

Faça atualização por cima do APK universal com a mesma identidade, ou use uma instalação de teste limpa. Registre tamanho do APK, DEX e bibliotecas e confirme login, primeiro vídeo, controle, criação e execução de atalho. Para aparelhos de páginas de 16 KiB, registre `adb shell getconf PAGE_SIZE` e a inspeção de alinhamento ZIP/ELF. Use a versão universal sem as propriedades experimentais como referência.

## Validar uma candidata de distribuição

O workflow de compilação gera o APK assinado e a evidência da revisão, dos testes JVM, do lint e das seis suítes gráficas. O recibo `release-validation.json` só é gerado quando os emuladores Android 10 e 14 abrem e retomam o mesmo APK. Os testes de emulador cobrem a abertura e a retomada da Activity. Os testes JVM usam fixtures simulados para sinalização, sessão e entrada.

Guarde o recibo e o APK da mesma execução. Confirme a assinatura da base e da candidata com `verify_apk_signing.py`. Use o hash do APK de referência para gerar o plano privado.

```sh
python3 scripts/compare_release_matrix.py draft --baseline-sha256 HASH_DA_BASE \
  --receipt release-validation.json --output /caminho/privado/plano.json
python3 scripts/compare_release_matrix.py prepare --plan /caminho/privado/plano.json \
  --output /caminho/privado/rodadas.json
python3 scripts/compare_release_matrix.py compare --plan /caminho/privado/plano.json \
  --results /caminho/privado/rodadas.json --output /caminho/privado/comparacao.json
```

1. Antes de `prepare`, preencha aparelho, API, RAM, ABI, firmware e condições por categoria. Registre título e trecho, plano de acesso sem dados de conta, rede, região, resolução e FPS solicitados, codec, efeitos, saída, entrada e áudio. Use as repetições da base para definir a margem absoluta de P95 de cada métrica, na unidade do campo. Uma margem opcional nula indica medição indisponível ou fora do cenário.
2. Registre pelo menos cinco aberturas a frio e cinco retomadas para cada versão. Use três rodadas pareadas de 15 minutos e uma sessão de 60 minutos por aparelho. Nos alvos mais frágeis, execute vinte ciclos de abrir, cancelar, recuperar, retomar e encerrar. Em cada ciclo, confira o retorno ao catálogo, o controle e a capacidade de iniciar outro jogo.
3. Preencha o componente de decodificação efetivo de cada versão, contadores de incidentes e as verificações funcionais com `pass` ou `fail`. Compare Dungeons, HUD oficial, controles, HDMI, atalhos, contas salvas e Remote Play nas categorias correspondentes. Use amostras pareadas e preserve o protocolo que produziu cada uma. Em `droppedFrames`, conte descartes em janelas de mesma duração. Preencha em `observedStream` o perfil recebido, largura, altura e Hz do display. Em `observedStream.receivedFps`, registre uma taxa por rodada, na mesma ordem de `pairedRunSeconds`, usando o delta de quadros RTP recebidos dividido pela duração observada do mesmo intervalo. Os pares podem divergir em até 1 FPS. Uma leitura ausente ou uma diferença maior deixa a comparação pendente. Registre o tamanho de página com `adb shell getconf PAGE_SIZE` no alvo de 16 KiB.
4. Revise o relatório por categoria. Células ausentes, sessões curtas ou amostras incompletas ficam pendentes. Uma falha já presente na base aparece separada de regressões da candidata. Para investigar um P95 pior, localize a etapa no diagnóstico de sessão, refaça a rodada pareada e congele um novo plano se mudar a candidata ou as condições.
5. Quando todas as categorias passarem, o comparador imprime o SHA-256 do APK aprovado. A publicação manual recebe esse SHA e confere também o recibo do CI, a revisão, a tag, a assinatura e os bytes do APK. Os registros de aparelho e os resultados das partidas permanecem privados.

Os nomes e as unidades das métricas seguem a [matriz do teste](release_matrix.json). Para validar uma região ou outro perfil, registre uma nova rodada com as condições correspondentes.

## Comparar o início da partida com o desempenho sustentado

Para exercitar a lógica sem montar o aplicativo nem o modelo de atalhos, use a tarefa JVM isolada. O arquivo de inicialização rejeita tarefas de empacotamento do APK e exclui a classe que cria e assina atalhos durante os testes. A validação normal de distribuição continua incluindo esses testes.

```sh
gradle -I scripts/no_apk_tests.gradle -x :app:prepareShortcutTemplate :app:verifyRuntimeArtifacts :app:testDebugUnitTest
python3 -m unittest discover -s scripts/tests
```

Use `python3 scripts/playback_baseline.py --plan` para obter uma matriz de trabalho. Salve o resultado em diretório privado. Atribua um código ao aparelho, à configuração e a cada tentativa, inclusive quando não chegar ao vídeo. Preencha o modelo de execução de cada cenário aplicável. Registre incompatibilidades e motivos para exclusão. O roteiro complementa `release_matrix.json` e não altera a validação de distribuição.

- **Referência.** Comece em Nativo, H.264, 1920 × 1080, sem efeitos ou geração. Se for necessário usar 1280 × 720, crie outro par nessa resolução. Na comparação com a Saída direta, selecione Menor atraso nos dois lados. Registre o modo efetivo do decoder. Repita a mesma cena com o mesmo controle, brilho, taxa ativa, energia, áudio, firmware, região e condição térmica inicial.
- **Carga.** Faça três pares de 15 minutos, alternando a ordem A/B, B/A e A/B. Em cada versão faça também uma sessão de uma hora, incluindo movimento contínuo, cena parada e retorno ao movimento. Separe os dois minutos iniciais, o aquecimento até dez minutos e os intervalos de 10–15, 15–30 e 30–60 minutos. A duração por si só não garante equilíbrio térmico. Registre a tendência e o sensor utilizado.
- **Variações.** Altere um fator por vez. Para cores e nitidez, compare desligado, 50% e 100% quando aplicável. Repita com geração automática em telas de 60, 90 e 120 Hz quando disponíveis. Avalie saídas de 1440p e 3840 × 2160 contra a mesma entrada. Confirme as dimensões de processamento, Surface e painel. Registre redução automática separadamente. Para tablets inclua rotação, para TVs inclua HDMI e para Fire TV registre firmware e mapeamento dos gatilhos.
- **Medição.** Execute `python3 scripts/playback_baseline.py --report CAMINHO_DO_JSON` com a exportação pós-partida. O relógio é o tempo monotônico desde o início do vídeo. A linha do tempo guarda até 240 amostras espaçadas inicialmente em cerca de dois segundos. `sampleStride` indica o intervalo em número de observações retidas a cada passo. O último ponto pode ficar fora da grade. Uma janela vazia indica ausência de dados. Os eventos têm limite próprio de 48. A amostragem pode omitir picos curtos.
- **Interpretação.** A CPU é o tempo do processo por segundo de relógio e pode exceder 1.000 ms/s em vários núcleos. `inputSchedulerMaxMs` é o maior atraso observado no intervalo corrente do agendador de envio. `thermalStatus` é um nível do Android, sem unidade de temperatura. Os contadores da geração podem reiniciar ao reconstruir o caminho de vídeo. Não some valores acumulados nem confunda `preserved` com o total de originais. As submissões ao EGL ou à Surface direta não medem a exibição física.
- **Trocas de imagem.** Confira em `profileChanges` as seleções registradas e a primeira aplicação observada em `applied`, quando houver. Uma troca rápida pode ficar sem confirmação. A lista de até 96 seleções é independente dos 240 pontos da curva. Se `profileHistoryAtCapacity` for verdadeiro, os pontos anteriores à primeira seleção retida ficam isolados porque o histórico pode estar incompleto.
- **Trechos comparáveis.** Em uma janela com `mixedImage` ou `mixedPath`, leia `runs` na ordem em que os trechos ocorreram. As medições e os deltas ficam dentro de cada trecho. Compare a imagem solicitada com a observada em `imageFilter`, incluindo etapa do FSR, tamanho de entrada, Surface e Laboratório. A ausência de um campo indica informação indisponível. Uma troca entre dois pontos interrompe o cálculo mesmo que o jogador volte ao mesmo perfil. Não atribua o intervalo da transição a nenhum dos perfis.
- **Geração.** Em `generationRuns`, compare os pontos retidos no mesmo segmento EGL, com a mesma cadência, meta, fase e frequência de tela observadas. Cada variação em `counterDeltas` cobre apenas o intervalo entre o primeiro e o último ponto indicado. Uma queda de contador ou lacuna nos dados da geração separa os trechos. Confira os originais, intermediários e repetições separadamente. `backlogSkips` conta decisões a favor dos originais por haver uma nova entrada. `backlogDiscards` indica quantas dessas decisões ocorreram com o intermediário pronto. A fila ainda pode substituir entradas pendentes, registradas em `replaced`.
- **Atraso local.** `snapshotDistributions` resume as leituras periódicas de P95. A espera na fila do interpolador (`queueP95Ms`) já faz parte do tempo até o envio do original (`originalSubmitP95Ms`). Os percentis das leituras não representam percentis calculados sobre todos os quadros da partida. Meça o controle até a tela separadamente.
- **Critérios.** Congele as margens por aparelho antes de comparar, usando a dispersão das repetições da base e a resolução dos instrumentos. Mantenha pendente toda comparação sem margens justificadas ou sem medições essenciais. Repita pares com mudança de decoder, rede, perfil ou diferença superior a 1 FPS recebido. Registre cada falha no denominador original. Para latência física use câmera de alta velocidade e o mesmo comando. Para áudio, consumo, temperatura, memória e apresentação, use instrumentos equivalentes em ambas as versões. Queda de cadência original, travamento, perda de controle ou piora além da margem não são compensados por quadros gerados.

### Saída direta na TV

Use o mesmo jogo e a mesma resolução nos dois modos do MediaCodec. Confira a rota efetiva de cada tentativa, inclusive o retorno automático ao modo síncrono. Guarde a sessão mesmo se o menu ficar invisível. Exporte o JSON depois da partida e execute `python3 scripts/playback_baseline.py --report arquivo.json` em diretório privado.

- Compare os intervalos em `directWindows` na entrada do decoder, no envio à Surface e nas notificações de renderização do MediaCodec. Observe intervalos menores que 8 ms junto de lacunas acima de 25, 33 e 50 ms. Notificações podem chegar em lotes ou faltar. A apresentação física requer medição externa.
- Repita a mesma cena com o controle em repouso, toques isolados separados por mais de 250 ms e movimento contínuo do analógico. Filme o controle e a tela juntos. Compare os quadros repetidos, a mediana e o p99 entre o comando e a primeira reação visível. Confira se há sequências piores mesmo quando a média melhora.
- Confira separadamente os modos síncrono e assíncrono na mesma cena. Em `feedback`, compare `matched`, `unmatched` e `betweenMatches` com `maxRenderUs`, `delayedCallbacks` e `maxCallbackDelayUs`. O campo `adjusted` conta os pedidos de horário à Surface. O limite de 3.000 µs de `maxLeadUs` vale para o pedido e a imagem pode aparecer uma atualização depois. Compare o atraso botão–tela por câmera externa. Em 30 FPS estáveis e telas de 120 Hz, espere envio imediato.
- Alterne movimento contínuo, uma interrupção breve e retomada. Filme a tela e o controle juntos. Compare repetições e tempo até a primeira reação visível nas mesmas condições antes e depois da retomada. Repita após mudar a frequência e voltar a 60 Hz. Uma notificação que ocupe o relógio pode deixar o PTS sem registro e aumentar `unmatched` mesmo com envio imediato.
- Salve um perfil de cor e confirme em `profileChanges` que `requested` mantém a escolha e `applied` registra Imagem original após um envio direto. Confira se há vídeo com o menu aberto, sem ativar FSR. Compare `menuOpened`, `menuDrawn` e `menuCommitted` quando a janela usa aceleração de hardware no Android 10 ou posterior. Confira o primeiro toque em Start ou Menu para centralizar e um segundo para voltar a jogar.
- Repita a abertura pelo catálogo e pelo atalho. Movimente o personagem, abra o menu, ligue as estatísticas e volte com B. Teste a reconexão do controle, a troca de foco e a retomada. Um desenho do painel registrado pelo app ainda pode ficar invisível na composição da TV.
- Verifique o último quadro após uma interrupção curta e a retomada sem troca de perfil. Compare os envios atrasados, as substituições por quadros mais recentes e as faltas de espaço na entrada. A taxa de substituições isolada não determina a fluidez.
