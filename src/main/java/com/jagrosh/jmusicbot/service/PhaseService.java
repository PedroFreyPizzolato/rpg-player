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
package com.jagrosh.jmusicbot.service;

import com.jagrosh.jmusicbot.Bot;
import com.jagrosh.jmusicbot.audio.AudioHandler;
import com.jagrosh.jmusicbot.audio.PhaseConfig;
import com.jagrosh.jmusicbot.audio.RequestMetadata;
import com.jagrosh.jmusicbot.audio.SegmentPlayer;
import com.jagrosh.jmusicbot.utils.TimeUtil;
import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.tools.Units;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;
import net.dv8tion.jda.api.utils.messages.MessageEditData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Comparator;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/**
 * Modo fase: toca um trecho de uma faixa em loop até o mestre liberar a continuação, e mantém
 * o arquivo de segmentações.
 *
 * <p>Enquanto está ativo o {@link AudioHandler} entrega os frames do {@link SegmentPlayer} em
 * vez dos do lavaplayer, e o player normal fica pausado (pausar em vez de parar evita que o
 * fim da faixa desconecte o bot do canal e preserva a fila).
 */
public class PhaseService
{
    private static final Logger LOG = LoggerFactory.getLogger(PhaseService.class);

    /** Sobreposição entre o fim de um segmento e o começo do próximo, quando a fase não define. */
    private static final int CROSSFADE_MS = PhaseConfig.DEFAULT_FADE_MS;

    private final Bot bot;

    public PhaseService(Bot bot)
    {
        this.bot = bot;
    }

    // ── reprodução ───────────────────────────────────────────────────────────

    public void start(Guild guild, MessageChannel channel, String query, MusicService.OutputAdapter output)
    {
        // "busca | preset" escolhe a segmentação; sem a barra, vale a primeira da faixa
        String presetName = null;
        int bar = query.lastIndexOf('|');
        if (bar >= 0)
        {
            presetName = query.substring(bar + 1).trim();
            query = query.substring(0, bar).trim();
        }
        start(guild, channel, query, presetName, output);
    }

    public void start(Guild guild, MessageChannel channel, String query, String presetName,
                      MusicService.OutputAdapter output)
    {
        PhaseConfig config = loadOrReport(output);
        if (config == null)
            return;

        PhaseConfig.Match match = config.find(query);
        if (match == null)
        {
            output.replyError("Não achei `" + query + "` (nem como faixa, nem como fase) no `"
                    + PhaseConfig.FILE_NAME + "`.");
            return;
        }

        PhaseConfig.Segmentation segmentation = match.segmentation;
        int phaseIndex = match.phaseIndex;
        if (presetName != null && !presetName.isBlank())
        {
            PhaseConfig.Segmentation chosen =
                    resolveSegmentation(match.segmentation.track, presetName);
            if (chosen == null)
            {
                output.replyError("`" + match.segmentation.trackName() + "` não tem uma segmentação"
                        + " chamada `" + presetName + "`.");
                return;
            }
            // o índice veio de uma busca por nome de fase no preset achado; noutro preset ele
            // apontaria para outra fase qualquer, então a escolha explícita recomeça do início
            segmentation = chosen;
            phaseIndex = 0;
        }

        // o !fase não passa pelo lavaplayer, então não há duração em mãos para um preset vazio
        startAt(guild, channel, segmentation, phaseIndex, 0, output);
    }

    /**
     * Começa (ou reinicia) o modo fase numa fase específica. Decodificar o trecho leva alguns
     * segundos, então o aviso vai pelo canal quando termina, não como resposta da interação.
     *
     * <p>{@code durationMs} só serve para montar a fase implícita de um preset vazio; quem não
     * souber a duração passa 0.
     */
    public void startAt(Guild guild, MessageChannel channel, PhaseConfig.Segmentation requested,
                        int phaseIndex, long durationMs, MusicService.OutputAdapter output)
    {
        // preset vazio não é recusado: quem está montando a segmentação ao vivo precisa ouvir a
        // música inteira em loop para marcar, ouvindo, onde cada fase começa
        boolean improvising = requested.phases().isEmpty();
        if (improvising && durationMs <= 0)
        {
            // a duração só chega pelo /play; o painel e o !fase não resolvem a faixa no
            // lavaplayer, e transmissão ao vivo não tem duração nenhuma. Dizer só "não descobri a
            // duração" mandaria o mestre procurar defeito onde só falta o caminho certo
            output.replyError("`" + requested.trackName() + "` tem um preset sem nenhuma fase."
                    + " Dá pra tocar assim mesmo — a música inteira em loop, pra você marcar as"
                    + " fases ouvindo —, mas pra isso eu preciso da duração da música, que só"
                    + " tenho quando ela entra pelo `/play` (e que transmissão ao vivo não tem).");
            return;
        }

        PhaseConfig.Segmentation segmentation = improvising
                ? improvise(requested, durationMs) : requested;
        if (segmentation.identifier() == null)
        {
            output.replyError("`" + segmentation.trackName() + "` não tem fonte definida (URL ou arquivo).");
            return;
        }

        AudioHandler handler = getHandler(guild);
        if (handler == null)
        {
            output.replyError("Não estou conectado a um canal de voz.");
            return;
        }

        int index = Math.max(0, Math.min(phaseIndex, segmentation.phases().size() - 1));
        PhaseConfig.Phase phase = segmentation.phases().get(index);
        // entrando pela fase 0: toca desde o 0:00 até o início dela, em vez de pular a intro —
        // mesma regra do fim da última fase até o fim do arquivo, agora do outro lado da música
        long captureStart = index == 0 ? 0 : phase.startMs();
        output.replySuccess("Decodificando **" + segmentation.trackName() + "** — fase `"
                + phase.name + "`...");

        bot.getSegmentCapture()
                .captureAsync(segmentation.identifier(), captureStart, phase.endMs())
                .whenComplete((segment, error) ->
                {
                    if (error != null)
                    {
                        LOG.warn("Falha ao capturar a fase '{}' de '{}'", phase.name,
                                segmentation.trackName(), error);
                        channel.sendMessage("Não consegui carregar **" + segmentation.trackName()
                                + "**: " + rootMessage(error)).queue();
                        return;
                    }

                    handler.getPlayer().setPaused(true);
                    handler.setSegmentPlayer(SegmentPlayer.resumingAt(
                            bot.getSegmentCapture()::captureAsync, segmentation, index, segment,
                            captureStart, captureStart, CROSSFADE_MS, volumeOf(guild),
                            onPhaseChange(handler, guild, channel),
                            onFinish(handler, channel, segmentation.trackName())));

                    LOG.info("Modo fase iniciado: guild={}, faixa=\"{}\", fase=\"{}\"",
                            guild.getId(), segmentation.trackName(), phase.name);
                    // a tela do modo fase já traz os controles; é ela que o mestre opera
                    refreshNowPlaying(handler, guild, channel);
                });
    }

    /**
     * A fase que um preset vazio toca: a música inteira em loop. Existe só em memória — quem
     * está montando a segmentação ao vivo ainda não marcou nada, e gravar isto criaria uma
     * fase de verdade que a pessoa não pediu.
     */
    static PhaseConfig.Phase implicitPhase(long durationMs)
    {
        PhaseConfig.Phase phase = new PhaseConfig.Phase();
        phase.name = "Música inteira";
        phase.start = 0;
        phase.end = durationMs / 1000.0;
        return phase;
    }

    /**
     * Se vale a pena perguntar qual segmentação tocar. Com uma só não há escolha a fazer, e
     * sem nenhuma a faixa nem chega a ser oferecida — perguntar renderia um menu vazio.
     */
    public static boolean needsPresetChoice(PhaseConfig.Track track)
    {
        return track != null && track.presets.size() > 1;
    }

    /**
     * A segmentação pedida pelo nome, ou a primeira da faixa quando ninguém pediu nenhuma.
     * Devolve null tanto para faixa sem preset quanto para nome que não existe — quem chama
     * distingue os dois casos pelo que passou.
     */
    static PhaseConfig.Segmentation resolveSegmentation(PhaseConfig.Track track, String presetName)
    {
        if (track == null)
            return null;
        if (presetName == null || presetName.isBlank())
            return track.firstSegmentation();
        PhaseConfig.Preset preset = track.preset(presetName);
        return preset == null ? null : new PhaseConfig.Segmentation(track, preset);
    }

    /**
     * A duração que serve para montar a fase implícita, ou 0 quando não dá para saber.
     *
     * <p>Transmissão ao vivo não tem fim, e o lavaplayer usa {@link Units#DURATION_MS_UNKNOWN}
     * ({@code Long.MAX_VALUE}) como "não sei" em vez de sinalizar erro. Repassar esse valor seria
     * pior que recusar: a fase implícita terminaria com {@code endMs()} saturado exatamente em
     * {@link com.jagrosh.jmusicbot.audio.SegmentCapture#UNTIL_END}, e a captura decodificaria sem
     * limite superior até a memória acabar.
     */
    static long knownDurationMs(AudioTrack track)
    {
        if (track == null)
            return 0;
        AudioTrackInfo info = track.getInfo();
        if (info != null && info.isStream)
            return 0;
        long duration = track.getDuration();
        return duration == Units.DURATION_MS_UNKNOWN ? 0 : duration;
    }

    /**
     * A segmentação com que um preset vazio entra em reprodução. O preset devolvido é
     * descartável e nunca é o objeto que veio do arquivo: acrescentar a fase implícita ao
     * original faria a gravação seguinte selá-la como fase de verdade.
     *
     * <p>O nome, porém, é o do original de propósito — é por ele que a marcação ao vivo acha o
     * preset onde gravar a fase que o mestre acabou de marcar.
     */
    static PhaseConfig.Segmentation improvise(PhaseConfig.Segmentation empty, long durationMs)
    {
        PhaseConfig.Preset preset = new PhaseConfig.Preset();
        preset.name = empty.presetName();
        preset.phases.add(implicitPhase(durationMs));
        return new PhaseConfig.Segmentation(empty.track, preset);
    }

    // ── troca de modo com a música tocando ───────────────────────────────────

    /**
     * Entra no modo fase sem cortar o que já está tocando: decodifica a fase em que a música
     * está agora e assume a saída de áudio no ponto exato em que o lavaplayer parou.
     *
     * <p>A decodificação leva alguns segundos e a música continua tocando nesse meio tempo, por
     * isso o ponto de entrada só é lido depois que o trecho fica pronto — e o trecho capturado é
     * a fase <i>inteira</i>, não só o que falta dela, senão o loop ficaria preso no pedaço final.
     */
    public void switchToPhases(Guild guild, MessageChannel channel, MusicService.OutputAdapter output)
    {
        switchToPhases(guild, channel, null, output);
    }

    /**
     * @param presetName qual segmentação usar; nulo cai na primeira da faixa, que é o certo
     *                   quando ela só tem uma
     */
    public void switchToPhases(Guild guild, MessageChannel channel, String presetName,
                               MusicService.OutputAdapter output)
    {
        AudioHandler handler = getHandler(guild);
        if (handler == null)
        {
            output.replyError("Não estou conectado a um canal de voz.");
            return;
        }
        if (handler.getSegmentPlayer() != null)
        {
            output.replyError("Já estou no modo fase.");
            return;
        }

        AudioTrack playing = handler.getPlayer().getPlayingTrack();
        if (playing == null)
        {
            output.replyError("Nada tocando para colocar em fases.");
            return;
        }

        PhaseConfig.Track track = findMatchingPhases(playing);
        PhaseConfig.Segmentation segmentation = resolveSegmentation(track, presetName);
        if (segmentation == null && track != null && presetName != null)
        {
            output.replyError("A segmentação `" + presetName + "` não existe mais em `"
                    + track.name + "`.");
            return;
        }
        // preset sem fase nenhuma (faixa recém-criada) não tem em que fase entrar
        if (segmentation == null || segmentation.phases().isEmpty())
        {
            output.replyError("A faixa que está tocando não tem fases cadastradas. Cadastre pelo"
                    + " botão **Fases** (ou vincule esta fonte a uma faixa que já tenha).");
            return;
        }

        PhaseEntry entry = planEntry(segmentation, playing.getPosition());
        PhaseConfig.Phase phase = segmentation.phases().get(entry.phaseIndex);
        output.replySuccess("Decodificando `" + phase.name + "` para continuar de onde está...");

        bot.getSegmentCapture()
                .captureAsync(segmentation.identifier(), entry.captureStartMs, entry.captureEndMs)
                .whenComplete((segment, error) ->
                {
                    if (error != null)
                    {
                        LOG.warn("Falha ao entrar no modo fase de '{}'", segmentation.trackName(), error);
                        channel.sendMessage("Não consegui entrar no modo fase: "
                                + rootMessage(error)).queue();
                        return;
                    }

                    // decodificar leva segundos e a música não espera: se ela acabou (ou alguém
                    // entrou no modo fase enquanto isso), entrar agora tomaria o áudio de outra
                    // coisa e a posição capturada não teria mais nada a ver com o que está tocando
                    if (handler.getPlayer().getPlayingTrack() != playing || handler.getSegmentPlayer() != null)
                    {
                        channel.sendMessage("A reprodução mudou enquanto eu decodificava **"
                                + segmentation.trackName() + "**; não entrei no modo fase.").queue();
                        return;
                    }

                    // pausa antes de ler a posição: com o lavaplayer parado ela não corre mais,
                    // então a entrada cai exatamente onde o ouvinte parou de escutar
                    handler.getPlayer().setPaused(true);
                    handler.setSegmentPlayer(SegmentPlayer.resumingAt(
                            bot.getSegmentCapture()::captureAsync, segmentation, entry.phaseIndex,
                            segment, entry.captureStartMs, playing.getPosition(), CROSSFADE_MS,
                            volumeOf(guild), onPhaseChange(handler, guild, channel),
                            onFinish(handler, channel, segmentation.trackName())));

                    LOG.info("Modo fase assumido em reprodução: guild={}, faixa=\"{}\", fase=\"{}\"",
                            guild.getId(), segmentation.trackName(), phase.name);
                    refreshNowPlaying(handler, guild, channel);
                });
    }

    /**
     * Sai do modo fase mantendo a música: devolve a saída ao lavaplayer já posicionado onde o
     * loop estava. Se a faixa não estiver carregada — o modo fase começou direto pelo
     * {@code /play} ou pelo painel, sem passar pelo player normal — ela é carregada e
     * posicionada antes de voltar a tocar.
     */
    public void switchToNormal(Guild guild, MessageChannel channel, MusicService.OutputAdapter output)
    {
        AudioHandler handler = getHandler(guild);
        SegmentPlayer segments = handler == null ? null : handler.getSegmentPlayer();
        if (segments == null)
        {
            output.replyError("Nenhuma fase tocando.");
            return;
        }

        long position = segments.getPositionMs();
        PhaseConfig.Track track = segments.getSegmentation().track;
        AudioTrack loaded = handler.getPlayer().getPlayingTrack();

        if (loaded != null && track.matches(loaded))
        {
            resumeNormal(handler, guild, loaded, position);
            output.replySuccess("Modo normal, seguindo de `" + TimeUtil.formatTime(position) + "`.");
            return;
        }

        output.replySuccess("Carregando **" + track.name + "** para seguir em modo normal...");
        bot.getPlayerManager().loadItemOrdered(guild, track.identifier(), new AudioLoadResultHandler()
        {
            @Override
            public void trackLoaded(AudioTrack loadedTrack)
            {
                resumeNormal(handler, guild, loadedTrack, position);
            }

            @Override
            public void playlistLoaded(AudioPlaylist playlist)
            {
                AudioTrack single = playlist.getSelectedTrack() != null ? playlist.getSelectedTrack()
                        : playlist.getTracks().isEmpty() ? null : playlist.getTracks().get(0);
                if (single == null)
                    noMatches();
                else
                    resumeNormal(handler, guild, single, position);
            }

            @Override
            public void noMatches()
            {
                channel.sendMessage("Não achei a fonte de **" + track.name
                        + "** para voltar ao modo normal.").queue();
            }

            @Override
            public void loadFailed(FriendlyException exception)
            {
                LOG.warn("Falha ao carregar '{}' para sair do modo fase", track.name, exception);
                channel.sendMessage("Não consegui carregar **" + track.name + "**: "
                        + exception.getMessage()).queue();
            }
        });
    }

    /** Devolve a saída ao lavaplayer com a faixa posicionada onde o modo fase parou. */
    private void resumeNormal(AudioHandler handler, Guild guild, AudioTrack track, long positionMs)
    {
        boolean alreadyPlaying = track == handler.getPlayer().getPlayingTrack();
        handler.setSegmentPlayer(null);
        handler.setSegmentNowPlayingMessage(null);

        if (track.isSeekable())
            track.setPosition(positionMs);
        handler.getPlayer().setPaused(false);
        if (!alreadyPlaying)
        {
            // a posição é guardada até o playback começar (o executor a aplica no primeiro frame)
            track.setUserData(RequestMetadata.EMPTY);
            handler.getPlayer().playTrack(track);
        }

        LOG.info("Modo fase encerrado seguindo normal: guild={}, posicao={}ms", guild.getId(), positionMs);
        // a faixa recém-iniciada já redesenha o player sozinha, pelo onTrackStart
        if (alreadyPlaying)
            bot.getNowplayingHandler().refreshNowPlaying(guild.getIdLong());
    }

    /**
     * Qual fase assumir a partir de uma posição qualquer da música, e o trecho a decodificar
     * para chegar nela sem cortar o áudio.
     */
    static PhaseEntry planEntry(PhaseConfig.Segmentation segmentation, long positionMs)
    {
        for (int i = 0; i < segmentation.phases().size(); i++)
        {
            PhaseConfig.Phase phase = segmentation.phases().get(i);
            if (positionMs >= phase.endMs())
                continue;
            // dentro da fase: captura ela inteira, senão o loop ficaria só no pedaço que falta
            if (positionMs >= phase.startMs())
                return new PhaseEntry(i, phase.startMs(), phase.endMs());
            // antes dela (intro, ou passagem entre duas fases): toca o que falta e cai no loop
            return new PhaseEntry(i, positionMs, phase.endMs());
        }
        // passou da última fase: não há o que emendar adiante, volta para o início dela
        int last = segmentation.phases().size() - 1;
        return new PhaseEntry(last, segmentation.phases().get(last).startMs(),
                segmentation.phases().get(last).endMs());
    }

    /** Fase escolhida por {@link #planEntry} e o trecho que precisa ser decodificado. */
    static class PhaseEntry
    {
        final int phaseIndex;
        final long captureStartMs;
        final long captureEndMs;

        PhaseEntry(int phaseIndex, long captureStartMs, long captureEndMs)
        {
            this.phaseIndex = phaseIndex;
            this.captureStartMs = captureStartMs;
            this.captureEndMs = captureEndMs;
        }
    }

    public void next(Guild guild, MusicService.OutputAdapter output)
    {
        SegmentPlayer player = getSegmentPlayer(guild);
        if (player == null)
        {
            output.replyError("Nenhuma fase tocando.");
            return;
        }

        boolean last = player.isOnLastPhase();
        player.unlockNext();

        if (last)
        {
            output.replySuccess("Liberado: `" + player.getPhaseName()
                    + "` toca até o fim e a música encerra.");
            return;
        }

        String upcoming = player.getSegmentation().phases().get(player.getPhaseIndex() + 1).name;
        output.replySuccess("Liberado: ao fim de `" + player.getPhaseName()
                + "` a música segue para `" + upcoming + "`.");
    }

    public void togglePause(Guild guild, MusicService.OutputAdapter output)
    {
        SegmentPlayer player = getSegmentPlayer(guild);
        if (player == null)
        {
            output.replyError("Nenhuma fase tocando.");
            return;
        }
        player.setPaused(!player.isPaused());
        output.replySuccess(player.isPaused() ? "Pausado." : "Retomado.");
    }

    public void stop(Guild guild, MusicService.OutputAdapter output)
    {
        AudioHandler handler = getHandler(guild);
        if (handler == null || handler.getSegmentPlayer() == null)
        {
            output.replyError("Nenhuma fase tocando.");
            return;
        }

        restoreNormalPlayback(handler);
        LOG.info("Modo fase encerrado: guild={}", guild.getId());
        output.replySuccess("Modo fase encerrado.");
    }

    public void list(Guild guild, MusicService.OutputAdapter output)
    {
        PhaseConfig config = loadOrReport(output);
        if (config == null)
            return;

        if (config.tracks.isEmpty())
        {
            output.replyWarning("Nenhuma faixa cadastrada. Use o botão **Fases** para criar.");
            return;
        }

        StringBuilder message = new StringBuilder("**Faixas com fases:**\n");
        for (PhaseConfig.Track track : config.tracks)
        {
            message.append("**").append(track.name).append("**\n");
            if (track.presets.isEmpty())
            {
                message.append("  _(sem segmentação)_\n");
                continue;
            }
            for (PhaseConfig.Preset preset : track.presets)
            {
                message.append("  `").append(preset.name).append("` — ");
                if (preset.phases.isEmpty())
                    message.append("_vazia_");
                for (int i = 0; i < preset.phases.size(); i++)
                    message.append(i > 0 ? ", " : "").append(preset.phases.get(i).name);
                message.append("\n");
            }
        }

        SegmentPlayer playing = getSegmentPlayer(guild);
        if (playing != null)
            message.append("\nTocando agora: **").append(playing.getSegmentation().trackName())
                    .append("** — `").append(playing.getSegmentation().presetName())
                    .append("` / `").append(playing.getPhaseName()).append("`");

        output.replySuccess(message.toString());
    }

    // ── edição das segmentações ──────────────────────────────────────────────

    /** Cria ou atualiza uma faixa (nome + fonte). Devolve null se deu tudo certo. */
    public String saveTrack(String originalName, String name, String source)
    {
        if (name == null || name.isBlank())
            return "O nome da faixa não pode ficar vazio.";
        if (source == null || source.isBlank())
            return "A fonte não pode ficar vazia (URL do YouTube ou caminho do arquivo).";

        return PhaseConfig.edit(config ->
        {
            String newName = name.trim();
            // os atalhos das pastas apontam pelo nome. A checagem só vale quando o nome é novo,
            // para um arquivo antigo com nomes iguais ainda poder ter a fonte corrigida
            PhaseConfig.Track clash = rawFind(config, newName);
            if (clash != null && !newName.equalsIgnoreCase(originalName))
                return "Já existe uma faixa chamada `" + clash.name + "`. Escolha outro nome.";

            PhaseConfig.Track track = originalName == null
                    ? config.findOrCreate(newName, source.trim())
                    : rawFind(config, originalName);
            if (track == null)
                return "A faixa `" + originalName + "` sumiu do arquivo.";

            for (PhaseConfig.Folder folder : config.folders)
                for (PhaseConfig.Item item : folder.items)
                    if (item.pointsTo(track.name, null))
                        item.track = newName;
            track.name = newName;
            track.source = source.trim();
            track.file = null;   // 'source' passa a mandar
            return null;
        });
    }

    /** Exclui a faixa com todos os presets e fases, e os atalhos para ela em todas as pastas. */
    public String deleteTrack(String name)
    {
        return PhaseConfig.edit(config ->
        {
            PhaseConfig.Track track = rawFind(config, name);
            if (track == null)
                return "A faixa `" + name + "` sumiu do arquivo.";
            config.tracks.remove(track);
            for (PhaseConfig.Folder folder : config.folders)
                folder.items.removeIf(item -> item.pointsTo(track.name, null));
            return null;
        });
    }

    /**
     * Vincula a fonte que está tocando agora como fonte alternativa da faixa — mesma música,
     * outro link (ex: cadastrada pelo YouTube, tocando agora pelo YouTube Music). A partir daí
     * a auto-detecção do painel e a oferta de modo fase no {@code /play} reconhecem essa fonte
     * também. Devolve a mensagem de erro, ou null se deu certo.
     */
    public String linkCurrentSource(String trackName, AudioTrack playing)
    {
        String uri = playing.getInfo() != null ? playing.getInfo().uri : null;
        if (uri == null || uri.isBlank())
            return "Essa faixa não tem uma URL utilizável.";

        return PhaseConfig.edit(config ->
        {
            PhaseConfig.Track track = rawFind(config, trackName);
            if (track == null)
                return "A faixa `" + trackName + "` sumiu do arquivo.";

            int matched = config.indexMatchingPlayback(playing);
            int trackIndex = config.tracks.indexOf(track);
            if (matched == trackIndex)
                return "Essa já é uma fonte reconhecida de `" + trackName + "`.";
            if (matched >= 0)
                return "Essa fonte já está vinculada a `" + config.tracks.get(matched).name + "`.";

            track.aliases.add(uri);
            return null;
        });
    }

    /**
     * Grava uma fase. {@code phaseIndex} negativo cria uma nova. Devolve a mensagem de erro,
     * ou null se deu certo.
     */
    public String savePhase(String trackName, String presetName, int phaseIndex, String name,
                            String startText, String endText, String fadeText)
    {
        if (name == null || name.isBlank())
            return "O nome da fase não pode ficar vazio.";

        Double start = parseSeconds(startText);
        Double end = parseSeconds(endText);
        if (start == null)
            return "Início inválido: `" + startText + "`. Use segundos, ex: `66.5`.";
        if (end == null)
            return "Fim inválido: `" + endText + "`. Use segundos, ex: `118`.";
        if (end <= start)
            return "O fim (`" + end + "`) precisa vir depois do início (`" + start + "`).";

        // vazio = segue o padrão; guardar null (e não o padrão) deixa a fase acompanhar caso o
        // padrão do bot mude depois
        Double fade = null;
        if (fadeText != null && !fadeText.isBlank())
        {
            fade = parseSeconds(fadeText);
            if (fade == null)
                return "Fade inválido: `" + fadeText + "`. Use segundos, ex: `0.5`,"
                        + " ou deixe vazio para o padrão (" + CROSSFADE_MS / 1000 + "s).";
            // o crossfade cruza o fim da fase com o começo dela: passando da metade, os dois
            // lados se sobreporiam consigo mesmos. O motor cortaria calado — melhor avisar.
            double half = (end - start) / 2;
            if (fade > half)
                return "O fade de `" + fade + "s` não cabe nesta fase: o máximo é metade dela (`"
                        + half + "s`).";
        }

        Double parsedFade = fade;   // o lambda exige uma variável que não muda
        return PhaseConfig.edit(config ->
        {
            PhaseConfig.Track track = rawFind(config, trackName);
            if (track == null)
                return "A faixa `" + trackName + "` sumiu do arquivo.";

            // faixa criada pelo painel antigo virou uma faixa sem preset nenhum na migração;
            // sem esta guarda a busca abaixo devolveria a mensagem errada ("preset não existe")
            if (track.presets.isEmpty())
                return "A faixa `" + trackName + "` não tem nenhuma segmentação onde guardar a fase.";
            PhaseConfig.Preset preset = track.preset(presetName);
            if (preset == null)
                return "O preset `" + presetName + "` não existe em `" + track.name + "`.";

            PhaseConfig.Phase phase;
            if (phaseIndex < 0 || phaseIndex >= preset.phases.size())
            {
                phase = new PhaseConfig.Phase();
                preset.phases.add(phase);
            }
            else
            {
                phase = preset.phases.get(phaseIndex);
            }
            phase.name = name.trim();
            phase.start = start;
            phase.end = end;
            phase.fade = parsedFade;

            // a lógica de passagem entre fases assume ordem crescente
            preset.phases.sort(Comparator.comparingDouble(p -> p.start));
            return null;
        });
    }

    public String deletePhase(String trackName, String presetName, int phaseIndex)
    {
        return PhaseConfig.edit(config ->
        {
            PhaseConfig.Track track = rawFind(config, trackName);
            if (track == null)
                return "A faixa `" + trackName + "` sumiu do arquivo.";
            if (track.presets.isEmpty())
                return "Essa fase não existe mais.";
            PhaseConfig.Preset preset = track.preset(presetName);
            if (preset == null)
                return "O preset `" + presetName + "` não existe em `" + track.name + "`.";
            if (phaseIndex < 0 || phaseIndex >= preset.phases.size())
                return "Essa fase não existe mais.";

            preset.phases.remove(phaseIndex);
            return null;
        });
    }

    /**
     * Aplica uma posição marcada durante a reprodução. {@code target} é {@code "new"},
     * {@code "start:<i>"} ou {@code "end:<i>"}.
     */
    public String applyMark(String trackName, String presetName, long positionMs, String target)
    {
        double seconds = Math.round(positionMs / 10.0) / 100.0;
        return PhaseConfig.edit(config ->
        {
            PhaseConfig.Track track = rawFind(config, trackName);
            if (track == null)
                return "A faixa `" + trackName + "` sumiu do arquivo.";

            if (track.presets.isEmpty())
                return "A faixa `" + trackName + "` não tem nenhuma segmentação onde guardar a fase.";
            PhaseConfig.Preset preset = track.preset(presetName);
            if (preset == null)
                return "O preset `" + presetName + "` não existe em `" + track.name + "`.";

            if ("new".equals(target))
            {
                PhaseConfig.Phase phase = new PhaseConfig.Phase();
                phase.name = "Fase " + (preset.phases.size() + 1);
                phase.start = seconds;
                phase.end = seconds + 30;   // provisório: o mestre ajusta marcando o fim
                preset.phases.add(phase);
            }
            else
            {
                String[] parts = target.split(":", 2);
                if (parts.length != 2)
                    return "Alvo inválido.";
                int index;
                try
                {
                    index = Integer.parseInt(parts[1]);
                }
                catch (NumberFormatException e)
                {
                    return "Alvo inválido.";
                }
                if (index < 0 || index >= preset.phases.size())
                    return "Essa fase não existe mais.";

                PhaseConfig.Phase phase = preset.phases.get(index);
                if ("start".equals(parts[0]))
                {
                    if (seconds >= phase.end)
                        return "Esse ponto (" + seconds + "s) está depois do fim da fase.";
                    phase.start = seconds;
                }
                else
                {
                    if (seconds <= phase.start)
                        return "Esse ponto (" + seconds + "s) está antes do início da fase.";
                    phase.end = seconds;
                }
            }

            preset.phases.sort(Comparator.comparingDouble(p -> p.start));
            return null;
        });
    }

    /**
     * Se a faixa editada é a que está tocando, recarrega o player com a versão nova para que a
     * mudança valha na hora (o {@link SegmentPlayer} guarda a lista de fases que recebeu).
     */
    public void reloadIfPlaying(Guild guild, String trackName, MessageChannel channel)
    {
        SegmentPlayer player = getSegmentPlayer(guild);
        if (player == null || !player.getSegmentation().trackName().equalsIgnoreCase(trackName))
            return;

        try
        {
            PhaseConfig.Segmentation reloaded = reloadTarget(PhaseConfig.load(), trackName,
                    player.getSegmentation().presetName());
            if (reloaded == null)
                return;
            startAt(guild, channel, reloaded, player.getPhaseIndex(), 0, silent());
        }
        catch (IOException e)
        {
            LOG.warn("Não consegui recarregar a faixa em reprodução", e);
        }
    }

    /**
     * A segmentação a recarregar depois de uma edição: a mesma faixa e o <i>mesmo</i> preset que
     * já estão tocando. Null quando não há o que recarregar.
     *
     * <p>Preset renomeado ou excluído no meio do caminho também devolve null. Cair no primeiro
     * preset da faixa trocaria a segmentação no ar por outra sem o mestre pedir — e ele só veria
     * pelo áudio, porque a edição já respondeu que deu certo.
     */
    static PhaseConfig.Segmentation reloadTarget(PhaseConfig config, String trackName, String presetName)
    {
        PhaseConfig.Track track = rawFind(config, trackName);
        PhaseConfig.Preset preset = track == null ? null : track.preset(presetName);
        if (preset == null || preset.phases.isEmpty())
            return null;
        return new PhaseConfig.Segmentation(track, preset);
    }

    // ── acesso ao estado ─────────────────────────────────────────────────────

    public PhaseConfig loadConfig() throws IOException
    {
        return PhaseConfig.load();
    }

    /** A biblioteca de fases como mensagem nova, para os comandos de texto e slash. */
    public net.dv8tion.jda.api.utils.messages.MessageCreateData buildPanelMessage()
    {
        PhaseConfig config;
        try
        {
            config = PhaseConfig.load();
        }
        catch (IOException e)
        {
            config = new PhaseConfig();
        }
        return net.dv8tion.jda.api.utils.messages.MessageCreateData.fromEditData(
                com.jagrosh.jmusicbot.utils.PhaseLibraryFormatter.buildLibrary(config,
                        com.jagrosh.jmusicbot.utils.PhaseLibrary.View.HOME, null));
    }

    public SegmentPlayer getSegmentPlayer(Guild guild)
    {
        AudioHandler handler = getHandler(guild);
        return handler == null ? null : handler.getSegmentPlayer();
    }

    /**
     * true quando nada está tocando no guild (nem lavaplayer, nem modo fase) — ou seja, a
     * próxima faixa adicionada tocaria imediatamente (ver {@link AudioHandler#addTrack}).
     */
    public boolean isIdle(Guild guild)
    {
        AudioHandler handler = getHandler(guild);
        return handler != null
                && handler.getPlayer().getPlayingTrack() == null
                && handler.getSegmentPlayer() == null;
    }

    /**
     * A faixa de {@code phases.json} cujo {@code source}/{@code file} bate com o que o
     * lavaplayer acabou de resolver, se ela já tiver alguma segmentação cadastrada; senão null.
     */
    public PhaseConfig.Track findMatchingPhases(AudioTrack playing)
    {
        try
        {
            PhaseConfig config = PhaseConfig.load();
            int index = config.indexMatchingPlayback(playing);
            if (index < 0)
                return null;
            PhaseConfig.Track track = config.tracks.get(index);
            return track.presets.isEmpty() ? null : track;
        }
        catch (IOException e)
        {
            LOG.warn("Não consegui checar se a faixa tem fases cadastradas", e);
            return null;
        }
    }

    // ── internos ─────────────────────────────────────────────────────────────

    private PhaseConfig loadOrReport(MusicService.OutputAdapter output)
    {
        try
        {
            return PhaseConfig.load();
        }
        catch (IOException e)
        {
            output.replyError("Não consegui ler as fases: " + e.getMessage());
            return null;
        }
    }

    /** Busca só por nome de faixa (o find geral também casa nome de fase). */
    private static PhaseConfig.Track rawFind(PhaseConfig config, String name)
    {
        for (PhaseConfig.Track track : config.tracks)
        {
            if (track.name != null && track.name.equalsIgnoreCase(name))
                return track;
        }
        return null;
    }

    private static Double parseSeconds(String text)
    {
        if (text == null)
            return null;
        String cleaned = text.trim().replace(',', '.');
        try
        {
            // aceita também mm:ss, que é como o tempo aparece na tela
            if (cleaned.contains(":"))
            {
                String[] parts = cleaned.split(":");
                double total = 0;
                for (String part : parts)
                    total = total * 60 + Double.parseDouble(part);
                return total;
            }
            double value = Double.parseDouble(cleaned);
            return value < 0 ? null : value;
        }
        catch (NumberFormatException e)
        {
            return null;
        }
    }

    private AudioHandler getHandler(Guild guild)
    {
        return (AudioHandler) guild.getAudioManager().getSendingHandler();
    }

    /**
     * Devolve a saída de áudio ao lavaplayer. Para tudo em vez de retomar o que tocava antes:
     * {@link #startAt} pausa (não para) a faixa do lavaplayer ao entrar no modo fase, pra não
     * disparar o fim-de-faixa no meio da captura — mas isso significa que, se o modo fase foi
     * iniciado por cima de uma música que já estava tocando, ela ficava escondida, pausada, e
     * voltava sozinha ao clicar em "Parar", como se o botão não tivesse funcionado.
     */
    private void restoreNormalPlayback(AudioHandler handler)
    {
        handler.stopAndClearQueuePreserveHistory();
    }

    private IntSupplier volumeOf(Guild guild)
    {
        return () -> bot.getSettingsManager().getSettings(guild).getVolume();
    }

    /**
     * A troca de fase acontece na thread de áudio, sem uma interação do Discord à mão pra
     * editar — se só mandasse texto, a tela com os botões (e o "liberar próxima fase") ficaria
     * presa pra sempre na fase antiga.
     */
    private Consumer<String> onPhaseChange(AudioHandler handler, Guild guild, MessageChannel channel)
    {
        return nextPhaseName -> refreshNowPlaying(handler, guild, channel);
    }

    private Runnable onFinish(AudioHandler handler, MessageChannel channel, String trackName)
    {
        return () ->
        {
            restoreNormalPlayback(handler);
            channel.sendMessage("⏹ **" + trackName + "** terminou.").queue();
        };
    }

    /** Redesenha a tela do modo fase na própria mensagem, refletindo a fase atual. */
    private void refreshNowPlaying(AudioHandler handler, Guild guild, MessageChannel channel)
    {
        MessageCreateData nowPlaying = handler.getNowPlaying(guild.getJDA());
        if (nowPlaying != null)
            editOrSend(handler.getSegmentNowPlayingMessage(), channel, nowPlaying,
                    message -> trackMessage(handler, guild, message));
    }

    /**
     * Entrega a mensagem ao {@link com.jagrosh.jmusicbot.audio.NowPlayingHandler}, que é quem a
     * atualiza quando a música acaba e a apaga quando outra começa.
     */
    private void trackMessage(AudioHandler handler, Guild guild, Message message)
    {
        bot.getNowplayingHandler().adoptMessage(message);
        if (handler.getSegmentPlayer() != null)
            handler.setSegmentNowPlayingMessage(message);
        else
            // o modo fase acabou enquanto o Discord respondia: redesenha com o estado de agora
            bot.getNowplayingHandler().requestReconcile(guild.getIdLong());
    }

    /**
     * Edita a mensagem do player, ou manda uma nova se ela sumiu (apagada, permissão perdida) —
     * é dela que saem os controles do modo fase, então falhar calado deixaria os botões presos
     * num estado velho pelo resto da sessão.
     */
    private static void editOrSend(Message previous, MessageChannel channel, MessageCreateData content,
                                   Consumer<Message> remember)
    {
        if (previous == null)
        {
            channel.sendMessage(content).queue(remember::accept);
            return;
        }
        previous.editMessage(MessageEditData.fromCreateData(content))
                .queue(remember::accept, error -> channel.sendMessage(content).queue(remember::accept));
    }

    /** Para recargas internas, onde o usuário já teve resposta pela interação. */
    private static MusicService.OutputAdapter silent()
    {
        return new com.jagrosh.jmusicbot.commands.BaseOutputAdapter() { };
    }

    private static String rootMessage(Throwable error)
    {
        Throwable cause = error;
        while (cause.getCause() != null)
            cause = cause.getCause();
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }
}
