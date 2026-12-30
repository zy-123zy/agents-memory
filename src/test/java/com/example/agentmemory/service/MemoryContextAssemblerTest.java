package com.example.agentmemory.service;

import com.example.agentmemory.mapper.MemoryMapper;
import com.example.agentmemory.mapper.RecallMapper;
import com.example.agentmemory.mapper.TeamMapper.Binding;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class MemoryContextAssemblerTest {
    @Test
    void budgetFitsWholeFactsAndOnlyCitesFactsActuallyIncluded() {
        var catalog = mock(MemoryContextCatalog.class);
        var recall = mock(MemoryRecallService.class);
        var sources = mock(RecallMapper.class);
        var big = new MemoryMapper.Memory(1, "long", "过长规则", "中文🐱".repeat(100), 1, true, 1);
        var shortFact = new MemoryMapper.Memory(2, "short", "保留期", "7 天，格式为 \"天\"", 2, true, 2);
        var eligible = List.of(big, shortFact);
        var access = new Binding("session", "user", "team", "agent", "task");
        when(catalog.select(access, "Atlas")).thenReturn(new MemoryContextCatalog.Selection(
                List.of(new MemoryContextCatalog.ProjectFact("Atlas", big),
                        new MemoryContextCatalog.ProjectFact("Atlas", shortFact)), List.of(), eligible));
        when(recall.recall("Atlas", eligible)).thenReturn(new MemoryRecallService.Result("keyword", eligible));
        when(sources.latestActiveSource(access, 1)).thenReturn(11L);
        when(sources.latestActiveSource(access, 2)).thenReturn(22L);

        var assembler = new MemoryContextAssembler(catalog, recall, sources, new ObjectMapper(), 256);
        var result = assembler.assemble(access, "Atlas", true);

        assertThat(result.text().getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(256);
        assertThat(result.text()).contains("7 天").doesNotContain("过长规则");
        assertThat(result.citations()).containsExactly(new MemoryContextAssembler.Citation(1, 2, 22));
    }
}
