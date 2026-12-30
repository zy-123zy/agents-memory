package com.example.agentmemory.controller;

import com.example.agentmemory.mapper.MemoryMapper;
import com.example.agentmemory.service.MemoryContextCatalog;
import com.example.agentmemory.service.MemoryRecallService;
import com.example.agentmemory.service.SessionAccess;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class MemoryController {
    public record Version(MemoryMapper.Memory memory, List<MemoryMapper.Source> sources) {}

    private final MemoryMapper memories;
    private final MemoryContextCatalog catalog;
    private final SessionAccess sessions;
    private final MemoryRecallService recall;

    public MemoryController(MemoryMapper memories, MemoryContextCatalog catalog, SessionAccess sessions,
                            MemoryRecallService recall) {
        this.memories = memories;
        this.catalog = catalog;
        this.sessions = sessions;
        this.recall = recall;
    }

    @GetMapping("/memories")
    public List<MemoryMapper.Memory> list(@RequestParam(required = false) String sessionId) {
        return memories.listCurrent(sessions.forMemories(sessionId));
    }

    @GetMapping("/memories/search")
    public MemoryRecallService.Result search(@RequestParam(required = false) String sessionId,
                                             @RequestParam @NotBlank @Size(max = 5000) String q) {
        var candidates = list(sessionId).stream().filter(MemoryMapper.Memory::active).toList();
        return recall.recall(q, candidates);
    }

    @GetMapping("/memories/context")
    public MemoryContextCatalog.Overview context(@RequestParam(required = false) String sessionId) {
        return catalog.overview(sessions.forMemories(sessionId));
    }

    @GetMapping("/memories/{id}")
    @Transactional(readOnly = true)
    public List<Version> detail(@PathVariable long id, @RequestParam(required = false) String sessionId) {
        var access = sessions.forMemories(sessionId);
        var versions = memories.versions(access, id);
        if (versions.stream().noneMatch(version -> version.id() == id)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return versions.stream()
                .map(version -> new Version(version, memories.sources(access, version.id())))
                .toList();
    }

    @GetMapping("/memories/{id}/sources/{seq}")
    public MemoryMapper.Source source(@PathVariable long id, @PathVariable long seq,
                                      @RequestParam(required = false) String sessionId) {
        return memories.sources(sessions.forMemories(sessionId), id).stream()
                .filter(source -> source.messageSeq() == seq).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
}
