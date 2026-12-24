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
package com.jagrosh.jmusicbot.listener;

import com.jagrosh.jmusicbot.Bot;
import com.jagrosh.jmusicbot.audio.PhaseConfig;
import com.jagrosh.jmusicbot.audio.SegmentPlayer;
import com.jagrosh.jmusicbot.listener.interaction.OutputAdapters;
import com.jagrosh.jmusicbot.service.PhaseService;
import com.jagrosh.jmusicbot.utils.PanelId;
import com.jagrosh.jmusicbot.utils.PhaseLibrary;
import com.jagrosh.jmusicbot.utils.PhaseLibrary.View;
import com.jagrosh.jmusicbot.utils.PhaseLibraryFormatter;
import com.jagrosh.jmusicbot.utils.PhaseMessageFormatter;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.GenericComponentInteractionCreateEvent;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.callbacks.IMessageEditCallback;
import net.dv8tion.jda.api.interactions.callbacks.IModalCallback;
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback;
import net.dv8tion.jda.api.utils.messages.MessageEditData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;
import java.util.Objects;

/**
 * Botões, selects e modais do modo fase: controlar a reprodução e editar as segmentações
 * sem sair do Discord.
 *
 * <p>Os controles do player usam {@code phase:<ação>}. As telas da biblioteca e do editor levam no
 * id o que estavam mostrando ({@link PanelId}), pelo nome e não pela posição: o painel é de todos,
 * e o que outra pessoa excluiu enquanto isso não pode fazer esta tela editar a música errada.
 */
public class PhaseInteractionListener extends ListenerAdapter
{
    private static final Logger LOG = LoggerFactory.getLogger(PhaseInteractionListener.class);

    private static final String GONE = "Isso não existe mais. Reabra o painel.";

    private final Bot bot;

    public PhaseInteractionListener(Bot bot)
    {
        this.bot = bot;
    }

    // ── botões ───────────────────────────────────────────────────────────────

    @Override
    public void onButtonInteraction(ButtonInteractionEvent event)
    {
        String id = event.getComponentId();
        if (!id.startsWith(PhaseMessageFormatter.PREFIX) || event.getGuild() == null)
            return;

        String[] parts = id.substring(PhaseMessageFormatter.PREFIX.length()).split(":");
        String action = parts[0];
        PhaseService phases = bot.getPhaseService();

        switch (action)
        {
            case "panel" -> showPanel(event, false);
            case "library" -> showPanel(event, true);
            case "tophases" -> switchMode(event, true);
            case "tonormal" -> switchMode(event, false);

            case "next" -> withRefresh(event, () ->
                    phases.next(event.getGuild(), silentOn(event)));
            case "pause" -> withRefresh(event, () ->
                    phases.togglePause(event.getGuild(), silentOn(event)));
            case "stop" -> withRefresh(event, () ->
                    phases.stop(event.getGuild(), silentOn(event)));
            case "mark" -> markHere(event);
            default -> onPanelButton(event);
        }
    }

    private void onPanelButton(ButtonInteractionEvent event)
    {
        Target target = resolve(event, event.getComponentId());
        if (target == null)
            return;
        PanelId id = target.id;

        switch (id.action())
        {
            // biblioteca
            case "search" -> event.replyModal(PhaseLibraryFormatter.searchModal(id.view())).queue();
            case "clear" -> showLibrary(event, target.config, new View(id.view().folder(), 0, ""), null);
            case "page" -> showLibrary(event, target.config, new View(id.view().folder(),
                    parseInt(id.extra(), 0), id.view().query()), null);
            case "back" -> showLibrary(event, target.config, id.view(), null);
            case "newtrack" -> event.replyModal(PhaseMessageFormatter.trackModal(id, null, null)).queue();
            case "newfolder" -> event.replyModal(PhaseLibraryFormatter.folderModal(
                    id.with("foldermodal", "in".equals(id.extra()) ? "in" : "new"), null)).queue();
            case "renfolder" -> {
                PhaseConfig.Folder folder = requireFolder(event, target);
                if (folder != null)
                    event.replyModal(PhaseLibraryFormatter.folderModal(id.with("foldermodal", "rename"),
                            folder.name)).queue();
            }
            case "delfolder" -> deleteFolder(event, target, false);
            case "delfolderok" -> deleteFolder(event, target, true);

            // editor
            case "add" -> openPhaseModal(event, target, -1);
            case "play" -> playTrack(event, target);
            case "editsrc" -> {
                if (requireTrack(event, target))
                    event.replyModal(PhaseMessageFormatter.trackModal(id, target.track.name,
                            target.track.identifier())).queue();
            }
            case "linksrc" -> linkCurrentSource(event, target);
            case "editor" -> {
                if (requireTrack(event, target))
                    showEditor(event, target.track, target.preset, id.view(), null);
            }
            case "folders" -> {
                if (requirePreset(event, target))
                    event.editMessage(PhaseLibraryFormatter.buildFolderPicker(target.config, target.track,
                            target.preset, id.view(), parseInt(id.extra(), 0), null)).queue();
            }
            case "deltrack" -> {
                if (requireTrack(event, target))
                    event.editMessage(PhaseLibraryFormatter.buildDeleteTrackConfirm(target.config,
                            target.track, target.preset, id.view())).queue();
            }
            case "deltrackok" -> deleteTrack(event, target);
            default -> { }
        }
    }

    private void deleteTrack(ButtonInteractionEvent event, Target target)
    {
        if (!requireTrack(event, target))
            return;
        // se ela estiver tocando, segue até alguém parar: o player tem a própria cópia das fases
        String error = bot.getPhaseService().deleteTrack(target.track.name);
        if (error != null)
            reply(event, error);
        else
            showLibrary(event, target.id.view(), "Música excluída.");
    }

    /** Pasta vazia não tem o que perder, então some sem perguntar. */
    private void deleteFolder(ButtonInteractionEvent event, Target target, boolean confirmed)
    {
        PhaseConfig.Folder folder = requireFolder(event, target);
        if (folder == null)
            return;
        if (!confirmed && !folder.items.isEmpty())
        {
            event.editMessage(PhaseLibraryFormatter.buildDeleteFolderConfirm(folder, target.id.view())).queue();
            return;
        }
        String error = bot.getFolderService().delete(folder.name);
        if (error != null)
            reply(event, error);
        else
            showLibrary(event, View.HOME, "Pasta apagada. As músicas continuam aqui.");
    }

    private void playTrack(ButtonInteractionEvent event, Target target)
    {
        if (!requirePreset(event, target) || !inSameVoiceChannel(event))
            return;

        event.deferReply(true).queue();
        // o painel não resolve a faixa no lavaplayer, então não tem a duração que um preset
        // vazio precisaria para tocar a música inteira
        bot.getPhaseService().startAt(event.getGuild(), event.getChannel(),
                new PhaseConfig.Segmentation(target.track, target.preset), 0, 0,
                OutputAdapters.forPhaseDeferred(event));
    }

    /**
     * Alterna entre tocar normalmente e tocar em fases sem parar a música. Os dois lados podem
     * demorar (decodificar o trecho, ou carregar a faixa no lavaplayer), então a interação é
     * adiada — a tela do player é redesenhada pelo próprio serviço quando a troca acontece.
     */
    private void switchMode(ButtonInteractionEvent event, boolean toPhases)
    {
        if (!inSameVoiceChannel(event))
            return;

        // com mais de uma segmentação, assumir a primeira seria escolher pelo mestre; a pergunta
        // vem antes de qualquer decodificação, que é a parte cara
        if (toPhases)
        {
            PhaseConfig.Track phased = playingTrackPhases(event);
            if (com.jagrosh.jmusicbot.service.PhaseService.needsPresetChoice(phased))
            {
                event.reply(PhaseMessageFormatter.buildSwitchPresetPrompt(phased))
                        .setEphemeral(true).queue();
                return;
            }
        }

        event.deferReply(true).queue();
        var output = OutputAdapters.forPhaseDeferred(event);
        if (toPhases)
            bot.getPhaseService().switchToPhases(event.getGuild(), event.getChannel(), output);
        else
            bot.getPhaseService().switchToNormal(event.getGuild(), event.getChannel(), output);
    }

    /** As segmentações da faixa que o lavaplayer está tocando agora, ou null. */
    private PhaseConfig.Track playingTrackPhases(ButtonInteractionEvent event)
    {
        var handler = (com.jagrosh.jmusicbot.audio.AudioHandler)
                event.getGuild().getAudioManager().getSendingHandler();
        if (handler == null || handler.getSegmentPlayer() != null)
            return null;
        var playing = handler.getPlayer().getPlayingTrack();
        return playing == null ? null : bot.getPhaseService().findMatchingPhases(playing);
    }

    private void linkCurrentSource(ButtonInteractionEvent event, Target target)
    {
        if (!requireTrack(event, target))
            return;

        var handler = (com.jagrosh.jmusicbot.audio.AudioHandler)
                event.getGuild().getAudioManager().getSendingHandler();
        var playing = handler == null ? null : handler.getPlayer().getPlayingTrack();
        if (playing == null)
        {
            reply(event, "Nada tocando agora pra vincular. Dê play na outra fonte primeiro.");
            return;
        }

        String error = bot.getPhaseService().linkCurrentSource(target.track.name, playing);
        if (error != null)
        {
            reply(event, error);
            return;
        }
        showEditor(event, target, "Fonte atual vinculada.");
    }

    private void markHere(ButtonInteractionEvent event)
    {
        SegmentPlayer player = bot.getPhaseService().getSegmentPlayer(event.getGuild());
        if (player == null)
        {
            reply(event, "Nenhuma fase tocando.");
            return;
        }
        event.reply(PhaseMessageFormatter.buildMarkPrompt(player, player.getPositionMs()))
                .setEphemeral(true).queue();
    }

    // ── selects ──────────────────────────────────────────────────────────────

    @Override
    public void onStringSelectInteraction(StringSelectInteractionEvent event)
    {
        String id = event.getComponentId();
        if (!id.startsWith(PhaseMessageFormatter.PREFIX) || event.getGuild() == null)
            return;

        String[] parts = id.substring(PhaseMessageFormatter.PREFIX.length()).split(":");
        String action = parts[0];
        String value = event.getValues().isEmpty() ? "" : event.getValues().get(0);

        switch (action)
        {
            case "switchpreset" -> {
                if (inSameVoiceChannel(event))
                {
                    event.deferReply(true).queue();
                    bot.getPhaseService().switchToPhases(event.getGuild(), event.getChannel(),
                            value, OutputAdapters.forPhaseDeferred(event));
                }
            }
            case "jump" -> jumpToPhase(event, parseInt(value, -1));
            case "markto" -> applyMark(event, argLong(parts, 1, -1), value);
            default -> onPanelSelect(event, value);
        }
    }

    private void onPanelSelect(StringSelectInteractionEvent event, String value)
    {
        Target target = resolve(event, event.getComponentId());
        if (target == null)
            return;
        View view = target.id.view();

        switch (target.id.action())
        {
            case "folder" -> {
                if (value.startsWith(PhaseLibraryFormatter.MORE_FOLDERS))
                    event.editMessage(PhaseLibraryFormatter.buildLibrary(target.config, view, parseInt(
                            value.substring(PhaseLibraryFormatter.MORE_FOLDERS.length()), 0), null)).queue();
                else
                    showLibrary(event, target.config, new View(value, 0, view.query()), null);
            }
            case "open" -> {
                String[] pair = value.split(":", 2);
                String preset = pair.length < 2 || PhaseLibraryFormatter.NO_PRESET.equals(pair[1])
                        ? "" : pair[1];
                Target chosen = resolve(event, new PanelId("open", "", pair[0], preset, view).encode());
                if (chosen != null)
                    showEditor(event, chosen, null);
            }
            case "selectpreset" -> selectPreset(event, target, value);
            case "editphase" -> openPhaseModal(event, target, parseInt(value, -1));
            case "delphase" -> deletePhase(event, target, parseInt(value, -1));
            case "setfolders" -> setFolders(event, target);
            default -> { }
        }
    }

    /**
     * As pastas mostradas saem do próprio select, e não da página: se alguém criou uma pasta com
     * esta tela aberta, a página já é outra, e desmarcaria uma pasta que ninguém viu.
     */
    private void setFolders(StringSelectInteractionEvent event, Target target)
    {
        if (!requirePreset(event, target))
            return;
        List<String> shown = folderNames(target.config,
                event.getComponent().getOptions().stream().map(option -> option.getValue()).toList());
        String error = bot.getFolderService().setMembership(target.track.name, target.preset.name, shown,
                folderNames(target.config, event.getValues()));
        PhaseConfig fresh = error == null ? load(event) : null;
        if (error != null)
            reply(event, error);
        else if (fresh != null)
            event.editMessage(PhaseLibraryFormatter.buildFolderPicker(fresh, target.track, target.preset,
                    target.id.view(), parseInt(target.id.extra(), 0), "Pastas atualizadas.")).queue();
    }

    private static List<String> folderNames(PhaseConfig config, List<String> keys)
    {
        return keys.stream().map(config::folderByKey).filter(Objects::nonNull)
                .map(folder -> folder.name).toList();
    }

    /** As três últimas opções da lista de presets são comandos, não presets. */
    private void selectPreset(StringSelectInteractionEvent event, Target target, String value)
    {
        if (!requireTrack(event, target))
            return;
        PhaseConfig.Track track = target.track;

        switch (value)
        {
            case "new" -> event.replyModal(PhaseMessageFormatter.presetModal(target.id, null,
                    presetNames(track))).queue();
            case "rename" -> {
                if (requirePreset(event, target))
                    event.replyModal(PhaseMessageFormatter.presetModal(target.id, target.preset.name,
                            List.of())).queue();
            }
            case "delete" -> {
                if (!requirePreset(event, target))
                    return;
                int shortcuts = target.config.foldersWith(track.name, target.preset.name).size();
                String error = bot.getPresetService().delete(track.name, target.preset.name);
                if (error != null)
                {
                    reply(event, error);
                    return;
                }
                // o preset em exibição deixou de existir; sobra o primeiro dos que ficaram
                PhaseConfig fresh = load(event);
                if (fresh == null)
                    return;
                PhaseConfig.Track left = fresh.track(track.name);
                if (left == null)
                    reply(event, GONE);
                else
                    showEditor(event, left, left.presetAt(0), target.id.view(), "Preset excluído."
                            + (shortcuts == 0 ? "" : " Em " + shortcuts + " pasta(s) a música agora usa \""
                                    + left.presetAt(0).name + "\"."));
            }
            default -> {
                PhaseConfig.Preset chosen = track.presetByKey(value);
                if (chosen == null)
                    reply(event, GONE);
                else
                    showEditor(event, track, chosen, target.id.view(), null);
            }
        }
    }

    private void jumpToPhase(StringSelectInteractionEvent event, int phaseIndex)
    {
        SegmentPlayer player = bot.getPhaseService().getSegmentPlayer(event.getGuild());
        if (player == null)
        {
            reply(event, "Nenhuma fase tocando.");
            return;
        }
        if (!inSameVoiceChannel(event))
            return;

        event.deferReply(true).queue();
        // pular de fase só existe quando já há fases tocando, então nunca improvisa
        bot.getPhaseService().startAt(event.getGuild(), event.getChannel(),
                player.getSegmentation(), phaseIndex, 0, OutputAdapters.forPhaseDeferred(event));
    }

    private void deletePhase(StringSelectInteractionEvent event, Target target, int phaseIndex)
    {
        if (!requirePreset(event, target))
            return;
        String error = bot.getPhaseService().deletePhase(target.track.name, target.preset.name, phaseIndex);
        if (error != null)
        {
            reply(event, error);
            return;
        }
        bot.getPhaseService().reloadIfPlaying(event.getGuild(), target.track.name, event.getChannel());
        showEditor(event, target, "Fase excluída.");
    }

    private void applyMark(StringSelectInteractionEvent event, long positionMs, String target)
    {
        SegmentPlayer player = bot.getPhaseService().getSegmentPlayer(event.getGuild());
        if (player == null)
        {
            reply(event, "Nenhuma fase tocando.");
            return;
        }

        String trackName = player.getSegmentation().trackName();
        // a marcação é feita ouvindo: o preset certo é o que está tocando, não o primeiro da faixa
        String error = bot.getPhaseService().applyMark(trackName,
                player.getSegmentation().presetName(), positionMs, target);
        if (error != null)
        {
            reply(event, error);
            return;
        }
        bot.getPhaseService().reloadIfPlaying(event.getGuild(), trackName, event.getChannel());
        event.editMessage("✅ Marcado em `" + positionMs / 1000.0 + "s`. Segmentação salva.")
                .setComponents()
                .queue();
    }

    // ── modais ───────────────────────────────────────────────────────────────

    @Override
    public void onModalInteraction(ModalInteractionEvent event)
    {
        if (!event.getModalId().startsWith(PhaseMessageFormatter.PREFIX) || event.getGuild() == null)
            return;
        Target target = resolve(event, event.getModalId());
        if (target == null)
            return;

        switch (target.id.action())
        {
            case "searchmodal" -> showLibrary(event, target.config, new View(target.id.view().folder(), 0,
                    PhaseLibrary.cleanQuery(field(event, "query"))), null);
            case "foldermodal" -> saveFolder(event, target);
            case "trackmodal" -> saveTrack(event, target);
            case "phasemodal" -> savePhase(event, target);
            case "presetmodal" -> savePreset(event, target);
            default -> { }
        }
    }

    private void saveFolder(ModalInteractionEvent event, Target target)
    {
        String name = field(event, "name");
        View view = target.id.view();
        switch (target.id.extra())
        {
            case "rename" -> {
                PhaseConfig.Folder folder = requireFolder(event, target);
                if (folder == null)
                    return;
                String error = bot.getFolderService().rename(folder.name, name);
                if (error != null)
                    reply(event, error);
                else
                    showLibrary(event, new View(PhaseConfig.key(name), view.page(), view.query()),
                            "Pasta renomeada.");
            }
            case "in" -> {
                if (!requirePreset(event, target))
                    return;
                String error = bot.getFolderService().create(name, target.track.name, target.preset.name);
                PhaseConfig fresh = error == null ? load(event) : null;
                if (error != null)
                    reply(event, error);
                else if (fresh != null)
                    event.editMessage(PhaseLibraryFormatter.buildFolderPicker(fresh, target.track,
                            target.preset, view, PhaseLibrary.pageOfFolder(fresh, PhaseConfig.key(name),
                                    PhaseMessageFormatter.MAX_SELECT_OPTIONS),
                            "Pasta criada, já com esta música.")).queue();
            }
            default -> {
                String error = bot.getFolderService().create(name, null, null);
                if (error != null)
                    reply(event, error);
                else
                    showLibrary(event, new View(PhaseConfig.key(name), 0, ""), "Pasta criada.");
            }
        }
    }

    private void saveTrack(ModalInteractionEvent event, Target target)
    {
        boolean creating = "new".equals(target.id.extra());
        if (!creating && !requireTrack(event, target))
            return;
        String name = field(event, "name");
        String error = bot.getPhaseService().saveTrack(creating ? null : target.track.name, name,
                field(event, "source"));
        if (error != null)
            reply(event, error);
        else
            showSaved(event, name, target.preset == null ? null : target.preset.name, target, "Faixa salva.");
    }

    private void savePhase(ModalInteractionEvent event, Target target)
    {
        if (!requirePreset(event, target))
            return;
        String error = bot.getPhaseService().savePhase(target.track.name, target.preset.name,
                parseInt(target.id.extra(), -1), field(event, "name"), field(event, "start"),
                field(event, "end"), field(event, "fade"));
        if (error != null)
        {
            reply(event, error);
            return;
        }
        bot.getPhaseService().reloadIfPlaying(event.getGuild(), target.track.name, event.getChannel());
        showSaved(event, target.track.name, target.preset.name, target, "Fase salva.");
    }

    private void savePreset(ModalInteractionEvent event, Target target)
    {
        // a ação vem no id do modal, não da ausência do campo "copiar de": campo opcional
        // vazio pode voltar como string vazia, e aí criar viraria renomear em silêncio
        boolean renaming = "rename".equals(target.id.extra());
        if (renaming ? !requirePreset(event, target) : !requireTrack(event, target))
            return;
        String name = field(event, "name");
        String error = renaming
                ? bot.getPresetService().rename(target.track.name, target.preset.name, name)
                : bot.getPresetService().create(target.track.name, name, copyFromSelection(event));
        if (error != null)
            reply(event, error);
        else
            // criar e renomear terminam no preset que acabou de receber esse nome
            showSaved(event, target.track.name, name, target, "Preset salvo.");
    }

    /**
     * Redesenha o editor depois de uma gravação que pode ter trocado o nome da faixa ou do
     * preset: por isso os dois voltam pelo nome recém-gravado, não pelo que estava no id.
     */
    private void showSaved(ModalInteractionEvent event, String trackName, String presetName,
                           Target target, String notice)
    {
        PhaseConfig fresh = load(event);
        if (fresh == null)
            return;
        PhaseConfig.Track track = fresh.track(trackName.trim());
        if (track == null)
        {
            reply(event, GONE);   // gravou, mas alguém excluiu a faixa em seguida
            return;
        }
        PhaseConfig.Preset preset = presetName == null ? null : track.preset(presetName.trim());
        showEditor(event, track, preset == null ? track.presetAt(0) : preset, target.id.view(), notice);
    }

    private <T extends IReplyCallback & IModalCallback> void openPhaseModal(T event, Target target,
                                                                            int phaseIndex)
    {
        if (!requirePreset(event, target))
            return;
        List<PhaseConfig.Phase> phases = target.preset.phases;
        PhaseConfig.Phase existing = phaseIndex >= 0 && phaseIndex < phases.size()
                ? phases.get(phaseIndex) : null;

        // fase nova já vem sugerida logo depois da última, que é o caso comum
        double suggestedStart = phases.isEmpty() ? 0 : phases.get(phases.size() - 1).end;
        event.replyModal(PhaseMessageFormatter.phaseModal(target.id, phaseIndex, existing,
                suggestedStart, suggestedStart + 60)).queue();
    }

    // ── painel ───────────────────────────────────────────────────────────────

    /**
     * Primeira abertura: mensagem efêmera nova, só para quem clicou. Se o que está tocando é uma
     * música cadastrada, abre nela, e no preset que toca; senão, na biblioteca.
     */
    private void showPanel(ButtonInteractionEvent event, boolean library)
    {
        PhaseConfig config = load(event);
        if (config == null)
            return;
        event.reply(net.dv8tion.jda.api.utils.messages.MessageCreateData.fromEditData(
                        library ? PhaseLibraryFormatter.buildLibrary(config, View.HOME, null)
                                : currentScreen(event.getGuild(), config)))
                .setEphemeral(true).queue();
    }

    private static MessageEditData currentScreen(Guild guild, PhaseConfig config)
    {
        var handler = (com.jagrosh.jmusicbot.audio.AudioHandler) guild.getAudioManager().getSendingHandler();
        SegmentPlayer segments = handler == null ? null : handler.getSegmentPlayer();
        PhaseConfig.Track track = null;
        PhaseConfig.Preset preset = null;

        if (segments != null)
        {
            track = config.track(segments.getSegmentation().trackName());
            preset = track == null ? null : track.preset(segments.getSegmentation().presetName());
        }
        else if (handler != null && handler.getPlayer().getPlayingTrack() != null)
        {
            int index = config.indexMatchingPlayback(handler.getPlayer().getPlayingTrack());
            track = index < 0 ? null : config.tracks.get(index);
        }

        if (track == null || track.name == null)
            return PhaseLibraryFormatter.buildLibrary(config, View.HOME, null);
        return PhaseMessageFormatter.buildPanel(track,
                preset == null ? track.presetAt(0) : preset, View.HOME, null);
    }

    private void showLibrary(IMessageEditCallback event, PhaseConfig config, View view, String notice)
    {
        event.editMessage(PhaseLibraryFormatter.buildLibrary(config, view, notice)).queue();
    }

    /** Relê o arquivo: para depois de uma gravação. */
    private <T extends IReplyCallback & IMessageEditCallback> void showLibrary(T event, View view, String notice)
    {
        PhaseConfig fresh = load(event);
        if (fresh != null)
            showLibrary(event, fresh, view, notice);
    }

    private void showEditor(IMessageEditCallback event, PhaseConfig.Track track, PhaseConfig.Preset preset,
                            View view, String notice)
    {
        event.editMessage(PhaseMessageFormatter.buildPanel(track, preset, view, notice)).queue();
    }

    /** Relê o arquivo e redesenha o editor na mesma faixa e no mesmo preset. */
    private void showEditor(GenericComponentInteractionCreateEvent event, Target target, String notice)
    {
        Target fresh = resolve(event, target.id.encode());
        if (fresh != null && requireTrack(event, fresh))
            showEditor(event, fresh.track, fresh.preset, fresh.id.view(), notice);
    }

    /** Executa a ação e redesenha o now-playing do modo fase por cima do botão clicado. */
    private void withRefresh(ButtonInteractionEvent event, Runnable action)
    {
        action.run();
        var handler = (com.jagrosh.jmusicbot.audio.AudioHandler)
                event.getGuild().getAudioManager().getSendingHandler();
        if (handler == null)
            return;

        var message = handler.getSegmentPlayer() != null
                ? handler.getNowPlaying(event.getJDA())
                : handler.getNoMusicPlaying(event.getJDA());
        if (message == null || event.isAcknowledged())
            return;
        event.editMessage(MessageEditData.fromCreateData(message)).queue();
    }

    // ── util ─────────────────────────────────────────────────────────────────

    private PhaseConfig load(IReplyCallback event)
    {
        try
        {
            return bot.getPhaseService().loadConfig();
        }
        catch (IOException e)
        {
            LOG.warn("Falha ao ler o arquivo de fases", e);
            reply(event, "Não consegui ler o `" + PhaseConfig.FILE_NAME + "`: " + e.getMessage());
            return null;
        }
    }

    /**
     * O que o componente clicado estava mostrando, já conferido contra o arquivo de agora.
     * {@code track} e {@code preset} são null quando a tela não tinha nenhum.
     */
    private record Target(PanelId id, PhaseConfig config, PhaseConfig.Track track, PhaseConfig.Preset preset)
    {
    }

    /**
     * Null depois de avisar, quando a tela é de uma versão antiga do bot ou mostra uma faixa ou
     * preset que não existe mais. "Voltar" passa mesmo assim: só depende da biblioteca.
     */
    private Target resolve(IReplyCallback event, String componentId)
    {
        PanelId id = PanelId.decode(componentId);
        if (id == null)
        {
            reply(event, GONE);
            return null;
        }
        PhaseConfig config = load(event);
        if (config == null)
            return null;

        PhaseConfig.Track track = config.trackByKey(id.track());
        PhaseConfig.Preset preset = track == null ? null : track.presetByKey(id.preset());
        boolean stale = !id.track().isEmpty() && track == null || !id.preset().isEmpty() && preset == null;
        if (stale && !"back".equals(id.action()))
        {
            reply(event, GONE);
            return null;
        }
        return new Target(id, config, track, preset);
    }

    private static boolean requireTrack(IReplyCallback event, Target target)
    {
        if (target.track == null)
            reply(event, GONE);
        return target.track != null;
    }

    /** Faixa sem preset nenhum só existe herdada do painel antigo, sem segmentação alguma. */
    private static boolean requirePreset(IReplyCallback event, Target target)
    {
        if (!requireTrack(event, target))
            return false;
        if (target.preset == null)
            reply(event, "`" + target.track.name + "` não tem nenhum preset. Crie um em **➕ Novo preset**,"
                    + " na lista de presets do painel.");
        return target.preset != null;
    }

    private static PhaseConfig.Folder requireFolder(IReplyCallback event, Target target)
    {
        PhaseConfig.Folder folder = target.config.folderByKey(target.id.view().folder());
        if (folder == null)
            reply(event, GONE);
        return folder;
    }

    /** Opções do select "Copiar de", no modal de criar preset. */
    private static List<String> presetNames(PhaseConfig.Track track)
    {
        return track.presets.stream().map(p -> p.name).toList();
    }

    private boolean inSameVoiceChannel(IReplyCallback event)
    {
        Guild guild = event.getGuild();
        var self = guild.getSelfMember().getVoiceState();
        var member = event.getMember() == null ? null : event.getMember().getVoiceState();

        if (member == null || !member.inAudioChannel())
        {
            reply(event, "Você precisa estar num canal de voz.");
            return false;
        }
        if (self != null && self.getChannel() != null && !member.getChannel().equals(self.getChannel()))
        {
            reply(event, "Você precisa estar no mesmo canal de voz que eu.");
            return false;
        }
        return true;
    }

    private static void reply(IReplyCallback event, String content)
    {
        if (event.isAcknowledged())
            event.getHook().sendMessage(content).setEphemeral(true).queue();
        else
            event.reply(content).setEphemeral(true).queue();
    }

    private static String field(ModalInteractionEvent event, String id)
    {
        var value = event.getValue(id);
        return value == null ? null : value.getAsString();
    }

    /** O select "Copiar de" sempre manda um valor; o sentinela de "começar do zero" vira null. */
    private static String copyFromSelection(ModalInteractionEvent event)
    {
        var value = event.getValue("copyfrom");
        if (value == null)
            return null;
        List<String> selected = value.getAsStringList();
        if (selected.isEmpty())
            return null;
        String chosen = selected.get(0);
        return PhaseMessageFormatter.COPY_FROM_SCRATCH.equals(chosen) ? null : chosen;
    }

    /** Para ações cuja resposta visível é o próprio painel redesenhado. */
    private static com.jagrosh.jmusicbot.service.MusicService.OutputAdapter silentOn(IReplyCallback event)
    {
        return new com.jagrosh.jmusicbot.commands.BaseOutputAdapter()
        {
            @Override
            public void replyError(String content)
            {
                reply(event, content);
            }

            @Override
            public void replyWarning(String content)
            {
                reply(event, content);
            }
        };
    }

    private static long argLong(String[] parts, int index, long fallback)
    {
        if (index >= parts.length)
            return fallback;
        try
        {
            return Long.parseLong(parts[index]);
        }
        catch (NumberFormatException e)
        {
            return fallback;
        }
    }

    private static int parseInt(String value, int fallback)
    {
        try
        {
            return Integer.parseInt(value);
        }
        catch (NumberFormatException e)
        {
            return fallback;
        }
    }
}
