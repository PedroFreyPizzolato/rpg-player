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
package com.jagrosh.jmusicbot.audio;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * As fases de cada faixa, lidas de {@code phases.json} na pasta do bot.
 *
 * <p>O {@code source} (URL ou busca) é o que o lavaplayer resolve; sem ele, cai no {@code file},
 * um caminho local. Os dois convivem porque o arquivo nasceu do editor em Python que existia
 * antes, e faixas antigas ainda podem ter só {@code file}.
 *
 * <pre>
 * {
 *   "tracks": [
 *     {
 *       "name": "Watch the Crown Fall",
 *       "source": "https://www.youtube.com/watch?v=...",
 *       "presets": [
 *         {
 *           "name": "Padrão",
 *           "phases": [
 *             { "name": "Inicio",   "start": 0,     "end": 66.5 },
 *             { "name": "Pre drop", "start": 77.0,  "end": 118.0 }
 *           ]
 *         }
 *       ]
 *     }
 *   ]
 * }
 * </pre>
 *
 * <p>É relido a cada comando, então editar o arquivo não pede restart.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PhaseConfig
{
    public static final String FILE_NAME = "phases.json";

    /** Crossfade do loop para fases que não definem um próprio. */
    public static final int DEFAULT_FADE_MS = 2000;

    /** Nome do preset que recebe as fases de um arquivo no formato antigo. */
    public static final String LEGACY_PRESET_NAME = "Padrão";

    public List<Track> tracks = new ArrayList<>();

    /** Pastas de atalhos. Fora do arquivo enquanto ninguém cria uma. */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @JsonSetter(nulls = Nulls.AS_EMPTY)
    public List<Folder> folders = new ArrayList<>();

    /** true quando esta instância veio de um arquivo no formato antigo. */
    @JsonIgnore
    private transient boolean migrated;

    /**
     * Sincronizado com {@link #edit}: no Windows, um leitor com o arquivo aberto faz o
     * {@code Files.move} de quem está gravando falhar.
     */
    public static synchronized PhaseConfig load() throws IOException
    {
        Path path = resolveFile(FILE_NAME);
        if (!Files.exists(path))
            return new PhaseConfig();   // primeira faixa criada pelo bot cria o arquivo
        PhaseConfig config = new ObjectMapper().readValue(path.toFile(), PhaseConfig.class);
        config.migrateLegacyPhases();
        config.normalizeNames();
        return config;
    }

    /**
     * Garante que cada nome identifique uma coisa só. O painel e os atalhos acham tudo pelo nome,
     * e o arquivo pode ter sido editado à mão, ou por uma versão antiga que aceitava repetidos:
     * com dois "Boss", excluir um poderia apagar o outro. Repetido ganha número e vazio ganha
     * nome; nada é descartado além de entradas {@code null}, que não guardam nada.
     */
    private void normalizeNames()
    {
        tracks.removeIf(Objects::isNull);
        folders.removeIf(Objects::isNull);
        uniqueNames(tracks, track -> track.name, (track, name) -> track.name = name, "Sem nome");
        uniqueNames(folders, folder -> folder.name, (folder, name) -> folder.name = name, "Sem nome");
        for (Track track : tracks)
        {
            track.presets.removeIf(Objects::isNull);
            uniqueNames(track.presets, preset -> preset.name, (preset, name) -> preset.name = name,
                    LEGACY_PRESET_NAME);
        }
        for (Folder folder : folders)
        {
            folder.items.removeIf(Objects::isNull);
            for (Item item : folder.items)
            {
                item.track = item.track == null ? null : item.track.trim();
                item.preset = item.preset == null ? null : item.preset.trim();
            }
        }
    }

    /**
     * O primeiro com cada nome fica com ele. Os nomes já em uso são reservados antes: senão o
     * segundo "Boss" viraria "Boss 2" e tomaria os atalhos de quem já se chamava assim.
     */
    private static <T> void uniqueNames(List<T> items, Function<T, String> getter,
                                        BiConsumer<T, String> setter, String fallback)
    {
        Set<String> reserved = new HashSet<>();
        for (T item : items)
            if (getter.apply(item) != null)
                reserved.add(key(getter.apply(item)));

        Set<String> used = new HashSet<>();
        for (T item : items)
        {
            String current = getter.apply(item);
            boolean blank = current == null || current.isBlank();
            String base = blank ? fallback : current.trim();
            String name = base;
            boolean taken = blank ? reserved.contains(key(name)) : used.contains(key(name));
            for (int i = 2; taken; i++)
            {
                name = base + " " + i;
                taken = reserved.contains(key(name)) || used.contains(key(name));
            }
            used.add(key(name));
            reserved.add(key(name));
            setter.accept(item, name);
        }
    }

    /**
     * Move as fases soltas da faixa para um preset. Roda a cada leitura, mas só faz algo em
     * arquivo antigo — faixa que já tem só presets não é tocada.
     *
     * <p>Faixa com preset <i>e</i> fases soltas ao mesmo tempo não é lixo a descartar: é o que
     * sai de colar fases do {@code .bak} num arquivo já migrado, ou de editar o JSON à mão. As
     * fases viram mais um preset, porque anular o campo aqui apagaria trabalho do mestre e a
     * gravação seguinte selaria a perda.
     */
    private void migrateLegacyPhases()
    {
        for (Track track : tracks)
        {
            if (track.phases == null)
                continue;
            if (!track.phases.isEmpty())
            {
                Preset preset = new Preset();
                preset.name = unusedPresetName(track);
                preset.phases = track.phases;
                track.presets.add(preset);
                migrated = true;
            }
            track.phases = null;
        }
    }

    /** {@code Padrão}, {@code Padrão 2}, {@code Padrão 3}... o primeiro que a faixa não usa. */
    private static String unusedPresetName(Track track)
    {
        String name = LEGACY_PRESET_NAME;
        for (int i = 2; track.preset(name) != null; i++)
            name = LEGACY_PRESET_NAME + " " + i;
        return name;
    }

    /**
     * Grava o arquivo de volta, no mesmo formato em que foi lido.
     *
     * <p>Escreve num temporário e move por cima: o bot relê o arquivo a cada comando, e uma
     * leitura no meio de uma escrita pegaria JSON pela metade.
     */
    public synchronized void save() throws IOException
    {
        Path path = resolveFile(FILE_NAME);
        // este projeto já perdeu o phases.json uma vez; antes da primeira gravação no formato
        // novo, o arquivo antigo fica guardado para o caso de a migração estar errada
        if (migrated)
        {
            Path backup = resolveFile(FILE_NAME + ".bak");
            if (Files.exists(path) && !Files.exists(backup))
                Files.copy(path, backup);
            migrated = false;
        }
        Path temp = resolveFile(FILE_NAME + ".tmp");
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), this);
        Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Uma alteração no arquivo: devolve a mensagem de erro, ou null para gravar. */
    public interface Edit
    {
        String apply(PhaseConfig config);
    }

    /**
     * Lê, altera e grava sob uma trava só. Qualquer pessoa edita pelo painel, e cada edição
     * regrava o arquivo inteiro: sem a trava, duas ao mesmo tempo perderiam uma delas. Se
     * {@code edit} devolver erro, nada é gravado.
     */
    public static synchronized String edit(Edit edit)
    {
        try
        {
            PhaseConfig config = load();
            String error = edit.apply(config);
            if (error == null)
                config.save();
            return error;
        }
        catch (IOException e)
        {
            return "Não consegui gravar o `" + FILE_NAME + "`: " + e.getMessage();
        }
    }

    /**
     * Identifica música, preset ou pasta nos ids do painel. Sai do nome, e não da posição,
     * porque posições mudam quando alguém exclui algo com outro painel aberto; e é curta porque
     * o nome não caberia no limite de 100 caracteres do Discord.
     */
    public static String key(String name)
    {
        try
        {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(name.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 5);
        }
        catch (NoSuchAlgorithmException e)
        {
            throw new IllegalStateException(e);   // toda JVM traz SHA-256
        }
    }

    public Track trackByKey(String key)
    {
        for (Track track : tracks)
            if (track.name != null && key(track.name).equals(key))
                return track;
        return null;
    }

    public Track track(String name)
    {
        for (Track track : tracks)
            if (track.name != null && track.name.equalsIgnoreCase(name))
                return track;
        return null;
    }

    public Folder folderByKey(String key)
    {
        for (Folder folder : folders)
            if (folder.name != null && key(folder.name).equals(key))
                return folder;
        return null;
    }

    public Folder folder(String name)
    {
        for (Folder folder : folders)
            if (folder.name != null && folder.name.equalsIgnoreCase(name))
                return folder;
        return null;
    }

    /** As pastas com um atalho para esta música; {@code preset} null aceita qualquer preset. */
    public List<Folder> foldersWith(String track, String preset)
    {
        return folders.stream()
                .filter(folder -> folder.items.stream().anyMatch(item -> item.pointsTo(track, preset)))
                .toList();
    }

    /**
     * Resolve contra {@code user.dir} explicitamente, em vez de {@link Paths#get(String, String...)}
     * sozinho: esse lê o diretório padrão do processo, fixado uma vez na inicialização da JVM, e
     * ignora mudanças posteriores em {@code user.dir} — o que quebrava o isolamento dos testes
     * (achavam que trocavam a pasta, mas liam/escreviam no {@code phases.json} real do projeto).
     */
    private static Path resolveFile(String name)
    {
        return Paths.get(System.getProperty("user.dir"), name);
    }

    /** Acha a faixa pelo nome exato, ou cria uma nova já registrada no config. */
    public Track findOrCreate(String name, String source)
    {
        for (Track existing : tracks)
        {
            if (existing.name != null && existing.name.equalsIgnoreCase(name))
                return existing;
        }
        Track created = new Track();
        created.name = name;
        created.source = source;
        Preset preset = new Preset();
        preset.name = LEGACY_PRESET_NAME;
        created.presets.add(preset);   // faixa sem preset não teria onde guardar fase
        tracks.add(created);
        return created;
    }

    /**
     * Acha o que {@code !fase} deve tocar. Nessa ordem: nome de faixa exato (fase 0), nome de
     * fase exato em qualquer faixa (essa fase), nome de faixa que contenha o texto (fase 0),
     * nome de fase que contenha o texto (essa fase). Entre faixas diferentes com a mesma fase,
     * fica a primeira do arquivo.
     */
    public Match find(String query)
    {
        for (Track track : tracks)
            if (track.name != null && track.name.equalsIgnoreCase(query)
                    && track.firstSegmentation() != null)
                return new Match(track.firstSegmentation(), 0);

        Match exactPhase = findByPhaseName(query, true);
        if (exactPhase != null)
            return exactPhase;

        String lowered = query.toLowerCase();
        for (Track track : tracks)
            if (track.name != null && track.name.toLowerCase().contains(lowered)
                    && track.firstSegmentation() != null)
                return new Match(track.firstSegmentation(), 0);

        return findByPhaseName(query, false);
    }

    /**
     * Índice da faixa cujo {@code source}/{@code file} corresponde ao que o lavaplayer está
     * tocando agora, ou -1. Usa a URI (o mais confiável, quando bate exato) e, se não bater,
     * cai para o identifier do lavaplayer — no YouTube ele é só o ID do vídeo, então "o
     * source contém o identifier" cobre o caso comum de o {@code source} ser a URL completa.
     * Para arquivo local também aceita bater só pelo nome, caso um lado seja caminho relativo
     * e o outro absoluto.
     */
    public int indexMatchingPlayback(AudioTrack playing)
    {
        for (int i = 0; i < tracks.size(); i++)
            if (tracks.get(i).matches(playing))
                return i;
        return -1;
    }

    private static boolean matchesSource(String source, String uri, String identifier)
    {
        if (uri != null && normalizePath(source).equals(normalizePath(uri)))
            return true;
        if (identifier != null && !identifier.isBlank() && source.contains(identifier))
            return true;
        if (!source.contains("://") && uri != null && !uri.contains("://")
                && basename(source).equalsIgnoreCase(basename(uri)))
            return true;
        return false;
    }

    private static String normalizePath(String path)
    {
        return path.trim().replace('\\', '/').toLowerCase();
    }

    private static String basename(String path)
    {
        String normalized = normalizePath(path);
        int slash = normalized.lastIndexOf('/');
        return slash < 0 ? normalized : normalized.substring(slash + 1);
    }

    private Match findByPhaseName(String query, boolean exact)
    {
        String lowered = query.toLowerCase();
        for (Track track : tracks)
        {
            for (Preset preset : track.presets)
            {
                for (int i = 0; i < preset.phases.size(); i++)
                {
                    String name = preset.phases.get(i).name;
                    if (name == null)
                        continue;
                    boolean matches = exact ? name.equalsIgnoreCase(query)
                                            : name.toLowerCase().contains(lowered);
                    if (matches)
                        return new Match(new Segmentation(track, preset), i);
                }
            }
        }
        return null;
    }

    /** Uma segmentação e a fase, dentro dela, que {@link #find} decidiu tocar. */
    public static class Match
    {
        public final Segmentation segmentation;
        public final int phaseIndex;

        public Match(Segmentation segmentation, int phaseIndex)
        {
            this.segmentation = segmentation;
            this.phaseIndex = phaseIndex;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Track
    {
        public String name;
        public String source;
        public String file;
        /** Fontes extras que tocam a mesma música (ex: mesma faixa por YouTube e YouTube Music). */
        public List<String> aliases = new ArrayList<>();
        public List<Preset> presets = new ArrayList<>();

        /**
         * Formato antigo, quando a faixa tinha uma lista única de fases. É lido para migrar e
         * anulado em seguida; com NON_NULL, deixa de ser gravado.
         */
        public List<Phase> phases;

        public Preset preset(String presetName)
        {
            for (Preset preset : presets)
                if (preset.name != null && preset.name.equalsIgnoreCase(presetName))
                    return preset;
            return null;
        }

        public Preset presetByKey(String key)
        {
            for (Preset preset : presets)
                if (preset.name != null && key(preset.name).equals(key))
                    return preset;
            return null;
        }

        public Segmentation firstSegmentation()
        {
            return presets.isEmpty() ? null : new Segmentation(this, presets.get(0));
        }

        /**
         * O preset de {@code index}, caindo no primeiro quando o índice veio de um painel velho —
         * o painel é redesenhado a cada alteração, então isso só acontece com uma tela deixada
         * aberta enquanto outra apagava presets. Null só quando a faixa não tem preset nenhum;
         * quem chama trata esse caso, que é o da faixa migrada sem segmentação.
         */
        public Preset presetAt(int index)
        {
            if (presets.isEmpty())
                return null;
            return presets.get(index >= 0 && index < presets.size() ? index : 0);
        }

        /** O que mandar pro lavaplayer resolver. */
        public String identifier()
        {
            return source != null && !source.isEmpty() ? source : file;
        }

        /**
         * true se {@code playing} é esta faixa, pela fonte principal ou por alguma alternativa.
         * Fica aqui (e não só no {@link #indexMatchingPlayback}) para quem já tem a {@link Track}
         * em mãos poder conferir sem reler o arquivo — é o caso do modo fase, que guarda a faixa.
         */
        public boolean matches(AudioTrack playing)
        {
            if (playing == null)
                return false;
            String uri = playing.getInfo() != null ? playing.getInfo().uri : null;
            String identifier = playing.getIdentifier();

            String primary = identifier();
            if (primary != null && matchesSource(primary, uri, identifier))
                return true;
            for (String alias : aliases)
                if (alias != null && matchesSource(alias, uri, identifier))
                    return true;
            return false;
        }
    }

    /** Uma pasta da biblioteca. Guarda atalhos, nunca a música: apagá-la não apaga nada mais. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Folder
    {
        public String name;
        @JsonSetter(nulls = Nulls.AS_EMPTY)
        public List<Item> items = new ArrayList<>();
    }

    /** Atalho de pasta: a música e o preset com que ela deve começar, pelos nomes. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Item
    {
        public String track;
        public String preset;

        public Item()
        {
        }

        public Item(String track, String preset)
        {
            this.track = track;
            this.preset = preset;
        }

        public boolean pointsTo(String trackName, String presetName)
        {
            return track != null && track.equalsIgnoreCase(trackName)
                    && (presetName == null || preset != null && preset.equalsIgnoreCase(presetName));
        }
    }

    /** Uma segmentação nomeada da mesma música. Uma faixa pode ter várias. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Preset
    {
        public String name;
        public List<Phase> phases = new ArrayList<>();

        /** Cópia profunda: duplicar um preset não pode compartilhar as instâncias de fase. */
        public Preset copyAs(String newName)
        {
            Preset copy = new Preset();
            copy.name = newName;
            for (Phase phase : phases)
            {
                Phase clone = new Phase();
                clone.name = phase.name;
                clone.start = phase.start;
                clone.end = phase.end;
                clone.fade = phase.fade;
                copy.phases.add(clone);
            }
            return copy;
        }
    }

    /**
     * Faixa + preset já resolvidos. Existe só em memória: quem toca precisa da fonte (da faixa)
     * e das fases (do preset), e passar os dois soltos espalharia o par por seis assinaturas.
     */
    public static class Segmentation
    {
        public final Track track;
        public final Preset preset;

        public Segmentation(Track track, Preset preset)
        {
            this.track = track;
            this.preset = preset;
        }

        public List<Phase> phases()   { return preset.phases; }
        public String identifier()    { return track.identifier(); }
        public String trackName()     { return track.name; }
        public String presetName()    { return preset.name; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Phase
    {
        public String name;
        public double start;
        public double end;
        /**
         * Crossfade do loop desta fase, em segundos. Nulo (ausente do arquivo) segue o padrão —
         * é o que mantém as fases antigas, e as criadas por marcação, soando como sempre.
         */
        public Double fade;

        public long startMs()
        {
            return Math.round(start * 1000);
        }

        public long endMs()
        {
            return Math.round(end * 1000);
        }

        /** Crossfade em ms, ou {@code fallback} se esta fase não define um. */
        public int fadeMs(int fallback)
        {
            return fade == null ? fallback : (int) Math.max(0, Math.round(fade * 1000));
        }
    }
}
