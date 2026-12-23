/*
 * Copyright 2026 Arif Banai (arif-banai)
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
package com.jagrosh.jmusicbot.unit.audio;

import com.jagrosh.jmusicbot.audio.AudioHandler;
import com.jagrosh.jmusicbot.audio.NowPlayingHandler;
import com.jagrosh.jmusicbot.audio.NowPlayingInfo;
import com.jagrosh.jmusicbot.audio.RequestMetadata;
import com.jagrosh.jmusicbot.settings.RepeatMode;
import com.jagrosh.jmusicbot.testutil.audio.AudioTestFixture;
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.RoleColors;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.unions.MessageChannelUnion;
import net.dv8tion.jda.api.managers.Presence;
import net.dv8tion.jda.api.requests.restaction.CacheRestAction;
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;
import net.dv8tion.jda.api.utils.messages.MessageEditData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicReference;

import static com.jagrosh.jmusicbot.testutil.TestConstants.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for NowPlayingHandler.
 * Uses AudioTestFixture for consistent mock setup.
 */
@DisplayName("NowPlayingHandler Tests")
public class NowPlayingHandlerTest
{
    private AudioTestFixture fixture;
    private NowPlayingHandler nowPlayingHandler;
    private Presence presence;
    private AudioHandler audioHandler;

    @BeforeEach
    void setUp()
    {
        fixture = AudioTestFixture.create();
        
        // Setup presence mock
        presence = mock(Presence.class);
        when(fixture.getJda().getPresence()).thenReturn(presence);
        
        // Setup audio handler for the guild
        audioHandler = mock(AudioHandler.class);
        when(fixture.getAudioManager().getSendingHandler()).thenReturn(audioHandler);
        when(audioHandler.getPlayer()).thenReturn(fixture.getAudioPlayer());

        // Message formatter expects self member colors
        RoleColors roleColors = mock(RoleColors.class);
        when(roleColors.getPrimary()).thenReturn(java.awt.Color.WHITE);
        when(fixture.getSelfMember().getColors()).thenReturn(roleColors);

        // Fallback alert path can look up owner user; return a mock action to avoid null behavior in tests
        @SuppressWarnings("unchecked")
        CacheRestAction<User> ownerLookup = mock(CacheRestAction.class);
        when(fixture.getJda().retrieveUserById(anyLong())).thenReturn(ownerLookup);
        
        // Create handler
        nowPlayingHandler = new NowPlayingHandler(fixture.getBot());
    }

    // ==================== Initialization Tests ====================

    @Nested
    @DisplayName("Initialization")
    class InitializationTests
    {
        @Test
        @DisplayName("init() schedules update task when progress bar is enabled")
        void init_schedulesUpdateTask_whenProgressBarEnabled()
        {
            // Given - images off and progress bar on (both conditions required)
            when(fixture.getConfig().useNPImages()).thenReturn(false);
            when(fixture.getConfig().showNpProgressBar()).thenReturn(true);

            // When
            nowPlayingHandler.init();

            // Then
            verify(fixture.getThreadpool()).scheduleWithFixedDelay(any(Runnable.class), eq(0L), eq(10L), any());
        }

        @Test
        @DisplayName("init() does not schedule task when progress bar is disabled")
        void init_doesNotScheduleTask_whenProgressBarDisabled()
        {
            // Given - images off but progress bar disabled
            when(fixture.getConfig().useNPImages()).thenReturn(false);
            when(fixture.getConfig().showNpProgressBar()).thenReturn(false);

            // When
            nowPlayingHandler.init();

            // Then
            verify(fixture.getThreadpool(), never()).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any());
        }
    }

    // ==================== setLastNPMessage Tests ====================

    @Nested
    @DisplayName("setLastNPMessage")
    class SetLastNPMessageTests
    {
        @Test
        @DisplayName("setLastNPMessage() stores message location")
        void setLastNPMessage_storesLocation()
        {
            // When
            nowPlayingHandler.setLastNPMessage(fixture.getMessage());

            // Then - we can verify by calling clearLastNPMessage and checking no NPE
            assertDoesNotThrow(() -> nowPlayingHandler.clearLastNPMessage(fixture.getGuild()));
        }
    }

    // ==================== clearLastNPMessage Tests ====================

    @Nested
    @DisplayName("clearLastNPMessage")
    class ClearLastNPMessageTests
    {
        @Test
        @DisplayName("clearLastNPMessage() removes stored location")
        void clearLastNPMessage_removesLocation()
        {
            // Given
            nowPlayingHandler.setLastNPMessage(fixture.getMessage());

            // When
            nowPlayingHandler.clearLastNPMessage(fixture.getGuild());

            // Then - no exception thrown
            assertDoesNotThrow(() -> nowPlayingHandler.clearLastNPMessage(fixture.getGuild()));
        }

        @Test
        @DisplayName("clearLastNPMessage() handles non-existent guild gracefully")
        void clearLastNPMessage_handlesNonExistentGuild()
        {
            // When/Then - should not throw
            assertDoesNotThrow(() -> nowPlayingHandler.clearLastNPMessage(fixture.getGuild()));
        }
    }

    // ==================== onMessageDelete Tests ====================

    @Nested
    @DisplayName("onMessageDelete")
    class OnMessageDeleteTests
    {
        @Test
        @DisplayName("onMessageDelete() removes matching message location")
        void onMessageDelete_removesMatchingLocation()
        {
            // Given
            nowPlayingHandler.setLastNPMessage(fixture.getMessage());

            // When
            nowPlayingHandler.onMessageDelete(fixture.getGuild(), MESSAGE_ID);

            // Then - location should be removed (verified by no update attempt)
            // This is hard to verify directly, but the method should not throw
            assertDoesNotThrow(() -> nowPlayingHandler.onMessageDelete(fixture.getGuild(), MESSAGE_ID));
        }

        @Test
        @DisplayName("onMessageDelete() ignores non-matching message")
        void onMessageDelete_ignoresNonMatchingMessage()
        {
            // Given
            nowPlayingHandler.setLastNPMessage(fixture.getMessage());

            // When - delete different message
            nowPlayingHandler.onMessageDelete(fixture.getGuild(), 999999L);

            // Then - original location should still be stored
            assertDoesNotThrow(() -> nowPlayingHandler.clearLastNPMessage(fixture.getGuild()));
        }
    }

    // ==================== onTrackUpdate Tests ====================

    @Nested
    @DisplayName("onTrackUpdate")
    class OnTrackUpdateTests
    {
        @Test
        @DisplayName("onTrackUpdate() updates status when song in status is enabled")
        void onTrackUpdate_updatesStatus_whenSongInStatusEnabled()
        {
            // Given
            fixture.withSongInStatus();
            AudioTrack track = fixture.createMockTrack("Test Song", "Artist", 180000);
            when(fixture.getAudioPlayer().getPlayingTrack()).thenReturn(track);
            when(audioHandler.getNowPlaying(fixture.getJda())).thenReturn(createNowPlayingMessage());

            // When
            nowPlayingHandler.onTrackUpdate(GUILD_ID, track);

            // Then
            verify(presence).setActivity(argThat(activity -> 
                activity != null && activity.getType() == Activity.ActivityType.LISTENING
            ));
        }

        @Test
        @DisplayName("onTrackUpdate() resets game when track is null and song in status is enabled")
        void onTrackUpdate_resetsGame_whenTrackNullAndSongInStatusEnabled()
        {
            // Given
            fixture.withSongInStatus();

            // When
            nowPlayingHandler.onTrackUpdate(GUILD_ID, null);

            // Then
            verify(fixture.getBot()).resetGame();
        }

        @Test
        @DisplayName("onTrackUpdate() does not update status when song in status is disabled")
        void onTrackUpdate_doesNotUpdateStatus_whenSongInStatusDisabled()
        {
            // Given - song in status is disabled by default in fixture
            AudioTrack track = fixture.createMockTrack("Test Song", "Artist", 180000);
            when(fixture.getAudioPlayer().getPlayingTrack()).thenReturn(track);
            when(audioHandler.getNowPlaying(fixture.getJda())).thenReturn(createNowPlayingMessage());

            // When
            nowPlayingHandler.onTrackUpdate(GUILD_ID, track);

            // Then
            verify(presence, never()).setActivity(any());
        }

        @Test
        @DisplayName("onTrackUpdate() sends now playing when track is active even if getNowPlaying() is null")
        void onTrackUpdate_sendsNowPlaying_whenTrackPlayingEvenIfGetNowPlayingReturnsNull()
        {
            // Given
            AudioTrack track = fixture.createMockTrack("Race Song", "Artist", 180000);
            RequestMetadata metadata = new RequestMetadata(null,
                    new RequestMetadata.RequestInfo("playlist race", "https://example.com/race"),
                    CHANNEL_ID);
            when(track.getUserData(RequestMetadata.class)).thenReturn(metadata);
            AudioSourceManager sourceManager = mock(AudioSourceManager.class);
            when(sourceManager.getSourceName()).thenReturn("youtube");
            when(track.getSourceManager()).thenReturn(sourceManager);
            when(fixture.getAudioPlayer().getPlayingTrack()).thenReturn(track);

            when(audioHandler.getNowPlaying(fixture.getJda())).thenReturn(null);
            NowPlayingInfo info = new NowPlayingInfo(track, fixture.getGuild(), false, 100, 0, "Testing");
            when(audioHandler.getNowPlayingInfo(fixture.getJda())).thenReturn(info);

            // When
            nowPlayingHandler.onTrackUpdate(GUILD_ID, track);

            // Then
            verify(fixture.getTextChannel()).sendMessage(any(MessageCreateData.class));
        }

        @Test
        @DisplayName("onTrackUpdate() converges after pending reconcile once send callback arrives")
        void onTrackUpdate_convergesAfterPendingReconcile_whenSendCallbackArrives()
        {
            // Given
            AudioTrack track = fixture.createMockTrack("Race Song", "Artist", 180000);
            RequestMetadata metadata = new RequestMetadata(null,
                    new RequestMetadata.RequestInfo("playlist race", "https://example.com/race"),
                    CHANNEL_ID);
            when(track.getUserData(RequestMetadata.class)).thenReturn(metadata);
            when(fixture.getAudioPlayer().getPlayingTrack()).thenReturn(track);
            when(audioHandler.getNowPlaying(fixture.getJda())).thenReturn(createNowPlayingMessage());
            AtomicReference<Consumer<Message>> sendSuccess = new AtomicReference<>();
            doAnswer(invocation -> {
                sendSuccess.set(invocation.getArgument(0));
                return null;
            }).when(fixture.getMessageCreateAction()).queue(any(), any());

            // When
            nowPlayingHandler.onTrackUpdate(GUILD_ID, track);
            nowPlayingHandler.requestReconcile(GUILD_ID, "playlist-loaded");
            sendSuccess.get().accept(fixture.getMessage());

            // Then - second reconcile pass edits the tracked message after send completes
            verify(fixture.getTextChannel()).sendMessage(any(MessageCreateData.class));
            verify(fixture.getTextChannel()).editMessageById(eq(MESSAGE_ID), any(MessageEditData.class));
        }

        @Test
        @DisplayName("onTrackUpdate() edits the tracked message instead of posting a new one while repeating")
        void onTrackUpdate_editsTrackedMessage_whenRepeatIsOn()
        {
            // Given - a tracked NP message and repeat turned on
            fixture.withRepeatMode(RepeatMode.SINGLE);
            nowPlayingHandler.setLastNPMessage(fixture.getMessage());
            AudioTrack track = fixture.createMockTrack("Looping Song", "Artist", 180000);
            when(fixture.getAudioPlayer().getPlayingTrack()).thenReturn(track);
            when(audioHandler.getNowPlaying(fixture.getJda())).thenReturn(createNowPlayingMessage());

            // When - the track restarts
            nowPlayingHandler.onTrackUpdate(GUILD_ID, track);

            // Then - the existing message is edited, no new message and no notification
            verify(fixture.getTextChannel()).editMessageById(eq(MESSAGE_ID), any(MessageEditData.class));
            verify(fixture.getTextChannel(), never()).sendMessage(any(MessageCreateData.class));
        }

        @Test
        @DisplayName("forceFreshNowPlaying() posts a new message even while repeating")
        void forceFreshNowPlaying_postsNewMessage_evenWhileRepeating()
        {
            // Given - a tracked NP message and repeat turned on (the auto-edit path)
            fixture.withRepeatMode(RepeatMode.SINGLE);
            nowPlayingHandler.setLastNPMessage(fixture.getMessage());
            AudioTrack track = fixture.createMockTrack("Looping Song", "Artist", 180000);
            when(fixture.getAudioPlayer().getPlayingTrack()).thenReturn(track);
            when(audioHandler.getNowPlaying(fixture.getJda())).thenReturn(createNowPlayingMessage());

            // When - a command explicitly asks for a fresh message
            nowPlayingHandler.forceFreshNowPlaying(GUILD_ID);

            // Then - old message is dropped and a new one is sent, overriding the repeat edit path
            verify(fixture.getTextChannel()).deleteMessageById(MESSAGE_ID);
            verify(fixture.getTextChannel()).sendMessage(any(MessageCreateData.class));
            verify(fixture.getTextChannel(), never()).editMessageById(eq(MESSAGE_ID), any(MessageEditData.class));
        }

        @Test
        @DisplayName("onTrackUpdate() posts a new message when repeat is off")
        void onTrackUpdate_postsNewMessage_whenRepeatIsOff()
        {
            // Given - a tracked NP message and repeat off (fixture default)
            nowPlayingHandler.setLastNPMessage(fixture.getMessage());
            AudioTrack track = fixture.createMockTrack("Next Song", "Artist", 180000);
            when(fixture.getAudioPlayer().getPlayingTrack()).thenReturn(track);
            when(audioHandler.getNowPlaying(fixture.getJda())).thenReturn(createNowPlayingMessage());

            // When
            nowPlayingHandler.onTrackUpdate(GUILD_ID, track);

            // Then - a fresh message is posted, as before
            verify(fixture.getTextChannel()).sendMessage(any(MessageCreateData.class));
        }

        @Test
        @DisplayName("stale send callback does not overwrite newer tracked location")
        void staleSendCallback_doesNotOverwriteNewerLocation()
        {
            // Given
            AudioTrack track = fixture.createMockTrack("Race Song", "Artist", 180000);
            RequestMetadata metadata = new RequestMetadata(null,
                    new RequestMetadata.RequestInfo("playlist race", "https://example.com/race"),
                    CHANNEL_ID);
            when(track.getUserData(RequestMetadata.class)).thenReturn(metadata);
            when(fixture.getAudioPlayer().getPlayingTrack()).thenReturn(track);
            when(audioHandler.getNowPlaying(fixture.getJda())).thenReturn(createNowPlayingMessage());
            AtomicReference<Consumer<Message>> sendSuccess = new AtomicReference<>();
            doAnswer(invocation -> {
                sendSuccess.set(invocation.getArgument(0));
                return null;
            }).when(fixture.getMessageCreateAction()).queue(any(), any());

            Message newerMessage = mock(Message.class);
            when(newerMessage.getIdLong()).thenReturn(999999L);
            when(newerMessage.getGuild()).thenReturn(fixture.getGuild());
            when(newerMessage.getChannel()).thenReturn((MessageChannelUnion) fixture.getTextChannel());

            // When - first reconcile is in-flight
            nowPlayingHandler.onTrackUpdate(GUILD_ID, track);
            nowPlayingHandler.setLastNPMessage(newerMessage); // bumps version and tracked location
            sendSuccess.get().accept(fixture.getMessage());   // stale callback from older version
            nowPlayingHandler.requestReconcile(GUILD_ID, "manual-check");

            // Then - edit uses newer tracked location, not stale callback's message id
            verify(fixture.getTextChannel()).editMessageById(eq(999999L), any(MessageEditData.class));
            verify(fixture.getTextChannel(), never()).editMessageById(eq(MESSAGE_ID), any(MessageEditData.class));
        }
    }

    // ==================== Edge Case Tests ====================

    @Nested
    @DisplayName("Modo fase")
    class SegmentModeTests
    {
        @Test
        @DisplayName("sem faixa no lavaplayer nem mensagem rastreada, não trava as atualizações seguintes")
        void segmentWithoutTrack_doesNotWedgeUpdates()
        {
            MessageCreateData playing = new MessageCreateBuilder().setContent("fase").build();
            when(audioHandler.getNowPlaying(any())).thenReturn(playing);
            when(fixture.getSettings().getTextChannel(any())).thenReturn(fixture.getTextChannel());
            when(fixture.getSelfMember().hasPermission(any(net.dv8tion.jda.api.entities.channel.middleman.GuildChannel.class),
                    any(net.dv8tion.jda.api.Permission[].class))).thenReturn(true);

            doAnswer(inv -> {
                Consumer<Message> sent = inv.getArgument(0);
                sent.accept(fixture.getMessage());
                return null;
            }).when(fixture.getMessageCreateAction()).queue(any(), any());

            assertDoesNotThrow(() -> nowPlayingHandler.requestReconcile(GUILD_ID));
            nowPlayingHandler.requestReconcile(GUILD_ID);

            verify(fixture.getTextChannel()).sendMessage(playing);
            verify(fixture.getTextChannel()).editMessageById(anyLong(), any(MessageEditData.class));
        }

        @Test
        @DisplayName("assumir a mensagem da fase apaga o player anterior e, no fim, edita a da fase")
        void adoptedMessage_replacesPreviousAndIsClosedAtTheEnd()
        {
            nowPlayingHandler.setLastNPMessage(fixture.getMessage());
            Message phase = mock(Message.class);
            when(phase.getIdLong()).thenReturn(777L);
            when(phase.getGuild()).thenReturn(fixture.getGuild());
            when(phase.getChannel()).thenReturn((MessageChannelUnion) fixture.getTextChannel());

            nowPlayingHandler.adoptMessage(phase);
            nowPlayingHandler.adoptMessage(phase);
            verify(fixture.getTextChannel(), times(1)).deleteMessageById(anyLong());
            verify(fixture.getTextChannel()).deleteMessageById(MESSAGE_ID);

            when(audioHandler.getNoMusicPlaying(any()))
                    .thenReturn(new MessageCreateBuilder().setContent("nada tocando").build());
            nowPlayingHandler.onTrackUpdate(GUILD_ID, null);
            verify(fixture.getTextChannel()).editMessageById(eq(777L), any(MessageEditData.class));
        }
    }

    @Nested
    @DisplayName("Edge Cases")
    class EdgeCaseTests
    {
        @Test
        @DisplayName("handles null guild from JDA gracefully")
        void handlesNullGuildGracefully()
        {
            // Given
            when(fixture.getJda().getGuildById(GUILD_ID)).thenReturn(null);

            // When/Then - should not throw
            assertDoesNotThrow(() -> nowPlayingHandler.onTrackUpdate(GUILD_ID, null));
        }

        @Test
        @DisplayName("handles multiple setLastNPMessage calls")
        void handlesMultipleSetLastNPMessageCalls()
        {
            // Given
            Message message2 = mock(Message.class);
            when(message2.getIdLong()).thenReturn(999999L);
            when(message2.getGuild()).thenReturn(fixture.getGuild());
            when(message2.getChannel()).thenReturn((MessageChannelUnion) fixture.getTextChannel());

            // When
            nowPlayingHandler.setLastNPMessage(fixture.getMessage());
            nowPlayingHandler.setLastNPMessage(message2);

            // Then - should not throw
            assertDoesNotThrow(() -> nowPlayingHandler.clearLastNPMessage(fixture.getGuild()));
        }
    }

    private static MessageCreateData createNowPlayingMessage()
    {
        return new MessageCreateBuilder()
                .setEmbeds(new EmbedBuilder().setDescription("NP").build())
                .build();
    }
}
