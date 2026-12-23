package com.jagrosh.jmusicbot.unit.utils;

import com.jagrosh.jmusicbot.audio.PhaseConfig;
import com.jagrosh.jmusicbot.utils.PanelId;
import com.jagrosh.jmusicbot.utils.PhaseLibrary.View;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PanelIdTest
{
    @Test
    @DisplayName("a busca volta igual mesmo com dois-pontos e emoji")
    void roundTripsQueryWithColonAndEmoji()
    {
        PanelId id = new PanelId("page", "2", "", "", new View("all", 3, "a:b 🔥"));
        assertEquals(id, PanelId.decode(id.encode()));
        PanelId empty = new PanelId("back", "", "aa", "bb", View.HOME);
        assertEquals(empty, PanelId.decode(empty.encode()));
    }

    @Test
    @DisplayName("o pior caso cabe nos 100 caracteres do Discord")
    void worstCaseFitsDiscordLimit()
    {
        String key = PhaseConfig.key("x");
        String id = new PanelId("presetmodal", "rename", key, key,
                new View(key, 999, "a".repeat(30))).encode();
        assertTrue(id.length() <= 100, id);
    }

    @Test
    @DisplayName("id de painel antigo, ou de outra tela, não é lido como painel")
    void oldFormatIsRejected()
    {
        assertNull(PanelId.decode("phase:add:0:1"));
        assertNull(PanelId.decode("phase:phasemodal:0:1:-1"));
        assertNull(PanelId.decode("phase:page:a:b:c:all:x:"));
        assertNull(PanelId.decode("np_stop"));
    }
}
