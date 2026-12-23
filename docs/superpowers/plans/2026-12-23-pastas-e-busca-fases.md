# Pastas e busca no modo Fases: plano de implementação

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Organizar as músicas do modo Fases em pastas de atalhos música + preset e buscá-las pelo painel, sem limite de 25.

**Architecture:** `phases.json` ganha `folders`; toda edição passa por um único ponto com trava. A navegação (filtro, busca, paginação) é uma classe pura, sem Discord. O painel se divide em biblioteca, editor e pastas de uma música, com o estado inteiro da tela dentro do id de cada componente.

**Tech Stack:** Java 25+, JDA 6.7.0, Jackson, JUnit 5, Mockito, Maven.

**Spec:** `docs/superpowers/specs/2026-12-23-pastas-e-busca-fases-design.md`

## Global Constraints

- Branch `feature/pastas-busca-fases`, a partir de `master` (`4a73d55`). O CI só aceita `feature/<slug>`.
- Comentários e mensagens em português; comentário explica o porquê. Serviços devolvem a mensagem de erro, ou `null` em sucesso.
- Id de componente: até 100 caracteres. Mensagem: até 5 linhas. Select: até 25 opções, valores sem repetição.
- Nome de pasta: obrigatório, único sem diferenciar maiúsculas, até 100 caracteres. Busca: até 30.
- Testes só em `audio/`, `service/` ou `unit/`: o Surefire ignora as demais pastas em silêncio.
- Todo teste que grava usa `@TempDir` + `user.dir`, como `PresetEditingTest`. O `phases.json` real está fora do git e não pode mudar: compare o `md5sum` antes e depois.
- Não rodar `mvn package` nem `clean` com o bot aberto. Nunca apagar os JARs de `target/`.
- Um só `mvn` por vez: dois ao mesmo tempo disputam `target/`. O paralelismo vem do `forkCount`.

**Teste da tarefa:** `mvn -o test -Dtest='<Classes>'`
**Suíte completa:** `mvn -o test -DforkCount=3 -DreuseForks=true` (com mais processos, testes com prazo curto falham por falta de CPU; base: 1928 testes, 0 falhas, 3 ignorados)

## Review Focus

1. Painel aberto antes da atualização, com ids no formato antigo: pede para reabrir, sem erro e sem alterar nada (Tarefa 4).
2. Busca com `:` ou emoji: sobrevive à troca de página (Tarefa 2).
3. Página que deixou de existir após uma exclusão: mostra a última existente (Tarefa 2).
4. Renomear mudando só maiúsculas (`paintress` → `Paintress`): aceito, e os atalhos acompanham (Tarefa 1).
5. Música sem nenhum preset: aparece e abre, mas com **Pastas** desativado (Tarefas 2 e 3).

## Arquivos

| Arquivo | Papel |
|---|---|
| `audio/PhaseConfig.java` (alterar) | Pastas no arquivo, chaves, edição com trava |
| `service/FolderService.java` (criar) | Criar, renomear, apagar, marcar pastas |
| `service/PhaseService.java`, `service/PresetService.java` (alterar) | Nomes únicos, exclusão, atalhos acompanhando |
| `utils/PhaseLibrary.java` (criar) | Filtro, busca, ordem e paginação, sem Discord |
| `utils/PanelId.java` (criar) | Codifica e lê o id dos componentes do painel |
| `utils/PhaseLibraryFormatter.java` (criar) | Telas de biblioteca, pastas da música e confirmações |
| `utils/PhaseMessageFormatter.java` (alterar) | Editor com a nova navegação |
| `listener/PhaseInteractionListener.java`, `Bot.java` (alterar) | Rotear as ações e expor `getFolderService()` |

Caminhos relativos a `src/main/java/com/jagrosh/jmusicbot/`; testes, a `src/test/java/com/jagrosh/jmusicbot/`.

---

### Task 1: Pastas no arquivo e regras de edição

**Files:**
- Modify: `audio/PhaseConfig.java`, `service/PhaseService.java`, `service/PresetService.java`, `Bot.java`
- Create: `service/FolderService.java`
- Test: `service/FolderEditingTest.java` (criar); `audio/PhaseConfigTest.java`

**Interfaces (Produces):**
```java
// PhaseConfig
public List<Folder> folders;                        // vazio não é gravado; null no arquivo vira vazio
public static class Folder { public String name; public List<Item> items; }
public static class Item   { public String track; public String preset; }
public static String key(String name);              // 10 hex de SHA-256 do nome, trim + minúsculas (Locale.ROOT)
public Track trackByKey(String key);                // null se não existe; idem abaixo
public Folder folderByKey(String key);
public Folder folder(String name);
public Preset Track.presetByKey(String key);
public List<Folder> foldersWith(String track, String preset);  // preset null = qualquer preset
public interface Edit { String apply(PhaseConfig config); }    // erro, ou null para gravar
public static synchronized String edit(Edit edit);  // ler + aplicar + gravar; erro não grava
// FolderService
public String create(String name, String track, String preset); // track null = pasta vazia
public String rename(String oldName, String newName);
public String delete(String name);
public String setMembership(String track, String preset, List<String> shown, List<String> selected);
// PhaseService
public String deleteTrack(String name);
```

`load()` também passa a ser `static synchronized`: no Windows, ler durante o `Files.move` pode fazer a gravação falhar.

- [ ] **Step 1: Testes que falham.** `FolderEditingTest` parte de `Crown` com os presets `Combate` e `Chefe`:

| Teste | Afirma |
|---|---|
| `missingFoldersLoadsEmptyAndIsNotWritten` | arquivo sem `folders`, e com `"folders": null`, carrega lista vazia; após gravar, o texto não contém `"folders"` |
| `createsRenamesAndDeletesWithoutTouchingTracks` | `tracks` serializado é igual antes e depois |
| `rejectsBadFolderNames` | vazio, 101 caracteres e `combate` com `Combate` existente dão erro |
| `sameTrackTwiceWithDifferentPresets` | os dois itens ficam; repetir o mesmo par mantém um |
| `membershipOnlyChangesShownFolders` | pasta fora de `shown` mantém o item; o par com outro preset também |
| `renamingTrackOrPresetUpdatesItems` | inclui mudar só maiúsculas |
| `deletingPresetRepointsToFirst` | item vai ao primeiro preset restante; se o par já existe, sobra um |
| `deletingTrackRemovesItemsOnly` | faixa e atalhos somem, a pasta e outras faixas ficam |
| `rejectsDuplicateTrackName` | criar `crown` dá erro e a fonte original não muda; renomear outra para `Crown` dá erro |
| `concurrentEditsAllSurvive` | 20 `create` em 4 threads: todos `null` e 20 pastas no arquivo |

Em `PhaseConfigTest`: `keyIgnoresCaseAndHasTenHexDigits`.

- [ ] **Step 2:** Rodar `-Dtest='FolderEditingTest,PhaseConfigTest'`. Esperado: falha de compilação (`FolderService` não existe).
- [ ] **Step 3: Implementar.** Converter para `PhaseConfig.edit` todos os métodos que hoje fazem `load()` + `save()` em `PhaseService` (`saveTrack`, `linkCurrentSource`, `savePhase`, `deletePhase`, `applyMark`) e `PresetService` (`create`, `rename`, `delete`), mantendo as mensagens. Em `saveTrack`, a checagem de nome repetido só vale ao criar ou quando o nome muda de verdade, para que um arquivo antigo com nomes iguais ainda possa ter a fonte editada.
- [ ] **Step 4:** Rodar `-Dtest='FolderEditingTest,PhaseConfigTest,PhaseEditingTest,PresetEditingTest,PhasePlaybackMessageTest'`. Esperado: tudo passa.
- [ ] **Step 5:** Commit: `Pastas de atalhos no phases.json e edicoes com trava`

### Task 2: Navegação, busca e ids

**Files:**
- Create: `utils/PhaseLibrary.java`, `utils/PanelId.java`
- Test: `unit/utils/PhaseLibraryTest.java`, `unit/utils/PanelIdTest.java`

**Interfaces**
- Consumes: `PhaseConfig.key`, `folderByKey`, `Folder`, `Item`.
- Produces:
```java
// PhaseLibrary
public static final String ALL = "all", NONE = "none";
public static final int PAGE_SIZE = 25, FOLDERS_PER_PAGE = 21, MAX_QUERY = 30;
public record View(String folder, int page, String query) { public static final View HOME; } // ALL, 0, ""
public record Entry(PhaseConfig.Track track, PhaseConfig.Preset preset) {}                  // preset pode ser null
public record Page<T>(List<T> items, int page, int pages, int total) {}
public static Page<Entry> browse(PhaseConfig config, View view);   // null se a pasta não existe mais
public static Page<PhaseConfig.Folder> folders(PhaseConfig config, int page, int pageSize);
public static String cleanQuery(String raw);                       // trim, até MAX_QUERY sem partir emoji
// PanelId
public record PanelId(String action, String extra, String track, String preset, PhaseLibrary.View view) {
    public String encode();                    // phase:acao:extra:faixa:preset:pasta:pagina:busca
    public static PanelId decode(String id);   // null se não estiver nesse formato
}
```

- [ ] **Step 1: Testes que falham.**

| Teste | Afirma |
|---|---|
| `everyTrackIsReachable` | 60 músicas: páginas de 25, 25 e 10, sem repetição |
| `everyFolderIsReachable` | 60 pastas, 21 por página: 3 páginas |
| `sortsForDisplayOnly` | itens em ordem alfabética; `config.tracks` na ordem original |
| `searchIgnoresCaseAndAccents` | `refrao` acha `Refrão` em Todas, Sem pasta e numa pasta |
| `presetMatchPointsToThatPreset` | em Todas, buscar `chefe` devolve `Crown` no preset `Chefe`; buscar `crown`, no primeiro |
| `noneListsOnlyTracksOutsideEveryFolder` | |
| `folderUsesShortcutPresetAndSkipsOrphans` | órfão não aparece e continua em `config` |
| `pagePastTheEndFallsBackToLast` | página 9 de 2 vira a última; lista vazia dá página 0 de 1 |
| `missingFolderReturnsNull` | |
| `trackWithoutPresetIsListed` | `Entry.preset()` é `null` |
| `roundTripsQueryWithColonAndEmoji` | busca `a:b 🔥` volta igual |
| `worstCaseFitsDiscordLimit` | `presetmodal` + `rename`, chaves de 10, página 999 e busca de 30: até 100 caracteres |
| `oldFormatIsRejected` | `phase:add:0:1` devolve `null` |

- [ ] **Step 2:** Rodar `-Dtest='PhaseLibraryTest,PanelIdTest'`. Esperado: falha de compilação.
- [ ] **Step 3: Implementar.** Acentos com `java.text.Normalizer` (NFD) removendo `\p{M}`. `decode` usa `split(":", 8)`, com a busca por último. Duas músicas de mesmo nome num arquivo antigo contam como uma: a primeira.
- [ ] **Step 4:** Rodar de novo. Esperado: passa.
- [ ] **Step 5:** Commit: `Navegacao e busca da biblioteca de fases`

### Task 3: Telas

**Files:**
- Create: `utils/PhaseLibraryFormatter.java`
- Modify: `utils/PhaseMessageFormatter.java` (`buildPanel`, `panelComponents` e os modais `phaseModal`, `trackModal`, `presetModal`)
- Test: `unit/utils/PhasePanelScreensTest.java`

**Interfaces**
- Consumes: tudo da Tarefa 2; `PhaseConfig.foldersWith`.
- Produces:
```java
// PhaseLibraryFormatter
MessageEditData buildLibrary(PhaseConfig config, View view, String notice);           // pasta sumida: Todas, com aviso
MessageEditData buildLibrary(PhaseConfig config, View view, int folderPage, String notice);
MessageEditData buildFolderPicker(PhaseConfig config, Track track, Preset preset, View view, int page, String notice);
MessageEditData buildDeleteTrackConfirm(PhaseConfig config, Track track, Preset preset, View view);
MessageEditData buildDeleteFolderConfirm(Folder folder, View view);
Modal searchModal(View view);                                                         // campo "query"
Modal folderModal(PanelId id, String currentName);                                    // campo "name"
// PhaseMessageFormatter
MessageEditData buildPanel(PhaseConfig config, Track track, Preset preset, View view, String notice);
Modal phaseModal(PanelId scope, int phaseIndex, Phase existing, double start, double end);
Modal trackModal(PanelId scope, String existingName, String existingSource);
Modal presetModal(PanelId scope, String currentName, List<String> copyOptions);
```

Todos os ids do painel saem de `PanelId`. Ações, com `extra` entre parênteses:

| Tela | Ações |
|---|---|
| Biblioteca | `folder` (select: chave, `all`, `none` ou `more:<n>`), `open` (select: `<faixa>:<preset>`, `-` sem preset), `search`, `clear`, `page` (`<n>`), `newfolder`, `renfolder`, `delfolder`, `newtrack` |
| Editor | `selectpreset` (chave, `new`, `rename`, `delete`), `add`, `play`, `editsrc`, `linksrc`, `editphase`, `delphase`, `back`, `folders` (`0`), `deltrack` |
| Pastas da música | `setfolders` (página), `folders` (página), `newfolder` (`in`), `editor` (volta) |
| Confirmações | `deltrackok`, `editor`, `delfolderok`, `back` |
| Modais | `searchmodal`, `foldermodal` (`new`, `in`, `rename`), `trackmodal` (`new`, `edit`), `phasemodal` (índice), `presetmodal` (`new`, `rename`) |

Os ids do player (`next`, `pause`, `stop`, `mark`, `markto`, `jump`, `switchpreset`, `tophases`, `tonormal`, `panel`) não mudam.

- [ ] **Step 1: Testes que falham.** Um auxiliar percorre os componentes de cada tela e confere, sempre: até 5 linhas, até 25 opções por select, ids únicos de até 100 caracteres e valores sem repetição.

| Teste | Afirma |
|---|---|
| `everyScreenRespectsDiscordLimits` | auxiliar acima em todas as telas, com 60 músicas e 60 pastas, nomes de 200 caracteres e busca de 30 |
| `emptyLibraryStillBuilds` | sem músicas: sem select `open`, com **Nova faixa** |
| `noResultsNamesQueryAndPlace` | descrição contém a busca e `Combate` |
| `renameAndDeleteOnlyInsideAFolder` | desativados em Todas e Sem pasta |
| `editorKeepsLibraryPosition` | o id de `back` decodifica para a mesma `View` |
| `editorShowsShortcutPreset` | `buildPanel` com `Chefe` marca `Chefe` no select |
| `foldersDisabledWithoutPreset` | música sem preset |
| `pickerMarksOnlyFoldersWithThisPair` | mínimo de seleção 0; o mesmo nome com outro preset não vem marcado |
| `deleteConfirmStatesImpact` | texto traz a quantidade de presets e de pastas |

- [ ] **Step 2:** Rodar `-Dtest=PhasePanelScreensTest`. Esperado: falha de compilação.
- [ ] **Step 3: Implementar** conforme os esboços da spec. As cores e o formato do embed seguem o painel atual. Para o projeto compilar já nesta tarefa, adaptar no listener só as chamadas cujas assinaturas mudaram; o roteamento é da Tarefa 4.
- [ ] **Step 4:** Rodar de novo. Esperado: passa.
- [ ] **Step 5:** Commit: `Telas de biblioteca, pastas e editor`

### Task 4: Ligar as telas ao bot

**Files:**
- Modify: `listener/PhaseInteractionListener.java`, `service/PhaseService.java` (`buildPanelMessage`)
- Test: `unit/listener/PhaseInteractionListenerTest.java`

**Interfaces**
- Consumes: `bot.getFolderService()`, `PhaseService.deleteTrack`, telas da Tarefa 3, `PanelId.decode`.
- Produces: nada novo; `buildPanelMessage()` passa a devolver a biblioteca em `View.HOME`.

Regras:
- Ação do painel cujo id não decodifica, ou cuja faixa, preset ou pasta não existe mais: resposta efêmera `Isso não existe mais. Reabra o painel.`, sem editar nada. `back` é a exceção: cai em Todas, com aviso.
- `presetAt` deixa de ser usado no painel: preset sumido não pode virar o primeiro, porque uma exclusão atingiria o errado.
- `panel` abre o editor na faixa **e no preset** que tocam no modo fase, ou no primeiro preset se a música toca no modo normal; senão, a biblioteca.
- Trocar de pasta ou de busca volta à página 0 e mantém o resto da `View`.
- Excluir preset: o aviso informa em quantas pastas o atalho mudou. Contar com `foldersWith` antes de excluir.
- Pasta vazia é apagada direto; com itens, passa pela confirmação. Excluir música sempre confirma.
- Excluir música não chama `reloadIfPlaying` nem para o player.
- Criar pasta pela biblioteca abre a pasta criada; por `in`, volta às pastas da música.

- [ ] **Step 1: Testes que falham**, com eventos JDA simulados por Mockito e `phases.json` em `@TempDir`:

| Teste | Afirma |
|---|---|
| `oldPanelIdAsksToReopen` | `phase:add:0:1`: responde, não abre modal, arquivo igual |
| `stalePanelDoesNotTouchAnotherTrack` | música excluída por fora; `delphase` dela não altera as outras |
| `stalePresetDeleteIsRefused` | preset já excluído; `delete` não remove outro |
| `openingFromFolderUsesItsPreset` | `open` com o par de `Chefe` edita para o editor em `Chefe` |
| `panelOpensOnPlayingPreset` | `SegmentPlayer` em `Chefe` |
| `searchKeepsFolderAndResetsPage` | |
| `deletingTrackNeedsConfirmation` | `deltrack` não grava; `deltrackok` grava |
| `backToDeletedFolderFallsBackToAll` | |

- [ ] **Step 2:** Rodar `-Dtest=PhaseInteractionListenerTest`. Esperado: falhas nas asserções.
- [ ] **Step 3: Implementar.**
- [ ] **Step 4:** Rodar de novo e depois a suíte completa. Esperado: 0 falhas, mais testes que os 1928 da base, `md5sum` de `phases.json` igual.
- [ ] **Step 5:** Commit: `Biblioteca de fases com pastas e busca no painel`

### Task 5: Conferência no Discord

- [ ] **Step 1:** Pedir ao dono para fechar o bot. Copiar `phases.json` para `phases.json.antes-das-pastas`; não sobrescrever se já existir.
- [ ] **Step 2:** `mvn -o package -DskipTests` (a suíte acabou de passar na Tarefa 4). Esperado: `target/JMusicBot-0.11.0-All.jar` novo; os demais JARs continuam lá.
- [ ] **Step 3: O dono testa no Discord:**
  1. `/fase` abre a biblioteca com as 6 músicas.
  2. Criar uma pasta e colocar nela uma música com um preset que não seja o primeiro.
  3. Abrir pela pasta e tocar: usa esse preset.
  4. Buscar sem acento dentro da pasta e em Todas.
  5. Renomear o preset e conferir a pasta.
  6. Apagar a pasta: a música continua em Todas.
  7. Tocando uma música, o botão **Fases** abre o editor dela, e **Voltar** leva à biblioteca.
- [ ] **Step 4:** Corrigir o que aparecer, com teste antes. Push e PR só com autorização do dono.
