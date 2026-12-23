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

import com.jagrosh.jmusicbot.audio.PhaseConfig;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** O que a biblioteca de fases mostra: filtro por pasta, busca, ordem e páginas. Sem Discord. */
public final class PhaseLibrary
{
    /** Não colidem com chave de pasta, que tem sempre 10 dígitos hexadecimais. */
    public static final String ALL = "all";
    public static final String NONE = "none";

    public static final int PAGE_SIZE = 25;
    /** 25 opções do select, menos Todas, Sem pasta, anteriores e seguintes. */
    public static final int FOLDERS_PER_PAGE = 21;
    public static final int MAX_QUERY = 30;

    /** Onde a pessoa está: pasta (chave, {@link #ALL} ou {@link #NONE}), página e busca. */
    public record View(String folder, int page, String query)
    {
        public static final View HOME = new View(ALL, 0, "");
    }

    /** Uma linha da lista. {@code preset} é null na faixa que não tem nenhum. */
    public record Entry(PhaseConfig.Track track, PhaseConfig.Preset preset)
    {
    }

    public record Page<T>(List<T> items, int page, int pages, int total)
    {
    }

    private PhaseLibrary()
    {
    }

    /** As músicas de {@code view}, em ordem alfabética, ou null se a pasta não existe mais. */
    public static Page<Entry> browse(PhaseConfig config, View view)
    {
        String query = normalize(view.query());
        List<Entry> found = new ArrayList<>();

        if (ALL.equals(view.folder()) || NONE.equals(view.folder()))
        {
            Set<String> seen = new HashSet<>();
            for (PhaseConfig.Track track : config.tracks)
            {
                // nomes iguais só existem em arquivo antigo; o painel acha pelo nome, então a
                // segunda abriria a primeira
                if (track.name == null || !seen.add(PhaseConfig.key(track.name)))
                    continue;
                if (NONE.equals(view.folder()) && !config.foldersWith(track.name, null).isEmpty())
                    continue;
                Entry entry = match(track, query);
                if (entry != null)
                    found.add(entry);
            }
        }
        else
        {
            PhaseConfig.Folder folder = config.folderByKey(view.folder());
            if (folder == null)
                return null;
            Set<String> seen = new HashSet<>();
            for (PhaseConfig.Item item : folder.items)
            {
                PhaseConfig.Track track = config.track(item.track);
                PhaseConfig.Preset preset = track == null ? null : track.preset(item.preset);
                if (preset == null || !seen.add(PhaseConfig.key(track.name) + PhaseConfig.key(preset.name)))
                    continue;
                if (contains(track.name, query) || contains(preset.name, query))
                    found.add(new Entry(track, preset));
            }
        }

        found.sort(Comparator.comparing((Entry e) -> normalize(e.track().name))
                .thenComparing(e -> e.preset() == null ? "" : normalize(e.preset().name)));
        return paginate(found, view.page(), PAGE_SIZE);
    }

    public static Page<PhaseConfig.Folder> folders(PhaseConfig config, int page, int pageSize)
    {
        return paginate(sortedFolders(config), page, pageSize);
    }

    /** A página de pastas em que {@code folderKey} aparece; 0 se não for uma pasta. */
    public static int pageOfFolder(PhaseConfig config, String folderKey, int pageSize)
    {
        int index = sortedFolders(config).indexOf(config.folderByKey(folderKey));
        return Math.max(0, index) / pageSize;
    }

    public static String cleanQuery(String raw)
    {
        String query = raw == null ? "" : raw.trim();
        if (query.length() <= MAX_QUERY)
            return query;
        int end = Character.isHighSurrogate(query.charAt(MAX_QUERY - 1)) ? MAX_QUERY - 1 : MAX_QUERY;
        return query.substring(0, end).trim();
    }

    private static List<PhaseConfig.Folder> sortedFolders(PhaseConfig config)
    {
        return config.folders.stream().filter(folder -> folder.name != null)
                .sorted(Comparator.comparing(folder -> normalize(folder.name))).toList();
    }

    /** O nome da faixa manda; se só um preset combinar, a linha aponta para ele. */
    private static Entry match(PhaseConfig.Track track, String query)
    {
        if (contains(track.name, query))
            return new Entry(track, track.presetAt(0));
        for (PhaseConfig.Preset preset : track.presets)
            if (contains(preset.name, query))
                return new Entry(track, preset);
        return null;
    }

    private static boolean contains(String text, String normalizedQuery)
    {
        return text != null && normalize(text).contains(normalizedQuery);
    }

    private static String normalize(String text)
    {
        return Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT).trim();
    }

    private static <T> Page<T> paginate(List<T> all, int page, int pageSize)
    {
        int pages = Math.max(1, (all.size() + pageSize - 1) / pageSize);
        int current = Math.max(0, Math.min(page, pages - 1));
        int from = current * pageSize;
        return new Page<>(List.copyOf(all.subList(from, Math.min(from + pageSize, all.size()))),
                current, pages, all.size());
    }
}
