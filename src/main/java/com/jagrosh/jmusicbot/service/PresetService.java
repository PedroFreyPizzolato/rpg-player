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

import com.jagrosh.jmusicbot.audio.PhaseConfig;

/**
 * Cria, duplica, renomeia e exclui as segmentações de uma faixa. Fica fora do
 * {@link PhaseService}, que já passa das 800 linhas, porque é a única lógica de dados
 * realmente nova — o resto do serviço só ganhou um parâmetro.
 *
 * <p>Todo método devolve a mensagem de erro para o usuário, ou {@code null} em sucesso,
 * seguindo o padrão do {@link PhaseService}.
 */
public class PresetService
{
    public String create(String trackName, String presetName, String copyFrom)
    {
        if (presetName == null || presetName.isBlank())
            return "O nome do preset não pode ficar vazio.";

        return PhaseConfig.edit(config ->
        {
            PhaseConfig.Track track = find(config, trackName);
            if (track == null)
                return "A faixa `" + trackName + "` sumiu do arquivo.";

            String name = presetName.trim();
            PhaseConfig.Preset clash = track.preset(name);
            if (clash != null)
                return "`" + track.name + "` já tem um preset chamado `" + clash.name + "`.";

            PhaseConfig.Preset created;
            if (copyFrom == null || copyFrom.isBlank())
            {
                created = new PhaseConfig.Preset();
                created.name = name;
            }
            else
            {
                PhaseConfig.Preset origin = track.preset(copyFrom);
                if (origin == null)
                    return "O preset `" + copyFrom + "` não existe em `" + track.name + "`.";
                created = origin.copyAs(name);
            }

            track.presets.add(created);
            return null;
        });
    }

    public String rename(String trackName, String oldName, String newName)
    {
        if (newName == null || newName.isBlank())
            return "O nome do preset não pode ficar vazio.";

        return PhaseConfig.edit(config ->
        {
            PhaseConfig.Track track = find(config, trackName);
            if (track == null)
                return "A faixa `" + trackName + "` sumiu do arquivo.";

            PhaseConfig.Preset preset = track.preset(oldName);
            if (preset == null)
                return "O preset `" + oldName + "` não existe em `" + track.name + "`.";

            String name = newName.trim();
            PhaseConfig.Preset clash = track.preset(name);
            if (clash != null && clash != preset)
                return "`" + track.name + "` já tem um preset chamado `" + clash.name + "`.";

            for (PhaseConfig.Folder folder : config.folders)
                for (PhaseConfig.Item item : folder.items)
                    if (item.pointsTo(track.name, preset.name))
                        item.preset = name;
            preset.name = name;
            return null;
        });
    }

    public String delete(String trackName, String presetName)
    {
        return PhaseConfig.edit(config ->
        {
            PhaseConfig.Track track = find(config, trackName);
            if (track == null)
                return "A faixa `" + trackName + "` sumiu do arquivo.";

            PhaseConfig.Preset preset = track.preset(presetName);
            if (preset == null)
                return "O preset `" + presetName + "` não existe em `" + track.name + "`.";
            // sem preset nenhum a faixa deixaria de ser reconhecida pela detecção de modo fase
            if (track.presets.size() <= 1)
                return "`" + preset.name + "` é o único preset de `" + track.name
                        + "`. Apague a faixa inteira, ou crie outro preset antes.";

            track.presets.remove(preset);
            repointShortcuts(config, track, preset.name);
            return null;
        });
    }

    /**
     * O atalho do preset excluído passa ao primeiro que sobrou, para a música não sumir da pasta.
     * Se a pasta já tinha esse outro, o atalho só sai: dois iguais não serviriam para nada.
     */
    private static void repointShortcuts(PhaseConfig config, PhaseConfig.Track track, String deleted)
    {
        String first = track.presets.get(0).name;
        for (PhaseConfig.Folder folder : config.folders)
        {
            boolean alreadyThere = folder.items.stream().anyMatch(i -> i.pointsTo(track.name, first));
            if (alreadyThere)
                folder.items.removeIf(i -> i.pointsTo(track.name, deleted));
            else
                folder.items.stream().filter(i -> i.pointsTo(track.name, deleted))
                        .forEach(i -> i.preset = first);
        }
    }

    private static PhaseConfig.Track find(PhaseConfig config, String name)
    {
        for (PhaseConfig.Track track : config.tracks)
            if (track.name != null && track.name.equalsIgnoreCase(name))
                return track;
        return null;
    }
}
