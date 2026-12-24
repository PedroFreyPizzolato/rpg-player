package com.jagrosh.jmusicbot.unit.listener;

import com.jagrosh.jmusicbot.Bot;
import com.jagrosh.jmusicbot.audio.AudioHandler;
import com.jagrosh.jmusicbot.audio.PhaseConfig;
import com.jagrosh.jmusicbot.audio.SegmentPlayer;
import com.jagrosh.jmusicbot.listener.PhaseInteractionListener;
import com.jagrosh.jmusicbot.service.FolderService;
import com.jagrosh.jmusicbot.service.PhaseService;
import com.jagrosh.jmusicbot.service.PresetService;
import com.jagrosh.jmusicbot.utils.PanelId;
import com.jagrosh.jmusicbot.utils.PhaseLibrary.View;
import com.jagrosh.jmusicbot.utils.PhaseLibraryFormatter;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.selections.SelectOption;
import net.dv8tion.jda.api.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.interactions.modals.ModalMapping;
import net.dv8tion.jda.api.managers.AudioManager;
import net.dv8tion.jda.api.modals.Modal;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;
import net.dv8tion.jda.api.utils.messages.MessageEditData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** O painel é de todos: o que uma pessoa apaga não pode fazer a tela de outra editar errado. */
class PhaseInteractionListenerTest
{
    private static final String GONE = "Reabra o painel";

    @TempDir Path dir;
    private String previousUserDir;
    private PhaseInteractionListener listener;
    private Guild guild;
    private AudioManager audioManager;
    private final FolderService folders = new FolderService();
    private final PresetService presets = new PresetService();
    private PhaseService phases;

    @BeforeEach
    void setUp() throws Exception
    {
        previousUserDir = System.getProperty("user.dir");
        System.setProperty("user.dir", dir.toString());
        Files.writeString(dir.resolve(PhaseConfig.FILE_NAME), """
            { "tracks": [
                { "name": "Crown", "source": "https://youtu.be/x", "presets": [
                    { "name": "Combate", "phases": [ { "name": "Inicio", "start": 0, "end": 30 } ] },
                    { "name": "Chefe",   "phases": [ { "name": "Drop", "start": 40, "end": 90 } ] } ] },
                { "name": "Paintress", "source": "https://youtu.be/y", "presets": [
                    { "name": "Exemplo", "phases": [ { "name": "Tenso", "start": 0, "end": 76 } ] } ] } ] }
            """);
        Bot bot = mock(Bot.class);
        phases = new PhaseService(bot);
        when(bot.getPhaseService()).thenReturn(phases);
        when(bot.getPresetService()).thenReturn(presets);
        when(bot.getFolderService()).thenReturn(folders);
        guild = mock(Guild.class);
        audioManager = mock(AudioManager.class);
        when(guild.getAudioManager()).thenReturn(audioManager);
        listener = new PhaseInteractionListener(bot);
    }

    @AfterEach
    void tearDown()
    {
        System.setProperty("user.dir", previousUserDir);
    }

    private static String id(String action, String extra, String track, String preset, View view)
    {
        return new PanelId(action, extra, track.isEmpty() ? "" : PhaseConfig.key(track),
                preset.isEmpty() ? "" : PhaseConfig.key(preset), view).encode();
    }

    private ButtonInteractionEvent click(String id)
    {
        ButtonInteractionEvent event = mock(ButtonInteractionEvent.class, RETURNS_DEEP_STUBS);
        when(event.getComponentId()).thenReturn(id);
        when(event.getGuild()).thenReturn(guild);
        when(event.isAcknowledged()).thenReturn(false);
        listener.onButtonInteraction(event);
        return event;
    }

    private StringSelectInteractionEvent choose(String id, StringSelectMenu menu, String... values)
    {
        StringSelectInteractionEvent event = mock(StringSelectInteractionEvent.class, RETURNS_DEEP_STUBS);
        when(event.getComponentId()).thenReturn(id);
        when(event.getGuild()).thenReturn(guild);
        when(event.isAcknowledged()).thenReturn(false);
        doReturn(List.of(values)).when(event).getValues();
        if (menu != null)
            doReturn(menu).when(event).getComponent();
        listener.onStringSelectInteraction(event);
        return event;
    }

    private ModalInteractionEvent submit(String id, String field, String value)
    {
        ModalInteractionEvent event = mock(ModalInteractionEvent.class, RETURNS_DEEP_STUBS);
        when(event.getModalId()).thenReturn(id);
        when(event.getGuild()).thenReturn(guild);
        when(event.isAcknowledged()).thenReturn(false);
        ModalMapping mapping = mock(ModalMapping.class);
        when(mapping.getAsString()).thenReturn(value);
        when(event.getValue(field)).thenReturn(mapping);
        listener.onModalInteraction(event);
        return event;
    }

    private String file() throws Exception
    {
        return Files.readString(dir.resolve(PhaseConfig.FILE_NAME));
    }

    private static List<StringSelectMenu> selects(List<?> rows)
    {
        return rows.stream().flatMap(row -> ((ActionRow) row).getComponents().stream())
                .filter(StringSelectMenu.class::isInstance).map(StringSelectMenu.class::cast).toList();
    }

    private static String chosen(List<?> rows, String action)
    {
        return selects(rows).stream()
                .filter(s -> PanelId.decode(s.getCustomId()).action().equals(action))
                .flatMap(s -> s.getOptions().stream()).filter(SelectOption::isDefault)
                .map(SelectOption::getLabel).findFirst().orElse(null);
    }

    private static MessageEditData edited(ButtonInteractionEvent event)
    {
        ArgumentCaptor<MessageEditData> captor = ArgumentCaptor.forClass(MessageEditData.class);
        verify(event).editMessage(captor.capture());
        return captor.getValue();
    }

    private static MessageEditData edited(StringSelectInteractionEvent event)
    {
        ArgumentCaptor<MessageEditData> captor = ArgumentCaptor.forClass(MessageEditData.class);
        verify(event).editMessage(captor.capture());
        return captor.getValue();
    }

    private static MessageEditData edited(ModalInteractionEvent event)
    {
        ArgumentCaptor<MessageEditData> captor = ArgumentCaptor.forClass(MessageEditData.class);
        verify(event).editMessage(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("painel aberto numa versão antiga pede para reabrir")
    void oldPanelIdAsksToReopen() throws Exception
    {
        String before = file();
        ButtonInteractionEvent event = click("phase:add:0:1");
        verify(event).reply(contains(GONE));
        verify(event, never()).replyModal(any(Modal.class));
        verify(choose("phase:selecttrack", null, "0")).reply(contains(GONE));
        assertEquals(before, file());
    }

    @Test
    @DisplayName("tela de música excluída não edita outra")
    void stalePanelDoesNotTouchAnotherTrack() throws Exception
    {
        phases.deleteTrack("Crown");
        String before = file();
        verify(choose(id("delphase", "", "Crown", "Combate", View.HOME), null, "0")).reply(contains(GONE));
        verify(click(id("deltrackok", "", "Crown", "Combate", View.HOME))).reply(contains(GONE));
        assertEquals(before, file());
    }

    @Test
    @DisplayName("excluir um preset que já sumiu não exclui outro")
    void stalePresetDeleteIsRefused() throws Exception
    {
        presets.create("Crown", "Terceiro", null);
        presets.delete("Crown", "Chefe");
        String before = file();
        verify(choose(id("selectpreset", "", "Crown", "Chefe", View.HOME), null, "delete")).reply(contains(GONE));
        assertEquals(before, file());
    }

    @Test
    @DisplayName("aberta pela pasta, a música vem no preset do atalho")
    void openingFromFolderUsesItsPreset()
    {
        MessageEditData screen = edited(choose(id("open", "", "", "", View.HOME), null,
                PhaseConfig.key("Crown") + ":" + PhaseConfig.key("Chefe")));
        assertEquals("Chefe", chosen(screen.getComponents(), "selectpreset"));
    }

    @Test
    @DisplayName("o botão Fases abre no preset que está tocando; sem nada, na biblioteca")
    void panelOpensOnPlayingPreset() throws Exception
    {
        ArgumentCaptor<MessageCreateData> captor = ArgumentCaptor.forClass(MessageCreateData.class);
        verify(click("phase:panel")).reply(captor.capture());
        assertEquals("Todas", chosen(captor.getValue().getComponents(), "folder"));

        PhaseConfig.Track track = PhaseConfig.load().tracks.get(0);
        SegmentPlayer player = mock(SegmentPlayer.class);
        when(player.getSegmentation()).thenReturn(new PhaseConfig.Segmentation(track, track.preset("Chefe")));
        AudioHandler handler = mock(AudioHandler.class);
        when(handler.getSegmentPlayer()).thenReturn(player);
        when(audioManager.getSendingHandler()).thenReturn(handler);

        verify(click("phase:panel")).reply(captor.capture());
        assertEquals("Chefe", chosen(captor.getValue().getComponents(), "selectpreset"));

        verify(click("phase:library")).reply(captor.capture());
        assertEquals("Todas", chosen(captor.getValue().getComponents(), "folder"),
                "o botão Biblioteca pula o editor mesmo com música tocando");
    }

    @Test
    @DisplayName("buscar mantém a pasta e volta à primeira página")
    void searchKeepsFolderAndResetsPage()
    {
        folders.create("Mesa", "Crown", "Chefe");
        View view = new View(PhaseConfig.key("Mesa"), 3, "");
        MessageEditData screen = edited(submit(id("searchmodal", "", "", "", view), "query", " cro "));
        StringSelectMenu open = selects(screen.getComponents()).get(1);
        assertEquals(new View(PhaseConfig.key("Mesa"), 0, "cro"), PanelId.decode(open.getCustomId()).view());
        assertEquals("Mesa", chosen(screen.getComponents(), "folder"));
    }

    @Test
    @DisplayName("excluir música só depois de confirmar")
    void deletingTrackNeedsConfirmation() throws Exception
    {
        click(id("deltrack", "", "Crown", "Chefe", View.HOME));
        assertEquals(2, PhaseConfig.load().tracks.size());
        click(id("deltrackok", "", "Crown", "Chefe", View.HOME));
        assertEquals(1, PhaseConfig.load().tracks.size());
    }

    @Test
    @DisplayName("apagar pasta: com músicas confirma, vazia vai direto, e as músicas ficam")
    void deletingFolderConfirmsOnlyWhenItHasItems() throws Exception
    {
        folders.create("Mesa", "Crown", "Chefe");
        folders.create("Vazia", null, null);
        click(id("delfolder", "", "", "", new View(PhaseConfig.key("Vazia"), 0, "")));
        assertNull(PhaseConfig.load().folder("Vazia"));

        View mesa = new View(PhaseConfig.key("Mesa"), 0, "");
        click(id("delfolder", "", "", "", mesa));
        assertNotNull(PhaseConfig.load().folder("Mesa"));
        click(id("delfolderok", "", "", "", mesa));
        assertNull(PhaseConfig.load().folder("Mesa"));
        assertEquals(2, PhaseConfig.load().tracks.size());
    }

    @Test
    @DisplayName("voltar para uma pasta apagada cai em Todas")
    void backToDeletedFolderFallsBackToAll()
    {
        MessageEditData screen = edited(click(id("back", "", "Crown", "Chefe",
                new View(PhaseConfig.key("Sumiu"), 0, ""))));
        assertEquals("Todas", chosen(screen.getComponents(), "folder"));
    }

    @Test
    @DisplayName("marcar pastas não mexe numa pasta criada depois que a tela abriu")
    void membershipUsesTheFoldersThatWereShown() throws Exception
    {
        folders.create("B", null, null);
        PhaseConfig config = PhaseConfig.load();
        PhaseConfig.Track track = config.tracks.get(0);
        StringSelectMenu menu = selects(PhaseLibraryFormatter.buildFolderPicker(config, track,
                track.preset("Chefe"), View.HOME, 0, null).getComponents()).get(0);
        folders.create("A", "Crown", "Chefe");

        choose(menu.getCustomId(), menu, PhaseConfig.key("B"));
        assertEquals(1, PhaseConfig.load().folder("A").items.size());
        assertEquals(1, PhaseConfig.load().folder("B").items.size());
    }

    @Test
    @DisplayName("criar pasta: pela biblioteca abre a pasta; pela música, já a inclui")
    void creatingFolders() throws Exception
    {
        MessageEditData screen = edited(submit(id("foldermodal", "new", "", "", View.HOME), "name", "Mesa"));
        assertEquals("Mesa", chosen(screen.getComponents(), "folder"));
        submit(id("foldermodal", "in", "Crown", "Chefe", View.HOME), "name", "Campanha");
        assertEquals("Chefe", PhaseConfig.load().folder("Campanha").items.get(0).preset);
    }

    @Test
    @DisplayName("excluir preset usado em pasta avisa que o atalho mudou")
    void deletingPresetReportsChangedShortcuts()
    {
        folders.create("Mesa", "Crown", "Chefe");
        MessageEditData screen = edited(choose(id("selectpreset", "", "Crown", "Chefe", View.HOME), null, "delete"));
        String notice = screen.getEmbeds().get(0).getFooter().getText();
        assertTrue(notice.contains("1 pasta(s)") && notice.contains("Combate"), notice);
    }

    @Test
    @DisplayName("salvar numa música com espaço no nome redesenha o painel em vez de falhar calado")
    void savingOnATrackWithPaddedNameAnswers() throws Exception
    {
        Files.writeString(dir.resolve(PhaseConfig.FILE_NAME), file().replace("\"Crown\"", "\"Crown \""));
        assertEquals("Boss", chosen(edited(submit(id("presetmodal", "new", "Crown", "Chefe", View.HOME),
                "name", "Boss")).getComponents(), "selectpreset"));
    }

    @Test
    @DisplayName("com duas músicas de mesmo nome, o painel abre e exclui a que está tocando")
    void duplicateNamesOpenThePlayingTrack() throws Exception
    {
        Files.writeString(dir.resolve(PhaseConfig.FILE_NAME), file().replace("Paintress", "Crown"));
        var info = new com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo("t", "a", 1, "y", false,
                "https://youtu.be/y");
        var playing = mock(com.sedmelluq.discord.lavaplayer.track.AudioTrack.class);
        when(playing.getInfo()).thenReturn(info);
        when(playing.getIdentifier()).thenReturn("https://youtu.be/y");
        AudioHandler handler = mock(AudioHandler.class, RETURNS_DEEP_STUBS);
        when(handler.getSegmentPlayer()).thenReturn(null);
        when(handler.getPlayer().getPlayingTrack()).thenReturn(playing);
        when(audioManager.getSendingHandler()).thenReturn(handler);

        ArgumentCaptor<MessageCreateData> captor = ArgumentCaptor.forClass(MessageCreateData.class);
        verify(click("phase:panel")).reply(captor.capture());
        PanelId shown = PanelId.decode(selects(captor.getValue().getComponents()).get(0).getCustomId());
        click(shown.with("deltrackok", "").encode());
        assertEquals(List.of("https://youtu.be/x"),
                PhaseConfig.load().tracks.stream().map(t -> t.source).toList());
    }
}
