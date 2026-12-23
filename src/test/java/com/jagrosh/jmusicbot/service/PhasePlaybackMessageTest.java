package com.jagrosh.jmusicbot.service;

import com.jagrosh.jmusicbot.audio.AudioHandler;
import com.jagrosh.jmusicbot.audio.PhaseConfig;
import com.jagrosh.jmusicbot.audio.SegmentCapture;
import com.jagrosh.jmusicbot.audio.SegmentPlayer;
import com.jagrosh.jmusicbot.commands.BaseOutputAdapter;
import com.jagrosh.jmusicbot.testutil.audio.AudioTestFixture;
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static com.jagrosh.jmusicbot.testutil.TestConstants.GUILD_ID;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A mensagem do modo fase precisa ter dono, senão fica no canal como se ainda tocasse. */
class PhasePlaybackMessageTest
{
    private AudioTestFixture fixture;
    private AudioHandler handler;

    @BeforeEach
    void setUp()
    {
        fixture = AudioTestFixture.create();
        handler = mock(AudioHandler.class);
        when(handler.getPlayer()).thenReturn(fixture.getAudioPlayer());
        when(handler.getNowPlaying(any())).thenReturn(new MessageCreateBuilder().setContent("fase").build());
        when(fixture.getAudioManager().getSendingHandler()).thenReturn(handler);
        when(fixture.getTextChannel().sendMessage(anyString())).thenReturn(fixture.getMessageCreateAction());
        SegmentCapture capture = mock(SegmentCapture.class);
        when(capture.captureAsync(anyString(), anyLong(), anyLong()))
                .thenReturn(CompletableFuture.completedFuture(new byte[SegmentPlayer.FRAME_BYTES * 2]));
        when(fixture.getBot().getSegmentCapture()).thenReturn(capture);
    }

    private SegmentPlayer start()
    {
        PhaseConfig.Phase phase = new PhaseConfig.Phase();
        phase.name = "Loop";
        phase.start = 0;
        phase.end = 0.04;
        PhaseConfig.Preset preset = new PhaseConfig.Preset();
        preset.name = "Padrão";
        preset.phases.add(phase);
        PhaseConfig.Track track = new PhaseConfig.Track();
        track.name = "Knights";
        track.source = "https://youtu.be/x";
        track.presets.add(preset);

        new PhaseService(fixture.getBot()).startAt(fixture.getGuild(), fixture.getTextChannel(),
                new PhaseConfig.Segmentation(track, preset), 0, 0, new BaseOutputAdapter() { });
        ArgumentCaptor<SegmentPlayer> player = ArgumentCaptor.forClass(SegmentPlayer.class);
        verify(handler).setSegmentPlayer(player.capture());
        return player.getValue();
    }

    @Test
    @DisplayName("a mensagem da fase é entregue ao NowPlayingHandler")
    void phaseMessageIsTracked()
    {
        when(handler.getSegmentPlayer()).thenReturn(mock(SegmentPlayer.class));
        start();

        verify(fixture.getNowPlayingHandler()).adoptMessage(fixture.getMessage());
        verify(handler).setSegmentNowPlayingMessage(fixture.getMessage());
    }

    @Test
    @DisplayName("se a fase acabou antes de o Discord responder, a mensagem é redesenhada")
    void lateMessageIsReconciled()
    {
        when(handler.getSegmentPlayer()).thenReturn(null);
        start();

        verify(handler, never()).setSegmentNowPlayingMessage(any());
        verify(fixture.getNowPlayingHandler()).requestReconcile(GUILD_ID);
    }

    @Test
    @DisplayName("a música tocando até o fim encerra o modo fase")
    void naturalEndStopsPlayback()
    {
        SegmentPlayer player = start();
        player.unlockNext();
        for (int i = 0; i < 20 && player.canProvide(); i++)
            player.provide20MsAudio();

        verify(handler).stopAndClearQueuePreserveHistory();
    }
}
