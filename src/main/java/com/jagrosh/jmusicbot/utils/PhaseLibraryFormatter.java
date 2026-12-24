/*
 * Copyright 2026 John Grosh <john.a.grosh@gmail.com>.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.jagrosh.jmusicbot.utils;

import com.jagrosh.jmusicbot.audio.PhaseConfig;
import com.jagrosh.jmusicbot.service.FolderService;
import com.jagrosh.jmusicbot.utils.PhaseLibrary.Entry;
import com.jagrosh.jmusicbot.utils.PhaseLibrary.Page;
import com.jagrosh.jmusicbot.utils.PhaseLibrary.View;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.components.selections.SelectOption;
import net.dv8tion.jda.api.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.modals.Modal;
import net.dv8tion.jda.api.utils.messages.MessageEditBuilder;
import net.dv8tion.jda.api.utils.messages.MessageEditData;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static com.jagrosh.jmusicbot.utils.PhaseMessageFormatter.cut;

/**
 * As telas que cercam o editor de fases: a biblioteca (pastas, busca e páginas), as pastas de uma
 * música e as confirmações de exclusão.
 */
public final class PhaseLibraryFormatter
{
    /** Valor do select de pastas que troca a lista de pastas, em vez de abrir uma. */
    public static final String MORE_FOLDERS = "more:";
    /** No lugar do preset, no select de músicas, quando a faixa não tem nenhum. */
    public static final String NO_PRESET = "-";

    private PhaseLibraryFormatter()
    {
    }

    // ── biblioteca ───────────────────────────────────────────────────────────

    public static MessageEditData buildLibrary(PhaseConfig config, View view, String notice)
    {
        return buildLibrary(config, view,
                PhaseLibrary.pageOfFolder(config, view.folder(), PhaseLibrary.FOLDERS_PER_PAGE), notice);
    }

    public static MessageEditData buildLibrary(PhaseConfig config, View requested, int folderPage,
                                               String notice)
    {
        Page<Entry> page = PhaseLibrary.browse(config, requested);
        if (page == null)
            return buildLibrary(config, View.HOME, 0, "Essa pasta não existe mais.");
        View view = new View(requested.folder(), page.page(), requested.query());
        PhaseConfig.Folder folder = config.folderByKey(view.folder());

        List<ActionRow> rows = new ArrayList<>();
        rows.add(ActionRow.of(folderSelect(config, view, folderPage)));
        // um select sem opção nenhuma é inválido pro Discord
        if (!page.items().isEmpty())
            rows.add(ActionRow.of(trackSelect(page, view)));
        rows.add(ActionRow.of(
                Button.primary(id("search", "", view), "Buscar").withEmoji(Emoji.fromUnicode("🔍")),
                Button.secondary(id("clear", "", view), "Limpar busca").withEmoji(Emoji.fromUnicode("✖"))
                        .withDisabled(view.query().isEmpty()),
                pageButton(id("page", String.valueOf(page.page() - 1), view), "◀", page.page() == 0),
                pageButton(id("page", String.valueOf(page.page() + 1), view), "▶",
                        page.page() + 1 >= page.pages())));
        rows.add(ActionRow.of(
                Button.success(id("newfolder", "", view), "Nova pasta").withEmoji(Emoji.fromUnicode("📁")),
                Button.secondary(id("renfolder", "", view), "Renomear").withEmoji(Emoji.fromUnicode("✏"))
                        .withDisabled(folder == null),
                Button.danger(id("delfolder", "", view), "Apagar pasta").withEmoji(Emoji.fromUnicode("🗑"))
                        .withDisabled(folder == null),
                Button.success(id("newtrack", "", view), "Nova faixa").withEmoji(Emoji.fromUnicode("➕"))));

        return screen(view.query().isEmpty() ? "🎬 Biblioteca de fases" : "🔍 Busca: " + view.query(), describeLibrary(config, view, page, folder), notice, rows);
    }

    private static String describeLibrary(PhaseConfig config, View view, Page<Entry> page,
                                          PhaseConfig.Folder folder)
    {
        String place = "📁 **" + (folder != null ? cut(folder.name, 100)
                : PhaseLibrary.NONE.equals(view.folder()) ? "Sem pasta" : "Todas") + "**";
        boolean searching = !view.query().isEmpty();

        if (page.total() > 0)
            return place + " · " + page.total() + (searching ? " resultado(s)" : " música(s)")
                    + " · página " + (page.page() + 1) + "/" + page.pages()
                    + (searching ? "\n\n" + listResults(page) : "");
        if (searching)
            return place + "\nNada encontrado para **" + view.query() + "** aqui.";
        if (config.tracks.isEmpty())
            return "Nenhuma faixa cadastrada ainda. Use **➕ Nova faixa** para criar a primeira: informe"
                    + " o nome e a URL (ou caminho do arquivo).";
        return place + (folder == null ? "\nToda música já está em alguma pasta."
                : "\nPasta vazia. Abra uma música em **Todas**, escolha o preset e use **📁 Pastas**.");
    }

    /** Sem a lista na tela, a busca parecia não ter feito nada até alguém abrir o select. */
    private static String listResults(Page<Entry> page)
    {
        // cortes: 25 linhas assim ficam abaixo do teto de 4096 da descrição
        return page.items().stream()
                .map(entry -> "• **" + cut(entry.track().name, 80) + "**"
                        + (entry.preset() == null ? "" : " · " + cut(entry.preset().name, 40)))
                .collect(Collectors.joining("\n"));
    }

    private static StringSelectMenu folderSelect(PhaseConfig config, View view, int folderPage)
    {
        Page<PhaseConfig.Folder> page =
                PhaseLibrary.folders(config, folderPage, PhaseLibrary.FOLDERS_PER_PAGE);
        List<SelectOption> options = new ArrayList<>();
        options.add(SelectOption.of("Todas", PhaseLibrary.ALL)
                .withDefault(PhaseLibrary.ALL.equals(view.folder())));
        options.add(SelectOption.of("Sem pasta", PhaseLibrary.NONE)
                .withDefault(PhaseLibrary.NONE.equals(view.folder())));
        if (page.page() > 0)
            options.add(SelectOption.of("◀ Pastas anteriores", MORE_FOLDERS + (page.page() - 1)));
        for (PhaseConfig.Folder folder : page.items())
        {
            String key = PhaseConfig.key(folder.name);
            options.add(SelectOption.of(cut(folder.name, 100), key)
                    .withDescription(folder.items.size() + " música(s)")
                    .withEmoji(Emoji.fromUnicode("📁"))
                    .withDefault(key.equals(view.folder())));
        }
        if (page.page() + 1 < page.pages())
            options.add(SelectOption.of("▶ Mais pastas", MORE_FOLDERS + (page.page() + 1)));

        return StringSelectMenu.create(id("folder", "", view))
                .setPlaceholder("Escolha uma pasta...")
                .addOptions(options)
                .build();
    }

    private static StringSelectMenu trackSelect(Page<Entry> page, View view)
    {
        List<SelectOption> options = new ArrayList<>();
        for (Entry entry : page.items())
        {
            boolean hasPreset = entry.preset() != null;
            options.add(SelectOption.of(cut(entry.track().name, 100), PhaseConfig.key(entry.track().name)
                            + ":" + (hasPreset ? PhaseConfig.key(entry.preset().name) : NO_PRESET))
                    .withDescription(hasPreset ? "Preset: " + cut(entry.preset().name, 80) : "Sem preset"));
        }
        return StringSelectMenu.create(id("open", "", view))
                .setPlaceholder(view.query().isEmpty() ? "Escolha uma música..."
                        : "Escolha entre " + page.total() + " resultado(s)...")
                .addOptions(options)
                .build();
    }

    // ── pastas de uma música ─────────────────────────────────────────────────

    public static MessageEditData buildFolderPicker(PhaseConfig config, PhaseConfig.Track track,
                                                    PhaseConfig.Preset preset, View view, int requestedPage,
                                                    String notice)
    {
        PanelId scope = PhaseMessageFormatter.scope(track, preset, view);
        Page<PhaseConfig.Folder> page =
                PhaseLibrary.folders(config, requestedPage, PhaseMessageFormatter.MAX_SELECT_OPTIONS);
        List<PhaseConfig.Folder> marked = config.foldersWith(track.name, preset.name);

        List<ActionRow> rows = new ArrayList<>();
        if (!page.items().isEmpty())
        {
            List<SelectOption> options = page.items().stream()
                    .map(folder -> SelectOption.of(cut(folder.name, 100), PhaseConfig.key(folder.name))
                            .withDefault(marked.contains(folder)))
                    .toList();
            rows.add(ActionRow.of(StringSelectMenu
                    .create(scope.with("setfolders", String.valueOf(page.page())).encode())
                    .setPlaceholder("Em nenhuma pasta desta página")
                    .addOptions(options)
                    .setRequiredRange(0, options.size())
                    .build()));
        }
        rows.add(ActionRow.of(
                pageButton(scope.with("folders", String.valueOf(page.page() - 1)).encode(), "◀",
                        page.page() == 0),
                pageButton(scope.with("folders", String.valueOf(page.page() + 1)).encode(), "▶",
                        page.page() + 1 >= page.pages()),
                Button.success(scope.with("newfolder", "in").encode(), "Nova pasta")
                        .withEmoji(Emoji.fromUnicode("➕")),
                Button.secondary(scope.with("editor", "").encode(), "Voltar")
                        .withEmoji(Emoji.fromUnicode("↩"))));

        return screen("📁 " + cut(track.name, 200), "Preset: **" + cut(preset.name, 100) + "**\n"
                + (page.total() == 0
                        ? "Ainda não há pastas. Crie uma: esta música já entra nela, com este preset."
                        : "Marque as pastas que devem ter esta música com este preset. Para outro preset,"
                                + " volte e troque-o no editor.")
                + (page.pages() > 1 ? "\nPágina " + (page.page() + 1) + "/" + page.pages() : ""), notice, rows);
    }

    // ── confirmações ─────────────────────────────────────────────────────────

    public static MessageEditData buildDeleteTrackConfirm(PhaseConfig config, PhaseConfig.Track track,
                                                          PhaseConfig.Preset preset, View view)
    {
        PanelId scope = PhaseMessageFormatter.scope(track, preset, view);
        return screen("🗑 Excluir música?", "**" + cut(track.name, 200) + "** tem " + track.presets.size()
                        + " preset(s) e está em " + config.foldersWith(track.name, null).size()
                        + " pasta(s).\nOs presets e as fases dela serão apagados. Não dá para desfazer.", null,
                List.of(ActionRow.of(
                        Button.danger(scope.with("deltrackok", "").encode(), "Excluir música"),
                        Button.secondary(scope.with("editor", "").encode(), "Cancelar"))));
    }

    public static MessageEditData buildDeleteFolderConfirm(PhaseConfig.Folder folder, View view)
    {
        return screen("🗑 Apagar pasta?", "**" + cut(folder.name, 100) + "** tem " + folder.items.size()
                        + " música(s).\nSó a pasta é apagada: as músicas continuam em **Todas**.", null,
                List.of(ActionRow.of(
                        Button.danger(id("delfolderok", "", view), "Apagar pasta"),
                        Button.secondary(id("back", "", view), "Cancelar"))));
    }

    // ── modais ───────────────────────────────────────────────────────────────

    public static Modal searchModal(View view)
    {
        TextInput query = TextInput.create("query", TextInputStyle.SHORT)
                .setPlaceholder("Parte do nome da música ou do preset")
                .setValue(view.query().isEmpty() ? null : view.query())
                .setMaxLength(PhaseLibrary.MAX_QUERY)
                .setRequired(true)
                .build();
        return Modal.create(id("searchmodal", "", view), "Buscar música")
                .addComponents(Label.of("Buscar", query))
                .build();
    }

    /** {@code id} já traz a ação e se é pasta nova, nova com a música dentro ou renomeação. */
    public static Modal folderModal(PanelId id, String currentName)
    {
        TextInput name = TextInput.create("name", TextInputStyle.SHORT)
                .setPlaceholder("Combate, Exploração, Campanha X...")
                .setValue(currentName)
                .setMaxLength(FolderService.MAX_NAME)
                .setRequired(true)
                .build();
        return Modal.create(id.encode(), currentName == null ? "Nova pasta" : "Renomear pasta")
                .addComponents(Label.of("Nome", name))
                .build();
    }

    // ── util ─────────────────────────────────────────────────────────────────

    private static String id(String action, String extra, View view)
    {
        return new PanelId(action, extra, "", "", view).encode();
    }

    private static Button pageButton(String id, String arrow, boolean disabled)
    {
        return Button.secondary(id, Emoji.fromUnicode(arrow)).withDisabled(disabled);
    }

    private static MessageEditData screen(String title, String description, String notice,
                                          List<ActionRow> rows)
    {
        EmbedBuilder eb = new EmbedBuilder().setTitle(title).setDescription(description);
        if (notice != null && !notice.isEmpty())
            eb.setFooter(notice);
        return new MessageEditBuilder().setEmbeds(eb.build()).setComponents(rows).build();
    }
}
