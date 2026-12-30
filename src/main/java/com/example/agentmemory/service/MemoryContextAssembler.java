package com.example.agentmemory.service;

import com.example.agentmemory.mapper.MemoryMapper.Memory;
import com.example.agentmemory.mapper.RecallMapper;
import com.example.agentmemory.mapper.TeamMapper.Binding;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class MemoryContextAssembler {
    public record Citation(int number, long memoryId, long sourceSeq) {}
    public record Context(String mode, String text, List<Citation> citations) {}
    private record Candidate(String layer, String project, Memory memory) {}

    private static final String PREFIX = "记忆资料（末尾消息是当前问题）：";
    private static final int PROJECT_LIMIT = 5;
    private static final int PREFERENCE_LIMIT = 2;

    private final MemoryContextCatalog catalog;
    private final MemoryRecallService recall;
    private final RecallMapper sources;
    private final ObjectMapper json;
    private final int maxBytes;

    public MemoryContextAssembler(MemoryContextCatalog catalog, MemoryRecallService recall,
                                  RecallMapper sources, ObjectMapper json,
                                  @Value("${memory.context.max-bytes}") int maxBytes) {
        if (maxBytes < 256 || maxBytes > 12_000) throw new IllegalArgumentException("Memory context budget is invalid");
        this.catalog = catalog;
        this.recall = recall;
        this.sources = sources;
        this.json = json;
        this.maxBytes = maxBytes;
    }

    public Context assemble(Binding access, String question, boolean enabled) {
        if (!enabled) return new Context("off", "", List.of());
        var selection = catalog.select(access, question);
        var related = recall.recall(question, selection.searchable());
        var ranks = new HashMap<Long, Integer>();
        for (int i = 0; i < related.matches().size(); i++) ranks.put(related.matches().get(i).id(), i);
        var project = selection.projects().stream()
                .sorted(Comparator.comparingInt(fact -> ranks.getOrDefault(fact.memory().id(), Integer.MAX_VALUE)))
                .limit(PROJECT_LIMIT).map(fact -> new Candidate("项目摘要", fact.project(), fact.memory())).toList();
        var facts = related.matches().stream().map(memory -> new Candidate("相关事实", null, memory)).toList();
        var candidates = new ArrayList<Candidate>();
        int coreProjectFacts = Math.min(2, project.size());
        candidates.addAll(project.subList(0, coreProjectFacts));
        if (project.isEmpty()) candidates.addAll(facts);
        selection.preferences().stream().limit(PREFERENCE_LIMIT)
                .map(memory -> new Candidate("长期偏好", null, memory)).forEach(candidates::add);
        candidates.addAll(project.subList(coreProjectFacts, project.size()));
        if (!project.isEmpty()) candidates.addAll(facts);
        return pack(access, related.mode(), candidates);
    }

    private Context pack(Binding access, String mode, List<Candidate> candidates) {
        var included = new HashSet<Long>();
        var entries = new ArrayList<Map<String, Object>>();
        var citations = new ArrayList<Citation>();
        String text = "";
        for (var candidate : candidates) {
            var memory = candidate.memory();
            if (included.contains(memory.id())) continue;
            var source = sources.latestActiveSource(access, memory.id());
            if (source == null) continue;
            int number = citations.size() + 1;
            var entry = new LinkedHashMap<String, Object>();
            entry.put("编号", number);
            entry.put("层级", candidate.layer());
            if (candidate.project() != null) entry.put("项目", candidate.project());
            entry.put("事项", memory.label());
            entry.put("结论", memory.value());
            entries.add(entry);
            String proposed = encode(entries);
            if (proposed.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
                entries.remove(entries.size() - 1);
                continue;
            }
            text = proposed;
            included.add(memory.id());
            citations.add(new Citation(number, memory.id(), source));
        }
        String effectiveMode = "empty".equals(mode) && !citations.isEmpty() ? "context" : mode;
        return new Context(effectiveMode, text, List.copyOf(citations));
    }

    private String encode(List<Map<String, Object>> entries) {
        try {
            return PREFIX + json.writeValueAsString(entries);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Could not encode recalled memories", error);
        }
    }
}
