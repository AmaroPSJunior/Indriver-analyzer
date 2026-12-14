# Filtro geográfico de direção

A direção é medida pela diferença entre a distância em linha reta da posição atual do motorista ao alvo e a distância do desembarque ao mesmo alvo. O alvo pode ser endereço ou ponto confirmado no mapa. Não há tempo estimado nem aceitação automática. Dado desconhecido ou diferença dentro da margem do GPS não autoriza gesto. Proteção de alta rentabilidade continua valendo.

- [x] Criar testes unitários para avanço parcial, afastamento mesmo com um embarque ruim, margem GPS, dados ausentes e proteção.
- [x] Usar a regra única no mapa e no serviço; revalidar alvo, proteção e posição antes do gesto, a partir de uma captura com cartão identificado.
- [x] Manter cadastro por endereço e adicionar seleção de ponto no mapa com confirmação.
- [ ] Rodar a suíte de lógica e os testes existentes do mapa; validar no Galaxy Tab S6 Lite mais tarde, parado e em ambiente de teste.
- [ ] Manter a main, a produção e os dispositivos intactos; não publicar APK.

## Validação no Samsung Galaxy Tab S6 Lite

O Amaro faz o teste físico, com o tablet e o carro parados. Não instalar sobre o app do dia a dia nem habilitar os dois leitores de acessibilidade ao mesmo tempo. Ao escolher o alvo, mantenha desligado o auto-ocultar por R$/km para isolar o teste de direção. Sem uma lista de demonstração autorizada, testar só a tela e cancelar antes de habilitar o filtro ao lado de ofertas reais.

1. Digitar um endereço e, separadamente, selecionar um ponto em **Endereço → Apontar no mapa → Usar ponto**. Verificar que cancelar deixa a chave desligada e que o pino aparece só após confirmação.
2. Com dados de demonstração, verificar uma corrida que aproxima sem terminar no alvo, uma no sentido oposto, e outra com endereço ilegível. Só a primeira aparece; apenas a segunda é dispensada.
3. Em um cenário que parece aproximar olhando só o embarque mas deixa o motorista mais longe no fim, confirmar que conta a posição atual. Testar ainda GPS ausente, desligar a chave, lista reordenada e proteção de alta rentabilidade ligada.
4. Registrar versão, se estava em tela dividida e resultado de cada caso. Não guardar captura com dados de passageiros.

Uma suíte de JVM não valida gestos, GPS real, permissões nem o comportamento em tela dividida.
