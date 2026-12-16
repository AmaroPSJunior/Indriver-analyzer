# Fixture de recusa automática para Endereço

Execute `node --test scripts/fixtures/endereco-recusa/direction-decline-fixture.test.cjs` a partir da raiz do repositório.

Roda somente sobre dados sintéticos; não há import de Android, navegador, web, APIs, rede ou motor de gestos. O único efeito é gravar a identidade da oferta fictícia em um vetor local. Não integra código de produção, CI de release nem APK.

O contrato exige observação confiável da interação, identidade original inequívoca, linhagem contínua do candidato, opt-in, janela/contexto verificados e revisão recente. O prazo nasce no primeiro render comprovado e não é prorrogado por cópias. Antes da decisão, o adaptador compara atomicamente a prova esperada com a última revisão. Não repete tentativas rejeitadas. Troca ou retorno de uma oferta ausente, duplicado, interação ou estado desconhecido bloqueiam a recusa.

Os limites de 1 s para a captura e 1,5 s para o atraso são valores conservadores **de teste**; não são homologados para o Samsung. A simulação demonstra os casos de decisão, não que uma integração externa forneça as provas ou permita ação atômica. Uma integração real só é elegível com observação confiável no Android padrão e prova de que a ação pertence ao mesmo cartão, sem interceptar os toques. Sem isso, não habilitar.
