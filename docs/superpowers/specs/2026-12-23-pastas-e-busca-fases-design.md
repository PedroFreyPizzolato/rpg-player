# Pastas e busca no modo Fases

Data: 2026-12-23 · Base: `master` 0.11.0 (`4a73d55`)

## Intenção

As músicas do modo Fases ficam numa lista única que só cresce, e achar uma vai ficando difícil.
O painel ainda mostra só as 25 primeiras (limite de opções de um select do Discord): da 26ª em
diante a música existe no arquivo, mas não aparece.

Queremos pastas que qualquer pessoa organiza, e uma busca que funcione dentro e fora delas.

## Objetivos

- Criar, renomear e apagar pastas; adicionar e tirar músicas. Sem restrição de cargo, como o painel hoje.
- A pasta guarda um **atalho música + preset**, não uma cópia. Aberta pela pasta, a música já vem
  com o preset escolhido.
- A mesma música pode estar em várias pastas, e duas vezes na mesma com presets diferentes.
- Buscar em todas as músicas, nas sem pasta ou dentro de uma pasta.
- Toda música cadastrada é alcançável pelo painel, sejam quantas forem.
- Excluir uma música pelo painel (hoje não existe).

## Fora do escopo

- Interface visual do player: projeto separado, depois deste.
- Subpastas, pastas por servidor, permissões por pasta, ordenação manual.
- Sugestões (autocomplete) no `/fase` e tocar uma pasta inteira em sequência.
- `/fase <nome>` continua igual: toca o primeiro preset, sem olhar pastas.

**Seria um fracasso se:** organizar pastas apagasse músicas ou fases, ou se um painel antigo aberto
editasse a música errada.

## Abordagens

| Caminho | Prós e contras |
|---|---|
| **A. Duas telas no painel: biblioteca e editor** (escolhida) | Cabe no limite de 5 linhas e serve para tocar e organizar. Custa um clique a mais para trocar de música. |
| B. Sugestões no `/fase` | O mais rápido para tocar, mas não organiza pastas e só existe no comando com barra. |
| C. Pastas no painel atual | Descartada: o painel já ocupa as 5 linhas de componentes. |

Escolhida pelo dono do projeto em 2026-12-23, junto com as regras abaixo.

## Dados

`phases.json` ganha uma lista opcional. Arquivo sem ela continua válido, sem migração.

```json
{
  "tracks": [ ... ],
  "folders": [
    { "name": "Combate",
      "items": [ { "track": "Paintress", "preset": "Chefe" } ] }
  ]
}
```

O atalho aponta por nome, legível e editável à mão como o resto do arquivo. Comparações de nome
ignoram maiúsculas, como já é hoje.

| Ação | Efeito nas pastas |
|---|---|
| Renomear música ou preset | Atualiza os atalhos, na mesma gravação |
| Excluir preset | O atalho passa ao primeiro preset restante, com aviso; se esse par já está na pasta, o repetido sai |
| Excluir música | Remove a música, os presets, as fases e os atalhos |
| Apagar pasta | Remove só a pasta e seus atalhos |
| Atalho órfão (arquivo editado à mão) | Não aparece na tela; continua no arquivo |

Como os atalhos dependem do nome, dois problemas atuais precisam ser corrigidos:

- **Nomes de música passam a ser únicos.** Hoje, criar uma faixa com nome já usado troca em silêncio a
  fonte da existente, e renomear pode gerar duas iguais. Os dois casos passam a ser recusados com mensagem.
- **Gravações passam a ser serializadas.** Cada edição lê, altera e grava o arquivo inteiro; duas ao
  mesmo tempo perdem uma delas. Uma trava única cobre ler + alterar + gravar em todas as edições.

Nome de pasta: obrigatório, único, até 100 caracteres.

## Telas

### Biblioteca

```
🎬 Biblioteca de fases
📁 Combate · 31 músicas · página 1/2
🔍 "pain" · 2 resultados                      (só com busca ativa)

[ Pasta: Combate ▾ ]                          Todas / Sem pasta / pastas
[ Escolha uma música ▾ ]                      até 25 por página
[🔍 Buscar] [✖ Limpar busca] [◀] [▶]
[➕ Nova pasta] [✏ Renomear] [🗑 Apagar pasta] [➕ Nova faixa]
```

- **Todas**: cada música uma vez, no primeiro preset. **Sem pasta**: músicas que não estão em nenhuma.
  **Pasta**: um item por atalho, com o preset na descrição.
- Pastas e músicas em ordem alfabética, só na tela. A ordem do arquivo não muda, porque o `/fase`
  usa a primeira ocorrência.
- Se as pastas não couberem num select, as opções finais levam às pastas anteriores ou seguintes.
- Renomear e Apagar ficam desativados em Todas e Sem pasta. Apagar pasta com itens pede confirmação.
- Sem resultados, o select de músicas sai e a tela diz o que foi procurado e onde.

### Editor

A tela atual, com a primeira linha (menu de faixas) substituída por navegação:

```
[ Preset: Chefe ▾ ]
[➕ Adicionar fase] [▶ Tocar] [🔗 Editar fonte] [📎 Vincular fonte atual]
[ Editar uma fase... ▾ ]
[ Excluir uma fase... ▾ ]
[↩ Voltar] [📁 Pastas] [🗑 Excluir música]
```

- **Voltar** retorna à mesma pasta, página e busca.
- **Excluir música** pede confirmação e informa quantos presets, e em quantas pastas ela está. Se ela
  estiver tocando, a reprodução atual não é interrompida pela exclusão.
- O botão **Fases** do player continua abrindo direto no editor quando a música atual está cadastrada,
  agora no preset que está tocando. Nos demais casos abre a biblioteca. `/fase` sem argumento abre a
  biblioteca.

### Pastas de uma música

```
📁 Paintress · preset Chefe
Marque as pastas que devem ter esta música com este preset.

[ ☑ Combate  ☐ Exploração  ☑ Campanha X ▾ ]   seleção múltipla, 25 por página
[◀] [▶] [➕ Nova pasta] [↩ Voltar]
```

O preset que vale é o que estava no editor; para outro, troca-se o preset lá antes. Salvar altera só as
pastas da página exibida e só o par música + preset em questão. **Nova pasta**, aqui, já cria com a
música dentro.

## Busca

Abre um campo de texto de até 30 caracteres. Procura o trecho no nome da música e do preset, ignorando
maiúsculas e acentos, no lugar aberto. Em **Todas** e **Sem pasta**, se só o preset combinar, o
resultado já aponta para ele. Trocar de pasta mantém a busca.

## Comportamento técnico já decidido

- **Componentes identificam música, preset e pasta por uma chave derivada do nome** (10 dígitos
  hexadecimais de SHA-256 do nome em minúsculas), não pela posição. Com exclusão, posições mudam, e um
  painel aberto por outra pessoa editaria a música errada. Se a chave não existir mais, o bot responde
  "não existe mais, reabra o painel" e nada é alterado.
- **O estado da tela (pasta, página, busca) viaja no id do componente**, com a busca por último por
  poder conter `:`. O painel sobrevive a reinícios. O id tem teto de 100 caracteres, daí os 30 da busca.
- Página fora do intervalo cai na última existente.
- A edição de fases continua por posição dentro do preset. Duas pessoas editando fases do mesmo preset
  ao mesmo tempo ainda podem se atrapalhar; é um limite atual, mantido.

## Deixado para quem implementar

Divisão em classes, textos exatos, e se a lógica de pastas fica num serviço próprio (o padrão do
`PresetService` sugere que sim).

## Pronto quando

1. Com 60 músicas, todas são alcançáveis pelo painel; com 60 pastas, também.
2. Criar, renomear e apagar pasta funciona, e apagar não altera `tracks`.
3. A música aberta pela pasta mostra e toca o preset do atalho.
4. Cada linha da tabela de efeitos tem teste.
5. Buscar `refrao` acha `Refrão`, nos três lugares.
6. Edições simultâneas são todas preservadas.
7. Um painel aberto antes de uma exclusão não edita outra música.
8. Nenhum id passa de 100 caracteres no pior caso.
9. O `phases.json` atual abre sem mudança, e os testes existentes passam.
10. Teste manual no Discord das três telas.
