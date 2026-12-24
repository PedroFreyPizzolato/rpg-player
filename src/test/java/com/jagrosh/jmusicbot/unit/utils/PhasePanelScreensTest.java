package com.jagrosh.jmusicbot.unit.utils;

import com.jagrosh.jmusicbot.audio.PhaseConfig;
import com.jagrosh.jmusicbot.utils.PanelId;
import com.jagrosh.jmusicbot.utils.PhaseLibrary;
import com.jagrosh.jmusicbot.utils.PhaseLibrary.View;
import com.jagrosh.jmusicbot.utils.PhaseLibraryFormatter;
import com.jagrosh.jmusicbot.utils.PhaseMessageFormatter;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.selections.SelectOption;
import net.dv8tion.jda.api.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.utils.messages.MessageEditData;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PhasePanelScreensTest
{
    private final PhaseConfig config = new PhaseConfig();

    private PhaseConfig.Track track(String name, String... presets)
    {
        PhaseConfig.Track track = new PhaseConfig.Track();
        track.name = name;
        track.source = "https://youtu.be/x";
        for (String presetName : presets)
        {
            PhaseConfig.Preset preset = new PhaseConfig.Preset();
            preset.name = presetName;
            PhaseConfig.Phase phase = new PhaseConfig.Phase();
            phase.name = "Inicio";
            phase.end = 30;
            preset.phases.add(phase);
            track.presets.add(preset);
        }
        config.tracks.add(track);
        return track;
    }

    private PhaseConfig.Folder folder(String name, String... trackThenPreset)
    {
        PhaseConfig.Folder folder = new PhaseConfig.Folder();
        folder.name = name;
        for (int i = 0; i < trackThenPreset.length; i += 2)
            folder.items.add(new PhaseConfig.Item(trackThenPreset[i], trackThenPreset[i + 1]));
        config.folders.add(folder);
        return folder;
    }

    private static List<Button> buttons(MessageEditData message)
    {
        List<Button> found = new ArrayList<>();
        for (var row : message.getComponents())
            for (var component : ((ActionRow) row).getComponents())
                if (component instanceof Button button)
                    found.add(button);
        return found;
    }

    private static List<StringSelectMenu> selects(MessageEditData message)
    {
        List<StringSelectMenu> found = new ArrayList<>();
        for (var row : message.getComponents())
            for (var component : ((ActionRow) row).getComponents())
                if (component instanceof StringSelectMenu select)
                    found.add(select);
        return found;
    }

    private static Button button(MessageEditData message, String action)
    {
        return buttons(message).stream()
                .filter(b -> PanelId.decode(b.getCustomId()).action().equals(action)).findFirst().orElseThrow();
    }

    private static StringSelectMenu select(MessageEditData message, String action)
    {
        return selects(message).stream()
                .filter(s -> PanelId.decode(s.getCustomId()).action().equals(action)).findFirst().orElse(null);
    }

    private static List<String> defaults(StringSelectMenu select)
    {
        return select.getOptions().stream().filter(SelectOption::isDefault).map(SelectOption::getLabel).toList();
    }

    private static String description(MessageEditData message)
    {
        return message.getEmbeds().get(0).getDescription();
    }

    private static void assertFitsDiscord(MessageEditData message)
    {
        assertTrue(message.getComponents().size() <= 5);
        HashSet<String> ids = new HashSet<>();
        buttons(message).forEach(b -> assertTrue(ids.add(b.getCustomId()), b.getCustomId()));
        for (StringSelectMenu select : selects(message))
        {
            assertTrue(ids.add(select.getCustomId()));
            assertTrue(select.getOptions().size() <= 25);
            assertEquals(select.getOptions().size(),
                    select.getOptions().stream().map(SelectOption::getValue).distinct().count());
        }
        ids.forEach(id -> assertTrue(id.length() <= 100, id));
    }

    @Test
    @DisplayName("todas as telas cabem nos limites do Discord com o acervo cheio")
    void everyScreenRespectsDiscordLimits()
    {
        String[] presets = new String[30];
        for (int i = 0; i < presets.length; i++)
            presets[i] = "p".repeat(195) + i;
        for (int i = 0; i < 60; i++)
            track("m".repeat(195) + i, presets);
        for (int i = 0; i < 60; i++)
            folder("f".repeat(95) + i);
        PhaseConfig.Track track = config.tracks.get(0);
        PhaseConfig.Preset last = track.presets.get(29);
        View view = new View(PhaseConfig.key(config.folders.get(40).name), 999, "b".repeat(30));
        View all = new View(PhaseLibrary.ALL, 1, "m".repeat(30));

        for (MessageEditData screen : List.of(
                PhaseLibraryFormatter.buildLibrary(config, view, "aviso"),
                PhaseLibraryFormatter.buildLibrary(config, all, null),
                PhaseLibraryFormatter.buildLibrary(config, all, 1, null),
                PhaseMessageFormatter.buildPanel(track, last, view, "aviso"),
                PhaseLibraryFormatter.buildFolderPicker(config, track, last, view, 1, null),
                PhaseLibraryFormatter.buildDeleteTrackConfirm(config, track, last, view),
                PhaseLibraryFormatter.buildDeleteFolderConfirm(config.folders.get(0), view)))
            assertFitsDiscord(screen);

        PanelId scope = new PanelId("", "", PhaseConfig.key(track.name), PhaseConfig.key(last.name), view);
        assertTrue(PhaseMessageFormatter.presetModal(scope, last.name.substring(0, 100), List.of()).getId().length() <= 100);
        assertTrue(PhaseMessageFormatter.phaseModal(scope, 24, null, 0, 1).getId().length() <= 100);
        assertTrue(PhaseLibraryFormatter.folderModal(scope.with("foldermodal", "rename"), "x").getId().length() <= 100);
        assertTrue(PhaseLibraryFormatter.searchModal(view).getId().length() <= 100);
        assertEquals(1, defaults(select(PhaseMessageFormatter.buildPanel(track, last, view, null),
                "selectpreset")).size(), "preset além do teto do select ainda aparece marcado");
    }

    @Test
    @DisplayName("biblioteca vazia abre e deixa criar a primeira faixa")
    void emptyLibraryStillBuilds()
    {
        MessageEditData screen = PhaseLibraryFormatter.buildLibrary(config, View.HOME, null);
        assertEquals(null, select(screen, "open"));
        assertFalse(button(screen, "newtrack").isDisabled());
    }

    @Test
    @DisplayName("busca sem resultado diz o que procurou e onde")
    void noResultsNamesQueryAndPlace()
    {
        track("Crown", "Chefe");
        folder("Combate", "Crown", "Chefe");
        MessageEditData screen = PhaseLibraryFormatter.buildLibrary(config,
                new View(PhaseConfig.key("Combate"), 0, "xyz"), null);
        assertEquals(null, select(screen, "open"));
        assertTrue(description(screen).contains("xyz"));
        assertTrue(description(screen).contains("Combate"));
    }

    @Test
    @DisplayName("a busca muda o título e lista os resultados na própria tela")
    void searchResultsAreVisibleWithoutOpeningTheSelect()
    {
        track("Crown", "Chefe");
        track("Paintress", "Exemplo");
        MessageEditData screen = PhaseLibraryFormatter.buildLibrary(config,
                new View(PhaseLibrary.ALL, 0, "cro"), null);
        assertTrue(screen.getEmbeds().get(0).getTitle().contains("cro"));
        assertTrue(description(screen).contains("1 resultado(s)"), description(screen));
        assertTrue(description(screen).contains("Crown"), description(screen));
        assertTrue(description(screen).contains("Chefe"), description(screen));
        assertFalse(description(screen).contains("Paintress"), description(screen));
        assertTrue(select(screen, "open").getPlaceholder().contains("resultado"));

        MessageEditData plain = PhaseLibraryFormatter.buildLibrary(config, View.HOME, null);
        assertEquals("🎬 Biblioteca de fases", plain.getEmbeds().get(0).getTitle());
    }

    @Test
    @DisplayName("renomear e apagar só valem dentro de uma pasta")
    void renameAndDeleteOnlyInsideAFolder()
    {
        folder("Combate");
        for (String place : List.of(PhaseLibrary.ALL, PhaseLibrary.NONE))
        {
            MessageEditData screen = PhaseLibraryFormatter.buildLibrary(config, new View(place, 0, ""), null);
            assertTrue(button(screen, "renfolder").isDisabled());
            assertTrue(button(screen, "delfolder").isDisabled());
        }
        MessageEditData inside = PhaseLibraryFormatter.buildLibrary(config,
                new View(PhaseConfig.key("Combate"), 0, ""), null);
        assertFalse(button(inside, "renfolder").isDisabled());
        assertFalse(button(inside, "delfolder").isDisabled());
    }

    @Test
    @DisplayName("pasta apagada cai em Todas, com aviso")
    void missingFolderFallsBackToAll()
    {
        track("Crown", "Chefe");
        MessageEditData screen = PhaseLibraryFormatter.buildLibrary(config,
                new View(PhaseConfig.key("Sumiu"), 0, ""), null);
        assertEquals(List.of("Todas"), defaults(select(screen, "folder")));
        assertTrue(screen.getEmbeds().get(0).getFooter().getText().contains("não existe mais"));
    }

    @Test
    @DisplayName("o editor guarda o lugar da biblioteca e mostra o preset do atalho")
    void editorKeepsLibraryPositionAndPreset()
    {
        PhaseConfig.Track track = track("Crown", "Combate", "Chefe");
        View view = new View(PhaseLibrary.NONE, 2, "cro");
        MessageEditData screen = PhaseMessageFormatter.buildPanel(track, track.preset("Chefe"), view, null);
        assertEquals(view, PanelId.decode(button(screen, "back").getCustomId()).view());
        assertEquals(List.of("Chefe"), defaults(select(screen, "selectpreset")));
        assertTrue(screen.getEmbeds().get(0).getTitle().contains("Crown"));
    }

    @Test
    @DisplayName("música sem preset abre, mas não entra em pasta")
    void foldersDisabledWithoutPreset()
    {
        PhaseConfig.Track track = track("Vazia");
        MessageEditData screen = PhaseMessageFormatter.buildPanel(track, null, View.HOME, null);
        assertTrue(button(screen, "folders").isDisabled());
        assertFitsDiscord(screen);
    }

    @Test
    @DisplayName("a tela de pastas marca só as que têm este preset")
    void pickerMarksOnlyFoldersWithThisPair()
    {
        PhaseConfig.Track track = track("Crown", "Combate", "Chefe");
        folder("A", "Crown", "Chefe");
        folder("B", "Crown", "Combate");
        StringSelectMenu select = select(PhaseLibraryFormatter.buildFolderPicker(config, track,
                track.preset("Chefe"), View.HOME, 0, null), "setfolders");
        assertEquals(List.of("A"), defaults(select));
        assertEquals(0, select.getMinValues());
        assertEquals(2, select.getMaxValues());
    }

    @Test
    @DisplayName("a confirmação diz quantos presets e pastas a exclusão atinge")
    void deleteConfirmStatesImpact()
    {
        PhaseConfig.Track track = track("Crown", "Combate", "Chefe", "Outro");
        folder("A", "Crown", "Chefe");
        folder("B", "Crown", "Combate");
        String text = description(PhaseLibraryFormatter.buildDeleteTrackConfirm(config, track,
                track.presets.get(0), View.HOME));
        assertTrue(text.contains("3 preset(s)"), text);
        assertTrue(text.contains("2 pasta(s)"), text);
    }
}
