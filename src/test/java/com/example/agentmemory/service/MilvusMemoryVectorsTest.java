package com.example.agentmemory.service;

import com.example.agentmemory.mapper.RecallMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class MilvusMemoryVectorsTest {
    @Test
    void eachBatchIsFilteredBeforeRankingAndScoresAreMergedAcrossBatches() throws IOException {
        var json = new ObjectMapper();
        var filters = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                var body = json.readTree(exchange.getRequestBody());
                byte[] response;
                if (exchange.getRequestURI().getPath().equals("/api/embed")) {
                    response = "{\"embeddings\":[[1]]}".getBytes(StandardCharsets.UTF_8);
                } else {
                    filters.add(body.path("filter").asText());
                    var hits = List.of(Map.of("id", "1_1", "distance", 0.6),
                            Map.of("id", "501_1", "distance", 0.9), Map.of("id", "999_1", "distance", 1));
                    response = json.writeValueAsBytes(Map.of("code", 0, "data", hits));
                }
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            var settings = new MilvusMemoryVectors.Settings(true, "test", url, "", "default", url, "mock", 1, 0.5);
            var vectors = new MilvusMemoryVectors(settings, mock(RecallMapper.class));
            var ids = new LinkedHashSet<String>();
            for (int i = 1; i <= 501; i++) ids.add(i + "_1");
            assertThat(vectors.search("Atlas", ids, 2)).containsExactly("501_1", "1_1");
            assertThat(filters).hasSize(2);
            assertThat(filters.get(0)).startsWith("id in [\"1_1\"").endsWith("\"500_1\"]").doesNotContain("\"501_1\"");
            assertThat(filters.get(1)).isEqualTo("id in [\"501_1\"]");
        } finally {
            server.stop(0);
        }
    }
}
