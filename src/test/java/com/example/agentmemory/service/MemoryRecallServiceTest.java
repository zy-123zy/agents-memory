package com.example.agentmemory.service;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MemoryRecallServiceTest {
    @Test
    void rankingFavorsOverlapAndCountsEachChannelOnce() {
        assertThat(MemoryRecallService.fuse(List.of("keyword", "shared", "keyword"),
                List.of("semantic", "shared", "tail")))
                .containsExactly("shared", "keyword", "semantic", "tail");
    }
}
