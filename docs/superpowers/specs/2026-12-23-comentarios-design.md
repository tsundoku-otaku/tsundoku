# Comentários de capítulo — design

Status: aprovado em 2026-12-23, com o pedido de permitir login e comentar quando a extensão suportar

## Intenção
Ler, dentro do app, o que os leitores comentaram no site da fonte sobre o capítulo.
Pedido do usuário: funcionar "que nem quando ele puxa o mangá ou novel", ou seja, a fonte
busca os dados e o app desenha a tela.

## Objetivos
- Funciona no leitor de mangá e no de novel.
- Extensões Kotlin e plugins JS (LNReader) podem fornecer comentários.
- Extensões antigas continuam funcionando sem mudança.

## Fora do escopo desta versão
- Curtir; comentários da obra inteira.
- Enviar comentários pela leitura padrão do WordPress (lá, o botão abre o site).
- Salvar comentários para ler offline.
- Código específico para um site: o app só entende sistemas de comentários comuns (pedido do usuário).
- Páginas seguintes do Disqus: só a primeira é lida.

## Abordagens
- A. Mostrar o site num painel: cobre muitos sites, mas com o visual do site.
- **B. A fonte puxa e o app mostra (escolhida pelo usuário)**: visual nativo; exige suporte por site.
- C. A agora e B depois: descartada, porque o usuário quer o nativo.

## O que o usuário vê
- Botão "Comentários" no leitor: na barra personalizável das novels (ligado por padrão) e na
  barra inferior do leitor de mangá.
- Painel que sobe de baixo com autor, data, texto, curtidas (se houver) e respostas recuadas.
- Spoilers marcados pela fonte ficam escondidos até o toque.
- Só busca quando o painel abre. Carrega mais ao chegar no fim da lista.
- Estados: carregando; nenhum comentário; erro com "Tentar de novo" e "Abrir no navegador".
- O botão aparece em toda fonte online; não aparece em fontes locais.
- Se a extensão permitir: campo para comentar e responder, e botão "Login" quando for preciso entrar.

## Como funciona (decisões minhas, a revisar)
1. **Contrato em `Source`** (`source-api`), com valores padrão, no mesmo modelo de `fetchPageText`:
   - `getChapterComments(chapter, page): CommentsPage`. O padrão lança `UnsupportedOperationException`,
     e aí o app usa a leitura padrão. Não precisa de um campo `supportsComments`.
   - `postChapterComment(chapter, text, parentId)`, também opcional.
   - `CommentsPage(comments, hasNextPage, canPost, loginUrl)`: a fonte diz se a pessoa já pode comentar
     e onde faz login. O login abre no WebView do app, que divide os cookies com as extensões.
2. **Plugins JS**: funções opcionais `plugin.parseComments(chapterPath, page)` e
   `plugin.postComment(chapterPath, text, parentId)`, detectadas com `typeof`, como `parsePage`.
3. **Leitura padrão para WordPress**: se a fonte não implementa comentários, o app baixa a página do
   capítulo e procura a lista de comentários padrão do WordPress. Sem isso nada apareceria no
   lançamento, porque nenhuma extensão atual fornece comentários. Se não achar, mostra
   "Esta fonte ainda não tem comentários" e "Abrir no navegador".
   Também lê wpDiscuz e Disqus, com as mesmas requisições que a página do site faz.
4. O HTML dos comentários é limpo antes de exibir: sem scripts; links abrem no navegador.
5. Cache em memória por capítulo enquanto o leitor está aberto.

## Testes
- Leitor de WordPress: respostas aninhadas, paginação, datas, página sem comentários.
- JSON dos plugins JS: completo, campos faltando, função ausente.
- Fonte antiga sem os métodos novos continua funcionando.

## Deixado para quem implementar
Nomes finais, ícone, textos em i18n e ajuste visual.
