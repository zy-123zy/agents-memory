package com.example.agentmemory.controller;

import com.example.agentmemory.mapper.MemoryMapper;
import com.example.agentmemory.service.MemoryContextCatalog;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class MemoryController {
    public record Version(MemoryMapper.Memory memory, List<MemoryMapper.Source> sources) {}

    private final MemoryMapper memories;
    private final MemoryContextCatalog catalog;

    public MemoryController(MemoryMapper memories, MemoryContextCatalog catalog) {
        this.memories = memories;
        this.catalog = catalog;
    }

    @GetMapping("/memories")
    public List<MemoryMapper.Memory> list() {
        return memories.listCurrent();
    }

    @GetMapping("/memories/context")
    public MemoryContextCatalog.Overview context() {
        return catalog.overview();
    }

    @GetMapping("/memories/{id}")
    @Transactional(readOnly = true)
    public List<Version> detail(@PathVariable long id) {
        var memory = memories.find(id);
        if (memory == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return memories.versions(memory.key()).stream()
                .map(version -> new Version(version, memories.sources(version.id())))
                .toList();
    }
}
