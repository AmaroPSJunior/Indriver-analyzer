# Notas de atualização

Cada PR com mudanças perceptíveis para o usuário deve incluir um novo arquivo em `docs/release-notes/`.
Use um nome único (data e assunto, por exemplo `20270101-atualizador.md`) e tópicos curtos iniciados por `- `.
Descreva em português simples o que foi efetivamente entregue e validado, sem dados pessoais, segredos, links, logs, identificadores internos ou mensagens de commit.
Não altere fragmentos antigos: a publicação agrega somente os novos arquivos desde a última versão estável ancestral.
Se não houver fragmentos, a release informa que as notas não estão disponíveis. Fragmentos inválidos impedem a publicação.
O CI mantém as instruções de instalação e os requisitos de assinatura já existentes.
