# Validar tela dividida no Samsung Galaxy Tab S6 Lite

Faça os testes com o veículo parado. O Android escolhe em que lado abrir a janela adjacente; o Analyzer não usa APIs privadas para forçar uma troca. A verificação opcional só reutiliza a acessibilidade já ligada para o Analyzer; não exige que o usuário dê essa permissão para dividir a tela.

1. Com o tablet em paisagem e a preferência de abertura automática ligada, feche a dupla em Recentes e abra o Analyzer pelo ícone. Confirme que as duas janelas abrem. Repita com a preferência desligada: abrir sozinho não deve iniciar divisão.
2. Fora da divisão, toque no botão **Dividir tela**. Confirme que as duas janelas abrem, sem uma sequência de relançamentos. Se ficarem invertidas, com a acessibilidade já ligada, deve aparecer no máximo uma orientação depois de a tela se estabilizar.
3. Com **inDrive à esquerda / Analyzer à direita**, toque no botão e, separadamente, volte pelo ícone do Analyzer. Nenhuma janela deve ser reaberta ou trocada quando as duas já puderem ser identificadas.
4. Se a ordem sair invertida, toque no separador e escolha o ícone de trocar janelas. O nome e a disponibilidade variam com a versão da One UI. Se o menu oferecer adicionar o par ao painel de aplicativos, salve a dupla na ordem correta pelo próprio Samsung. Saia da divisão e valide que abrir o atalho do par restaura a mesma ordem.
5. Repita com orientação vertical. Uma divisão em cima/baixo não deve ser anunciada como inversão esquerda/direita. Em paisagem, sem a acessibilidade, o botão segue tentando dividir onde o Android permite; o app não pode confirmar a ordem pelos dois aplicativos e não deve emitir alerta de inversão automática. Não conceda permissões extras para testar.
