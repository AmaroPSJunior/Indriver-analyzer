# Diagnóstico seguro, schema 1
Inicie com o carro parado em Configurações & Ferramentas → Diagnóstico seguro. A faixa na tela indica gravação; encerre explicitamente para exportar. Uma sessão ativa dura no máximo 10 minutos; parada conserva registros por até 5 minutos para exportar. Apagar ou expirar limpa a memória; fechar o processo também. O arquivo escolhido no seletor Android só é escrito mediante ação explícita e fica sob controle do usuário.

O buffer guarda até 512 eventos e uma árvore reduzida a no máximo 128 nós por segundo, derivada da mesma leitura de acessibilidade usada na operação normal. Não coleta texto, imagens, números de preço, endereços, nomes, GPS, pacotes de outros apps, IDs de recursos/classes/janelas, hashes ou logs. Não há persistência automática, permissões adicionais ou envio de rede. Classifica só nós do pacote original reconhecido e Analyzer visível.

- Raiz: schemaVersion, appVersionCode e events.
- Cada evento: elapsedMs relativo ao início, stage/reason enums, count/secondaryCount (0–128), flags (0–63), generation/revision opcionais relativos à primeira observação (±1 milhão).
- TREE: nodes com parent (índice anterior ou -1), order (índice de irmão limitado a 127), role (categoria fixa), x/y (terços relativos da janela, ou OUTSIDE), flags: clicável 1, rolável 2, habilitado 4, selecionado 8, focalizável 16, password 32; truncated sinaliza limite.
- QUEUE: count total, secondaryCount presença positiva; flags 1/2/4 para presença nos três slots, 8/16/32 para confirmação nos três slots.
- SCAN: count linhas analisadas; flags ação atual 1, posição 2, projeção completa 4; motivo parcial/rejeição/vazio.
- BORDER: count contornos, flags máscara de slots; MAP: count entradas ou slot de rota desenhada.
- RECEIVER: flags preview 1, reconciliado 2; BROADCAST: count visíveis e presença positiva.
- EVENT: motivo CONTENT/WINDOW/HORIZONTAL/VERTICAL/SCROLL_UNKNOWN; LOGICAL_SCOPE: RESET quando observado.

Reproduza offline: `node scripts/diagnostic-replay.cjs caminho.json`. O validador rejeita campos livres, categorias desconhecidas, índices, contagens, relógios ou estruturas fora do contrato. Produz uma timeline e topologia sanitizada; coordenadas e conteúdo não são reconstruíveis. Uma fixture pode reproduzir transições lógicas e topologia, **não** o OCR exato, nomes/endereço, comportamento Android real ou autoridade de ação. Inspecione a privacidade antes de adicionar qualquer fixture ao repositório.

A timeline inclui as gerações/revisões relativas e o estado derivado de fila, receiver, mapa e bordas. Distingue leitura rejeitada, filtro, vazio confirmado, remoção de contorno por posição/toque, erro e saída de escopo; uma rejeição do receiver não altera seu estado aceito e apagar bordas não implica apagar o mapa. O teste sintético executa essa transição causal. As razões são observadas no respectivo ramo de produção e não inferidas a partir de um mapa vazio.

### Replay da política lógica real
O modo diagnóstico envolve a própria LogicalListSession, sem substituir suas decisões. LOGICAL_ADMISSION guarda contexto e relação de mesma janela (flag 1), allowVisual (2), allowComplete (4), rebindPhysical (8); count é transição ordinal NONE=0, SUSPEND=1, RESET=2. LOGICAL_INVENTORY guarda categoria, flags anterior presente (1), conhecido (2), Analyzer visível (4), decisionAtMs relativo ao início e transição. LOGICAL_COMMAND guarda suspend/reset explícito. Nenhum identificador de janela é salvo.
Valide com Node; para executar as decisões registradas no Kotlin real: `ANALYZER_TRACE_FIXTURE=/caminho/trace.json ./gradlew testDebugUnitTest --tests com.uberanalyzer.diagnostics.LogicalDiagnosticReplayTest.optionalExportedFixtureExecutesActualPolicyOffline`. O replay compara entradas/saídas da política e rejeita divergências. Começos truncados são marcados inconclusivos até LIST/EMPTY_LIST ou RESET_REQUEST; sem âncora não se afirma sucesso. Não executa gestos nem abre Android.

A autorização de exportação vale somente para a sessão parada que o usuário confirmou. Cada abertura do seletor registra uma chave efêmera exclusiva na ActivityResultRegistry; a chave e a permissão de sessão não entram no JSON. Cancelar, destruir/recriar a Activity, limpar ou expirar a sessão invalida o resultado antigo. A permissão é consumida uma única vez sob lock antes de copiar os registros. Nenhum callback pode exportar uma sessão posterior.
