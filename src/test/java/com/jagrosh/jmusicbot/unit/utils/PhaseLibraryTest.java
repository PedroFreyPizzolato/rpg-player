package com.jagrosh.jmusicbot.unit.utils;

import com.jagrosh.jmusicbot.audio.PhaseConfig;
import com.jagrosh.jmusicbot.utils.PhaseLibrary;
import com.jagrosh.jmusicbot.utils.PhaseLibrary.Entry;
import com.jagrosh.jmusicbot.utils.PhaseLibrary.Page;
import com.jagrosh.jmusicbot.utils.PhaseLibrary.View;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PhaseLibraryTest
{
    private final PhaseConfig config = new PhaseConfig();

    private void track(String name, String... presets)
    {
        PhaseConfig.Track track = new PhaseConfig.Track();
        track.name = name;
        for (String presetName : presets)
        {
            PhaseConfig.Preset preset = new PhaseConfig.Preset();
            preset.name = presetName;
            track.presets.add(preset);
        }
        config.tracks.add(track);
    }

    private void folder(String name, String... trackThenPreset)
    {
        PhaseConfig.Folder folder = new PhaseConfig.Folder();
        folder.name = name;
        for (int i = 0; i < trackThenPreset.length; i += 2)
            folder.items.add(new PhaseConfig.Item(trackThenPreset[i], trackThenPreset[i + 1]));
        config.folders.add(folder);
    }

    private List<String> browse(String folder, String query)
    {
        return labels(PhaseLibrary.browse(config, new View(folder, 0, query)));
    }

    private static List<String> labels(Page<Entry> page)
    {
        return page.items().stream()
                .map(e -> e.track().name + "/" + (e.preset() == null ? "-" : e.preset().name)).toList();
    }

    @Test
    @DisplayName("com 60 músicas, todas aparecem em alguma página")
    void everyTrackIsReachable()
    {
        for (int i = 0; i < 60; i++)
            track("Musica " + i, "P");
        List<String> seen = new ArrayList<>();
        List<Integer> sizes = new ArrayList<>();
        for (int page = 0; page < 3; page++)
        {
            Page<Entry> shown = PhaseLibrary.browse(config, new View(PhaseLibrary.ALL, page, ""));
            assertEquals(3, shown.pages());
            assertEquals(60, shown.total());
            sizes.add(shown.items().size());
            seen.addAll(labels(shown));
        }
        assertEquals(List.of(25, 25, 10), sizes);
        assertEquals(60, new HashSet<>(seen).size());
    }

    @Test
    @DisplayName("com 60 pastas, todas aparecem em alguma página")
    void everyFolderIsReachable()
    {
        for (int i = 0; i < 60; i++)
            folder("Pasta " + i);
        HashSet<String> seen = new HashSet<>();
        for (int page = 0; page < 3; page++)
            PhaseLibrary.folders(config, page, PhaseLibrary.FOLDERS_PER_PAGE).items()
                    .forEach(f -> seen.add(f.name));
        assertEquals(60, seen.size());
    }

    @Test
    @DisplayName("ordena só na tela: o /fase depende da ordem do arquivo")
    void sortsForDisplayOnly()
    {
        track("Zelda", "P");
        track("água", "P");
        track("Batalha", "P");
        assertEquals(List.of("água/P", "Batalha/P", "Zelda/P"), browse(PhaseLibrary.ALL, ""));
        assertEquals("Zelda", config.tracks.get(0).name);
    }

    @Test
    @DisplayName("a busca ignora maiúsculas e acentos nos três lugares")
    void searchIgnoresCaseAndAccents()
    {
        track("Refrão", "P");
        track("Outra", "P");
        folder("Mesa", "Outra", "P");
        assertEquals(List.of("Refrão/P"), browse(PhaseLibrary.ALL, "refrao"));
        assertEquals(List.of("Refrão/P"), browse(PhaseLibrary.NONE, "REFRÃO"));
        folder("Dois", "Refrão", "P", "Outra", "P");
        assertEquals(List.of("Refrão/P"), browse(PhaseConfig.key("Dois"), "frao"));
    }

    @Test
    @DisplayName("quando só o preset combina, o resultado já aponta para ele")
    void presetMatchPointsToThatPreset()
    {
        track("Crown", "Combate", "Chefe");
        assertEquals(List.of("Crown/Chefe"), browse(PhaseLibrary.ALL, "chefe"));
        assertEquals(List.of("Crown/Combate"), browse(PhaseLibrary.ALL, "crown"));
        assertTrue(browse(PhaseLibrary.ALL, "nada disso").isEmpty());
    }

    @Test
    @DisplayName("Sem pasta lista só o que não está em nenhuma")
    void noneListsOnlyTracksOutsideEveryFolder()
    {
        track("Dentro", "P");
        track("Fora", "P");
        folder("Mesa", "dentro", "P");
        assertEquals(List.of("Fora/P"), browse(PhaseLibrary.NONE, ""));
    }

    @Test
    @DisplayName("a pasta usa o preset do atalho e pula os órfãos sem apagá-los")
    void folderUsesShortcutPresetAndSkipsOrphans()
    {
        track("Crown", "Combate", "Chefe");
        folder("Mesa", "Crown", "Chefe", "Sumiu", "P", "Crown", "Sumiu");
        assertEquals(List.of("Crown/Chefe"), browse(PhaseConfig.key("Mesa"), ""));
        assertEquals(3, config.folders.get(0).items.size());
        assertEquals(List.of("Crown/Chefe"), browse(PhaseConfig.key("Mesa"), "chefe"));
    }

    @Test
    @DisplayName("página que deixou de existir vira a última")
    void pagePastTheEndFallsBackToLast()
    {
        Page<Entry> empty = PhaseLibrary.browse(config, new View(PhaseLibrary.ALL, 9, ""));
        assertEquals(0, empty.page());
        assertEquals(1, empty.pages());
        for (int i = 0; i < 30; i++)
            track("Musica " + i, "P");
        Page<Entry> last = PhaseLibrary.browse(config, new View(PhaseLibrary.ALL, 9, ""));
        assertEquals(1, last.page());
        assertEquals(5, last.items().size());
    }

    @Test
    @DisplayName("pasta que não existe mais devolve null")
    void missingFolderReturnsNull()
    {
        assertNull(PhaseLibrary.browse(config, new View(PhaseConfig.key("Sumiu"), 0, "")));
    }

    @Test
    @DisplayName("música sem preset aparece; nomes repetidos de arquivo antigo contam uma vez")
    void trackWithoutPresetIsListed()
    {
        track("Vazia");
        track("vazia", "P");
        assertEquals(List.of("Vazia/-"), browse(PhaseLibrary.ALL, ""));
    }

    @Test
    @DisplayName("a busca é aparada e cortada em 30 sem partir emoji")
    void cleansQuery()
    {
        assertEquals("", PhaseLibrary.cleanQuery(null));
        assertEquals("ab", PhaseLibrary.cleanQuery("  ab "));
        assertEquals("a".repeat(29), PhaseLibrary.cleanQuery("a".repeat(29) + "🔥"));
    }
}
