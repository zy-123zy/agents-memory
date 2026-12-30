package com.example.agentmemory.service;

import com.example.agentmemory.mapper.MemoryMapper;
import com.example.agentmemory.mapper.RecallMapper;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

@Service
public class MemoryRecallService {
    public record Match(int number, MemoryMapper.Memory memory, MemoryMapper.Source source) {}
    public record Result(String mode, List<Match> matches) {}
    private record Document(String key, int length, Map<String, Integer> terms) {}

    private static final int CANDIDATES = 12;
    private static final int MAX_MATCHES = 3;
    private static final Pattern WORDS = Pattern.compile("\\p{IsHan}+|[\\p{IsLatin}\\p{N}]+");

    private final RecallMapper catalog;
    private final MilvusMemoryVectors vectors;

    public MemoryRecallService(RecallMapper catalog, MilvusMemoryVectors vectors) {
        this.catalog = catalog;
        this.vectors = vectors;
    }

    public Result recall(String question) {
        var candidates = new LinkedHashMap<String, MemoryMapper.Memory>();
        for (var memory : catalog.activeMemories()) candidates.put(MilvusMemoryVectors.key(memory), memory);
        if (candidates.isEmpty()) return new Result("empty", List.of());

        var keywords = keywordRanks(question, candidates);
        var semantic = vectors.search(question, candidates.keySet(), CANDIDATES);
        var ordered = semantic == null ? keywords : fuse(keywords, semantic);
        var matches = new ArrayList<Match>();
        for (String key : ordered) {
            var candidate = candidates.get(key);
            if (candidate == null) continue;
            var source = catalog.latestActiveSource(candidate.id());
            if (source == null) continue;
            matches.add(new Match(matches.size() + 1, candidate, source));
            if (matches.size() == MAX_MATCHES) break;
        }
        return new Result(semantic == null ? "keyword" : "hybrid", List.copyOf(matches));
    }

    static List<String> keywordRanks(String question, Map<String, MemoryMapper.Memory> candidates) {
        Set<String> query = Set.copyOf(tokens(question));
        if (query.isEmpty() || candidates.isEmpty()) return List.of();
        var documents = new ArrayList<Document>();
        var documentsPerTerm = new HashMap<String, Integer>();
        for (var entry : candidates.entrySet()) {
            var memory = entry.getValue();
            var words = tokens(memory.label() + " " + memory.value());
            var counts = new HashMap<String, Integer>();
            for (String word : words) {
                if (query.contains(word)) counts.merge(word, 1, Integer::sum);
            }
            counts.keySet().forEach(term -> documentsPerTerm.merge(term, 1, Integer::sum));
            documents.add(new Document(entry.getKey(), words.size(), counts));
        }
        double averageLength = documents.stream().mapToInt(Document::length).average().orElse(1);
        if (averageLength == 0) return List.of();
        var scores = new HashMap<String, Double>();
        for (Document doc : documents) {
            double norm = 1.2 * (0.25 + 0.75 * doc.length() / averageLength);
            double score = 0;
            for (var term : doc.terms().entrySet()) {
                int matching = documentsPerTerm.get(term.getKey());
                double idf = Math.log1p((documents.size() - matching + 0.5) / (matching + 0.5));
                int frequency = term.getValue();
                score += idf * (frequency * 2.2) / (frequency + norm);
            }
            if (score > 0) scores.put(doc.key(), score);
        }
        return scores.keySet().stream()
                .sorted(Comparator.<String>comparingDouble(scores::get).reversed()
                        .thenComparing(Comparator.comparingLong((String key) -> candidates.get(key).id()).reversed()))
                .limit(CANDIDATES).toList();
    }

    private static List<String> tokens(String text) {
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        var words = WORDS.matcher(normalized);
        var output = new ArrayList<String>();
        while (words.find()) {
            String run = words.group();
            if (Character.UnicodeScript.of(run.codePointAt(0)) != Character.UnicodeScript.HAN) {
                if (run.length() > 1) output.add(run);
                continue;
            }
            int[] characters = run.codePoints().toArray();
            for (int i = 0; i + 1 < characters.length; i++) output.add(new String(characters, i, 2));
        }
        return output;
    }

    static List<String> fuse(List<String> keywords, List<String> semantic) {
        var scores = new LinkedHashMap<String, Double>();
        for (var ranking : List.of(keywords, semantic)) {
            int rank = 0;
            for (String key : new java.util.LinkedHashSet<>(ranking)) {
                scores.merge(key, 1.0 / (60 + ++rank), Double::sum);
            }
        }
        return scores.keySet().stream().sorted(Comparator.<String>comparingDouble(scores::get).reversed())
                .collect(Collectors.toList());
    }
}
