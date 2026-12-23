package com.jagrosh.jmusicbot.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jagrosh.jmusicbot.audio.PhaseConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A pasta guarda atalhos: nenhuma edição nela pode custar música, preset ou fase de alguém. */
class FolderEditingTest
{
    @TempDir Path dir;
    private String previousUserDir;
    private FolderService folders;
    private PhaseService phases;
    private PresetService presets;

    /** Mesmo isolamento do {@code PresetEditingTest}: sem ele a escrita cairia no arquivo real. */
    @BeforeEach
    void setUp() throws Exception
    {
        previousUserDir = System.getProperty("user.dir");
        System.setProperty("user.dir", dir.toString());
        folders = new FolderService();
        phases = new PhaseService(null);
        presets = new PresetService();
        write("""
            { "tracks": [
                { "name": "Crown", "source": "https://youtu.be/x", "presets": [
                    { "name": "Combate", "phases": [ { "name": "Inicio", "start": 0, "end": 30 } ] },
                    { "name": "Chefe",   "phases": [ { "name": "Drop", "start": 40, "end": 90 } ] } ] },
                { "name": "Paintress", "source": "https://youtu.be/y", "presets": [
                    { "name": "Exemplo", "phases": [ ] } ] } ] }
            """);
    }

    @AfterEach
    void tearDown()
    {
        System.setProperty("user.dir", previousUserDir);
    }

    private void write(String json) throws Exception
    {
        Files.writeString(dir.resolve(PhaseConfig.FILE_NAME), json);
    }

    private String file() throws Exception
    {
        return Files.readString(dir.resolve(PhaseConfig.FILE_NAME));
    }

    private static String tracksJson() throws Exception
    {
        return new ObjectMapper().writeValueAsString(PhaseConfig.load().tracks);
    }

    /** Os atalhos da pasta como {@code musica/preset}. */
    private static List<String> items(String folder) throws Exception
    {
        List<String> found = new ArrayList<>();
        for (PhaseConfig.Item item : PhaseConfig.load().folder(folder).items)
            found.add(item.track + "/" + item.preset);
        return found;
    }

    @Test
    @DisplayName("arquivo sem pastas carrega vazio e não ganha o campo ao gravar")
    void missingFoldersLoadsEmptyAndIsNotWritten() throws Exception
    {
        assertTrue(PhaseConfig.load().folders.isEmpty());
        assertNull(presets.create("Crown", "Outro", null));
        assertFalse(file().contains("\"folders\""));

        write("{ \"tracks\": [ ], \"folders\": null }");
        assertTrue(PhaseConfig.load().folders.isEmpty());
    }

    @Test
    @DisplayName("criar, renomear e apagar pasta não mexe nas músicas")
    void createsRenamesAndDeletesWithoutTouchingTracks() throws Exception
    {
        String before = tracksJson();
        assertNull(folders.create(" Combate ", "Crown", "Chefe"));
        assertEquals(List.of("Crown/Chefe"), items("Combate"));
        assertNull(folders.rename("Combate", "Batalha"));
        assertNull(PhaseConfig.load().folder("Combate"));
        assertEquals(List.of("Crown/Chefe"), items("Batalha"));
        assertNull(folders.rename("Batalha", "BATALHA"), "mudar só maiúsculas não é nome repetido");
        assertNull(folders.delete("batalha"));
        assertTrue(PhaseConfig.load().folders.isEmpty());
        assertEquals(before, tracksJson());
    }

    @Test
    @DisplayName("recusa nome vazio, longo demais ou repetido")
    void rejectsBadFolderNames() throws Exception
    {
        assertNull(folders.create("Combate", null, null));
        assertNull(folders.create("a".repeat(100), null, null));
        assertNotNull(folders.create("  ", null, null));
        assertNotNull(folders.create(null, null, null));
        assertNotNull(folders.create("a".repeat(101), null, null));
        assertNotNull(folders.create("combate", null, null));
        assertNotNull(folders.rename("Combate", " "));
        assertNotNull(folders.rename("Combate", "A".repeat(100)));
        assertNotNull(folders.rename("Não existe", "X"));
        assertNotNull(folders.delete("Não existe"));
        assertEquals(2, PhaseConfig.load().folders.size());
    }

    @Test
    @DisplayName("a mesma música entra duas vezes com presets diferentes")
    void sameTrackTwiceWithDifferentPresets() throws Exception
    {
        folders.create("Mesa", null, null);
        assertNull(folders.setMembership("Crown", "Combate", List.of("Mesa"), List.of("Mesa")));
        assertNull(folders.setMembership("Crown", "Chefe", List.of("Mesa"), List.of("Mesa")));
        assertNull(folders.setMembership("crown", "chefe", List.of("Mesa"), List.of("Mesa")));
        assertEquals(List.of("Crown/Combate", "Crown/Chefe"), items("Mesa"));
    }

    @Test
    @DisplayName("marcar pastas só altera as que estavam na tela, e só este preset")
    void membershipOnlyChangesShownFolders() throws Exception
    {
        folders.create("A", "Crown", "Combate");
        folders.create("B", "Crown", "Combate");
        folders.create("C", null, null);
        folders.setMembership("Crown", "Chefe", List.of("A"), List.of("A"));

        assertNull(folders.setMembership("Crown", "Combate", List.of("A", "C"), List.of("C")));
        assertEquals(List.of("Crown/Chefe"), items("A"));
        assertEquals(List.of("Crown/Combate"), items("B"), "fora da tela não muda");
        assertEquals(List.of("Crown/Combate"), items("C"));

        assertNotNull(folders.setMembership("Crown", "Sumiu", List.of("A"), List.of("A")));
        assertNotNull(folders.setMembership("Sumiu", "Combate", List.of("A"), List.of("A")));
    }

    @Test
    @DisplayName("renomear música ou preset leva os atalhos junto")
    void renamingTrackOrPresetUpdatesItems() throws Exception
    {
        folders.create("Mesa", "Crown", "Chefe");
        assertNull(phases.saveTrack("Crown", "CROWN", "https://youtu.be/x"));
        assertEquals(List.of("CROWN/Chefe"), items("Mesa"));
        assertNull(phases.saveTrack("Crown", "Coroa", "https://youtu.be/x"));
        assertNull(presets.rename("Coroa", "Chefe", "Boss"));
        assertEquals(List.of("Coroa/Boss"), items("Mesa"));
    }

    @Test
    @DisplayName("excluir preset passa o atalho para o primeiro que sobrou, sem repetir")
    void deletingPresetRepointsToFirst() throws Exception
    {
        folders.create("Uma", "Crown", "Chefe");
        folders.create("Duas", "Crown", "Chefe");
        folders.setMembership("Crown", "Combate", List.of("Duas"), List.of("Duas"));

        assertNull(presets.delete("Crown", "Chefe"));
        assertEquals(List.of("Crown/Combate"), items("Uma"));
        assertEquals(List.of("Crown/Combate"), items("Duas"));
    }

    @Test
    @DisplayName("excluir música leva só ela e os atalhos dela")
    void deletingTrackRemovesItemsOnly() throws Exception
    {
        folders.create("Mesa", "Crown", "Chefe");
        folders.setMembership("Paintress", "Exemplo", List.of("Mesa"), List.of("Mesa"));

        assertNull(phases.deleteTrack("crown"));
        assertEquals(1, PhaseConfig.load().tracks.size());
        assertEquals(List.of("Paintress/Exemplo"), items("Mesa"));
        assertNotNull(phases.deleteTrack("crown"));
    }

    @Test
    @DisplayName("nome de música repetido é recusado em vez de trocar a fonte da existente")
    void rejectsDuplicateTrackName() throws Exception
    {
        assertNotNull(phases.saveTrack(null, "crown", "https://youtu.be/outra"));
        assertEquals("https://youtu.be/x", PhaseConfig.load().tracks.get(0).source);
        assertNotNull(phases.saveTrack("Paintress", "Crown", "https://youtu.be/y"));
        assertEquals("Paintress", PhaseConfig.load().tracks.get(1).name);
        assertNull(phases.saveTrack("Crown", "Crown", "https://youtu.be/nova"));
    }

    @Test
    @DisplayName("edições simultâneas são todas preservadas")
    void concurrentEditsAllSurvive() throws Exception
    {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try
        {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 20; i++)
            {
                String name = "Pasta " + i;
                results.add(pool.submit(() -> folders.create(name, null, null)));
            }
            for (Future<String> result : results)
                assertNull(result.get());
        }
        finally
        {
            pool.shutdownNow();
        }
        assertEquals(20, PhaseConfig.load().folders.size());
    }

    @Test
    @DisplayName("nomes repetidos, vazios ou com espaço viram nomes únicos, sem perder nada")
    void messyNamesBecomeUniqueWithoutLosingData() throws Exception
    {
        write("""
            { "tracks": [
                { "name": "Boss", "source": "a", "presets": [
                    { "phases": [ ] }, { "name": "P", "phases": [ ] }, { "name": "p ", "phases": [ ] }, null ] },
                { "name": "boss ", "source": "b", "presets": [ { "name": "X", "phases": [ ] } ] },
                { "name": "Boss 2", "source": "c", "presets": [ { "name": "X", "phases": [ ] } ] },
                { "name": "", "source": "d" } ],
              "folders": [
                { "name": "Mesa ", "items": [ { "track": " Boss", "preset": "P " }, null,
                                              { "track": "Boss 2", "preset": "X" } ] },
                { "name": "mesa" }, { "name": "" }, null ] }
            """);
        PhaseConfig config = PhaseConfig.load();
        assertEquals(List.of("Boss", "boss 3", "Boss 2", "Sem nome"),
                config.tracks.stream().map(t -> t.name).toList(), "Boss 2 já existia e mantém os atalhos");
        assertEquals("b", config.tracks.get(1).source);
        assertEquals(List.of("Padrão", "P", "p 2"),
                config.tracks.get(0).presets.stream().map(p -> p.name).toList());
        assertEquals(List.of("Mesa", "mesa 2", "Sem nome"), config.folders.stream().map(f -> f.name).toList());
        assertEquals(List.of("Boss/P", "Boss 2/X"), items("Mesa"));

        assertNull(phases.deleteTrack("boss 3"));
        assertEquals("a", PhaseConfig.load().track("Boss").source, "apagou a certa, não a de mesmo nome");
    }
}
