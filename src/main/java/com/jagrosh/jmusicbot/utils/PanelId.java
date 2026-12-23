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

import com.jagrosh.jmusicbot.utils.PhaseLibrary.View;

/**
 * O id de um componente do painel de fases: a ação, sobre o quê, e onde a biblioteca estava.
 * Guardar tudo aqui dispensa estado no bot, então o painel sobrevive a um reinício e cada pessoa
 * navega no seu.
 *
 * <p>Formato: {@code phase:acao:extra:faixa:preset:pasta:pagina:busca}. A busca vem por último
 * porque é o único pedaço que pode conter {@code :}.
 */
public record PanelId(String action, String extra, String track, String preset, View view)
{
    private static final int PARTS = 8;

    /** A mesma tela, noutra ação. */
    public PanelId with(String newAction, String newExtra)
    {
        return new PanelId(newAction, newExtra, track, preset, view);
    }

    public String encode()
    {
        return PhaseMessageFormatter.PREFIX + String.join(":", action, extra, track, preset,
                view.folder(), String.valueOf(view.page()), view.query());
    }

    /** Null quando o id não é do painel, ou veio de um painel aberto numa versão antiga do bot. */
    public static PanelId decode(String id)
    {
        if (!id.startsWith(PhaseMessageFormatter.PREFIX))
            return null;
        String[] parts = id.split(":", PARTS);
        if (parts.length != PARTS)
            return null;
        try
        {
            return new PanelId(parts[1], parts[2], parts[3], parts[4],
                    new View(parts[5], Integer.parseInt(parts[6]), parts[7]));
        }
        catch (NumberFormatException e)
        {
            return null;
        }
    }
}
