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

import java.util.List;

/**
 * Pastas da biblioteca de fases. Só mexe em atalhos: nenhum método daqui altera uma música.
 *
 * <p>Todo método devolve a mensagem de erro para o usuário, ou {@code null} em sucesso.
 */
public class FolderService
{
    public static final int MAX_NAME = 100;

    /** Cria a pasta, já com a música dentro quando {@code track} não é null. */
    public String create(String name, String track, String preset)
    {
        return PhaseConfig.edit(config ->
        {
            String error = invalidName(config, name, null);
            if (error != null)
                return error;

            PhaseConfig.Folder folder = new PhaseConfig.Folder();
            folder.name = name.trim();
            config.folders.add(folder);
            return track == null ? null : mark(config, track, preset, List.of(folder.name), List.of(folder.name));
        });
    }

    public String rename(String oldName, String newName)
    {
        return PhaseConfig.edit(config ->
        {
            PhaseConfig.Folder folder = config.folder(oldName);
            if (folder == null)
                return missing(oldName);
            String error = invalidName(config, newName, folder);
            if (error != null)
                return error;
            folder.name = newName.trim();
            return null;
        });
    }

    public String delete(String name)
    {
        return PhaseConfig.edit(config ->
        {
            PhaseConfig.Folder folder = config.folder(name);
            if (folder == null)
                return missing(name);
            config.folders.remove(folder);
            return null;
        });
    }

    /**
     * Deixa o par música + preset exatamente nas pastas {@code selected}, entre as que estavam na
     * tela ({@code shown}). As de outras páginas não mudam: ninguém as viu para desmarcar.
     */
    public String setMembership(String track, String preset, List<String> shown, List<String> selected)
    {
        return PhaseConfig.edit(config -> mark(config, track, preset, shown, selected));
    }

    private static String mark(PhaseConfig config, String trackName, String presetName,
                               List<String> shown, List<String> selected)
    {
        PhaseConfig.Track track = config.track(trackName);
        if (track == null)
            return "A faixa `" + trackName + "` sumiu do arquivo.";
        PhaseConfig.Preset preset = track.preset(presetName);
        if (preset == null)
            return "O preset `" + presetName + "` não existe em `" + track.name + "`.";

        for (String name : shown)
        {
            PhaseConfig.Folder folder = config.folder(name);
            if (folder == null)
                continue;   // apagada por outra pessoa enquanto a tela estava aberta
            boolean wanted = selected.stream().anyMatch(name::equalsIgnoreCase);
            boolean present = folder.items.stream().anyMatch(i -> i.pointsTo(track.name, preset.name));
            if (wanted && !present)
                folder.items.add(new PhaseConfig.Item(track.name, preset.name));
            else if (!wanted)
                folder.items.removeIf(i -> i.pointsTo(track.name, preset.name));
        }
        return null;
    }

    private static String invalidName(PhaseConfig config, String name, PhaseConfig.Folder self)
    {
        if (name == null || name.isBlank())
            return "O nome da pasta não pode ficar vazio.";
        if (name.trim().length() > MAX_NAME)
            return "O nome da pasta pode ter no máximo " + MAX_NAME + " caracteres.";
        PhaseConfig.Folder clash = config.folder(name.trim());
        return clash == null || clash == self ? null
                : "Já existe uma pasta chamada `" + clash.name + "`.";
    }

    private static String missing(String name)
    {
        return "A pasta `" + name + "` não existe mais.";
    }
}
