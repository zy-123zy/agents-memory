package com.example.agentmemory.service;

import com.example.agentmemory.mapper.MemoryMapper;
import com.example.agentmemory.mapper.RecallMapper;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class MilvusMemoryVectors {
    @ConfigurationProperties("memory.vector")
    public record Settings(boolean enabled, String collection, String milvusUrl, String milvusToken,
                           String milvusDatabase, String ollamaUrl, String model, int dimension, double minScore) {
        public Settings {
            if (collection == null || !collection.matches("[a-zA-Z_][a-zA-Z0-9_]{0,127}")) {
                throw new IllegalArgumentException("Milvus collection name is invalid");
            }
            if (dimension < 1 || dimension > 32_768 || !Double.isFinite(minScore) || minScore < -1 || minScore > 1) {
                throw new IllegalArgumentException("Milvus vector dimension or score is invalid");
            }
        }
    }

    private static final Logger log = LoggerFactory.getLogger(MilvusMemoryVectors.class);
    private static final int INDEX_BATCH = 8;
    private static final int DELETE_BATCH = 64;
    private static final int SEARCH_BATCH = 500;

    private final Settings settings;
    private final RecallMapper catalog;
    private final RestClient queryEmbedding;
    private final RestClient indexEmbedding;
    private final RestClient queryMilvus;
    private final RestClient indexMilvus;
    private volatile long retrySearchAt;
    private boolean indexUnavailable;

    public MilvusMemoryVectors(Settings settings, RecallMapper catalog) {
        this.settings = settings;
        this.catalog = catalog;
        queryEmbedding = client(settings.ollamaUrl(), "", Duration.ofSeconds(4));
        indexEmbedding = client(settings.ollamaUrl(), "", Duration.ofSeconds(60));
        queryMilvus = client(settings.milvusUrl(), settings.milvusToken(), Duration.ofSeconds(3));
        indexMilvus = client(settings.milvusUrl(), settings.milvusToken(), Duration.ofSeconds(15));
    }

    private static RestClient client(String url, String token, Duration readTimeout) {
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(1));
        requestFactory.setReadTimeout(readTimeout);
        return RestClient.builder().baseUrl(url).requestFactory(requestFactory)
                .defaultHeaders(headers -> {
                    if (token != null && !token.isBlank()) headers.setBearerAuth(token);
                }).build();
    }

    public static String key(MemoryMapper.Memory memory) {
        return memory.id() + "_" + memory.createdAt();
    }

    // A null result means the vector service was unavailable and keywords must be used on their own.
    public List<String> search(String query, Set<String> activeKeys, int limit) {
        if (activeKeys.isEmpty()) return List.of();
        if (!settings.enabled() || System.currentTimeMillis() < retrySearchAt) return null;
        try {
            var vector = embed(queryEmbedding, List.of(query)).get(0);
            var params = new HashMap<String, Object>();
            params.put("data", List.of(vector));
            params.put("annsField", "vector");
            params.put("limit", limit);
            params.put("outputFields", List.of("id"));
            params.put("consistencyLevel", "Strong");
            params.put("searchParams", Map.of("metricType", "COSINE"));
            // 每批都带授权过滤，按同一余弦分数合并各批的前 limit 条。
            var allowed = List.copyOf(activeKeys);
            var scores = new HashMap<String, Double>();
            for (int start = 0; start < allowed.size(); start += SEARCH_BATCH) {
                var batch = allowed.subList(start, Math.min(start + SEARCH_BATCH, allowed.size()));
                params.put("filter", filter(batch));
                JsonNode hits = milvus(queryMilvus, "/entities/search", params);
                if (!hits.isArray()) throw new RestClientException("Missing Milvus search results");
                for (JsonNode hit : hits) {
                    String key = hit.path("id").asText();
                    JsonNode score = hit.path("distance");
                    if (score.isNumber() && score.asDouble() >= settings.minScore() && batch.contains(key)) {
                        scores.merge(key, score.asDouble(), Math::max);
                    }
                }
            }
            return scores.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed()
                    .thenComparing(Map.Entry::getKey)).limit(limit).map(Map.Entry::getKey).toList();
        } catch (RestClientException unavailable) {
            retrySearchAt = System.currentTimeMillis() + 4_000;
            return null;
        }
    }

    @Scheduled(fixedDelayString = "${memory.vector.poll-ms:5000}")
    void poll() {
        if (!settings.enabled()) return;
        try {
            synchronize();
            indexUnavailable = false;
        } catch (RuntimeException unavailable) {
            if (!indexUnavailable) {
                log.warn("Memory vector indexing is temporarily unavailable ({})",
                        unavailable.getClass().getSimpleName());
            }
            indexUnavailable = true;
        }
    }

    void synchronize() {
        String collection = settings.collection();
        var active = catalog.activeMemories();
        var entries = catalog.vectorEntries(collection);
        if (active.isEmpty() && entries.isEmpty()) return;
        if (!milvus(indexMilvus, "/collections/has", Map.of()).path("has").asBoolean()) {
            catalog.markPending(collection);
            createCollection();
            entries = catalog.vectorEntries(collection);
        }
        var activeKeys = active.stream().map(MilvusMemoryVectors::key).collect(Collectors.toSet());
        var obsolete = entries.stream().map(RecallMapper.VectorEntry::vectorKey)
                .filter(key -> !activeKeys.contains(key)).limit(DELETE_BATCH).toList();
        if (!obsolete.isEmpty()) {
            milvus(indexMilvus, "/entities/delete", Map.of("filter", filter(obsolete)));
            catalog.forgetVectors(collection, obsolete);
        }
        var indexed = entries.stream().filter(RecallMapper.VectorEntry::ready)
                .map(RecallMapper.VectorEntry::vectorKey).collect(Collectors.toSet());
        var pending = active.stream().filter(memory -> !indexed.contains(key(memory))).limit(INDEX_BATCH).toList();
        if (pending.isEmpty()) return;
        // Record the keys before writing to Milvus so a restart can clean up retired or deleted entries.
        for (var memory : pending) catalog.addVector(collection, key(memory));
        var vectors = embed(indexEmbedding, pending.stream().map(memory -> memory.label() + "：" + memory.value()).toList());
        var rows = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < pending.size(); i++) {
            rows.add(Map.of("id", key(pending.get(i)), "vector", vectors.get(i)));
        }
        JsonNode result = milvus(indexMilvus, "/entities/upsert", Map.of("data", rows));
        if (result.path("upsertCount").asInt(-1) != rows.size()) {
            throw new RestClientException("Milvus did not confirm the full vector batch");
        }
        catalog.markReady(collection, pending.stream().map(MilvusMemoryVectors::key).toList());
    }

    private void createCollection() {
        var schema = Map.of("autoID", false, "enableDynamicField", false, "fields", List.of(
                Map.of("fieldName", "id", "dataType", "VarChar", "isPrimary", true,
                        "elementTypeParams", Map.of("max_length", "64")),
                Map.of("fieldName", "vector", "dataType", "FloatVector",
                        "elementTypeParams", Map.of("dim", Integer.toString(settings.dimension())))));
        var index = Map.of("fieldName", "vector", "indexName", "vector_cosine",
                "metricType", "COSINE", "indexType", "AUTOINDEX");
        milvus(indexMilvus, "/collections/create", Map.of("schema", schema, "indexParams", List.of(index)));
    }

    private List<float[]> embed(RestClient client, List<String> input) {
        JsonNode response = request(client, "/api/embed", Map.of("model", settings.model(), "input", input));
        JsonNode embeddings = response.path("embeddings");
        if (!embeddings.isArray() || embeddings.size() != input.size()) {
            throw new RestClientException("Invalid Ollama embedding response");
        }
        var result = new ArrayList<float[]>(embeddings.size());
        for (JsonNode embedding : embeddings) {
            if (!embedding.isArray() || embedding.size() != settings.dimension()) {
                throw new RestClientException("Unexpected embedding dimension");
            }
            var vector = new float[embedding.size()];
            for (int i = 0; i < vector.length; i++) {
                JsonNode value = embedding.get(i);
                vector[i] = (float) value.asDouble();
                if (!value.isNumber() || !Float.isFinite(vector[i])) throw new RestClientException("Invalid embedding");
            }
            result.add(vector);
        }
        return result;
    }

    private JsonNode milvus(RestClient client, String path, Map<String, ?> fields) {
        var body = new HashMap<String, Object>(fields);
        body.put("dbName", settings.milvusDatabase());
        body.put("collectionName", settings.collection());
        JsonNode response = request(client, "/v2/vectordb" + path, body);
        if (response.path("code").asInt(-1) != 0) throw new RestClientException("Milvus rejected " + path);
        return response.path("data");
    }

    private JsonNode request(RestClient client, String path, Map<String, ?> body) {
        JsonNode response = client.post().uri(path).contentType(MediaType.APPLICATION_JSON)
                .body(body).retrieve().body(JsonNode.class);
        if (response == null) throw new RestClientException("Empty response from vector service");
        return response;
    }

    private static String filter(Iterable<String> keys) {
        var quoted = new ArrayList<String>();
        for (String key : keys) {
            if (!key.matches("[0-9]+_[0-9]+")) throw new IllegalStateException("Invalid vector key");
            quoted.add("\"" + key + "\"");
        }
        return "id in [" + String.join(",", quoted) + "]";
    }
}
