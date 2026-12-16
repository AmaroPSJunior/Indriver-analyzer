# Endereço: fixture Android sintético isolado

Este projeto Android separado existe apenas nesta branch de diagnóstico. Usa outro pacote, sem rede, serviço de acessibilidade, screenshots, acesso a outro app, dados de passageiros ou atualizador. Só existe variante debug; os controles agem exclusivamente na tela de teste. Build: `gradle -p tools/address-fixture assembleDebug`.

## Ensaios sem recusa externa
1. Abra a tela de teste. Inicie os 20 s. Ao zerar, confirme a mensagem de simulação e nenhuma ação externa.
2. Volte ao início e selecione o cartão no último segundo: o contador deve parar. Repita trocando a ordem dos cartões e colocando um novo ID no mesmo lugar sem mudar a aparência.
3. Ative o modo sem sinal semântico e inicie: deve aparecer "NÃO VERIFICADO". Em Android anterior ao 13, a identidade única dos nós não é exposta por este fixture; mantenha esse ponto como não verificado.
4. Vá para outra tela durante a janela: o contador deve parar.
5. O fixture mostra como construir um caso conhecido. Não prova nada sobre os nós, IDs e eventos emitidos pelo inDrive. Um diagnóstico no tablet somente parado, autorizado à parte e sem código de ação, precisa confirmar esses sinais antes de qualquer proposta de recusa automática.
