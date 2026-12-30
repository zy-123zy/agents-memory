package com.example.agentmemory.service;

import com.example.agentmemory.mapper.MemoryContextMapper;
import com.example.agentmemory.mapper.MemoryContextMapper.Fact;
import com.example.agentmemory.mapper.MemoryContextMapper.Scope;
import com.example.agentmemory.mapper.MemoryMapper.Memory;
import com.example.agentmemory.mapper.TeamMapper.Binding;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class MemoryContextCatalog {
    public record ProjectSummary(String name, List<Memory> facts) {}
    public record Preference(Memory memory, long sourceSessions) {}
    public record Overview(List<ProjectSummary> projects, List<Preference> preferences) {}
    record ProjectFact(String project, Memory memory) {}
    record Selection(List<ProjectFact> projects, List<Memory> preferences, List<Memory> searchable) {}
    private record Span(int start, int end) {}

    private static final long STABLE_SESSION_COUNT = 2;

    private final MemoryContextMapper mapper;

    public MemoryContextCatalog(MemoryContextMapper mapper) {
        this.mapper = mapper;
    }

    public Overview overview(Binding access) {
        var groups = new LinkedHashMap<String, ProjectSummary>();
        var preferences = new ArrayList<Preference>();
        for (var fact : activeFacts(access)) {
            if (kind(fact, "project")) {
                Scope scope = fact.scope();
                groups.computeIfAbsent(scope.projectKey(), ignored -> new ProjectSummary(scope.projectName(), new ArrayList<>()))
                        .facts().add(fact.memory());
            } else if (stable(fact)) {
                preferences.add(new Preference(fact.memory(), fact.sourceSessions()));
            }
        }
        return new Overview(List.copyOf(groups.values()), List.copyOf(preferences));
    }

    Selection select(Binding access, String question) {
        var facts = activeFacts(access);
        String normalized = ProjectNames.key(question);
        Set<String> projects = matchingProjects(normalized, facts);
        boolean namedProject = !projects.isEmpty() || ProjectNames.explicitReference(normalized);
        var summaries = new ArrayList<ProjectFact>();
        var preferences = new ArrayList<Memory>();
        var searchable = new ArrayList<Memory>();
        for (var fact : facts) {
            if (kind(fact, "preference")) {
                if (stable(fact)) preferences.add(fact.memory());
                continue;
            }
            if (kind(fact, "project") && namedProject) {
                if (!projects.contains(fact.scope().projectKey())) continue;
                summaries.add(new ProjectFact(fact.scope().projectName(), fact.memory()));
            }
            searchable.add(fact.memory());
        }
        return new Selection(List.copyOf(summaries), List.copyOf(preferences), List.copyOf(searchable));
    }

    private List<Fact> activeFacts(Binding access) {
        return mapper.activeFacts(access).stream().map(fact -> {
            if (fact.scope() != null) return fact;
            String legacy = ProjectNames.legacyName(fact.memory().label());
            if (legacy == null) return fact;
            return new Fact(fact.memory(), new Scope("project", ProjectNames.key(legacy), legacy), fact.sourceSessions());
        }).toList();
    }

    private Set<String> matchingProjects(String question, List<Fact> facts) {
        var names = facts.stream().filter(fact -> kind(fact, "project")).map(fact -> fact.scope().projectKey())
                .distinct().sorted(Comparator.comparingInt(String::length).reversed()).toList();
        var found = new LinkedHashSet<String>();
        var accepted = new ArrayList<Span>();
        for (String name : names) {
            var matches = ProjectNames.mention(name).matcher(question);
            while (matches.find()) {
                var span = new Span(matches.start(), matches.end());
                if (accepted.stream().anyMatch(other -> span.start() < other.end() && other.start() < span.end())) continue;
                accepted.add(span);
                found.add(name);
            }
        }
        return found;
    }

    private static boolean kind(Fact fact, String kind) {
        return fact.scope() != null && kind.equals(fact.scope().kind());
    }

    private static boolean stable(Fact fact) {
        return kind(fact, "preference") && fact.sourceSessions() >= STABLE_SESSION_COUNT;
    }
}
