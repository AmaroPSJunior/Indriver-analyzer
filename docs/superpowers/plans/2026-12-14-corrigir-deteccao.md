# Corrigir a detecção das corridas

**Objetivo:** separar as ofertas sem inventar embarque/destino, recuperar a leitura parcial quando possível e não abrir uma oferta ambígua.

1. Escrever e executar testes de regressão com ofertas fictícias: destino diferente com mesmo preço/embarque; segundo cartão sem selo; cartão sem âncoras após botão; embarque ausente; seleção com destino divergente ou ausente.
2. Corrigir separação e identidade no parser e na seleção existente. Manter limites de proteção e não aumentar o alcance dos gestos.
3. Isolar a captura OCR à janela já identificada, manter as coordenadas de tela e retirar conteúdo de tela do Logcat. Fazer os nós completarem uma leitura parcial apenas quando a correspondência da linha/endereço for confiável; não misturar cartões sem evidência.
4. Rodar testes JVM, teste do mapa, verificação do diff e compilação Android sem instalar. A falha observada no Samsung depende de validação física; nenhuma nova publicação nesta etapa.
