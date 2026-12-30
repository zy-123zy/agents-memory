package com.example.agentmemory;

import com.example.agentmemory.mapper.MemoryMapper;
import com.example.agentmemory.mapper.TeamMapper.Binding;
import com.example.agentmemory.service.MemoryExtractionService;
import com.example.agentmemory.service.MilvusMemoryVectors;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import reactor.core.publisher.Flux;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {"memory.worker.enabled=false", "memory.user-keys="})
@ActiveProfiles("sqlite")
@AutoConfigureMockMvc
@DirtiesContext
class ChatApiTest {
    @TempDir static Path directory;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> "jdbc:sqlite:" + directory.resolve("test.db") + "?foreign_keys=on&busy_timeout=5000");
    }

    @Autowired MockMvc api;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate database;
    @Autowired MemoryMapper memories;
    @Autowired MemoryExtractionService extraction;
    @MockitoBean ChatModel model;
    @MockitoBean MilvusMemoryVectors vectors;

    @BeforeEach
    void clearExtractionQueue() {
        database.update("DELETE FROM memory_jobs");
        database.update("DELETE FROM memories");
    }

    private String create(String title) throws Exception {
        var response = api.perform(post("/sessions").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("title", title))))
                .andExpect(status().isCreated()).andReturn().getResponse();
        return "/sessions/" + json.readTree(response.getContentAsByteArray()).get("id").asText();
    }

    private ResultActions send(String session, String id, String role, String text) throws Exception {
        return api.perform(post(session + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("id", id, "role", role, "content", text))));
    }

    private ResultActions chat(String session, String id, String text) throws Exception {
        return api.perform(post(session + "/chat").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("id", id, "content", text))));
    }

    @Test
    void chatUsesOnlyCurrentSessionAndReplaysSavedTurn() throws Exception {
        String session = create("项目");
        send(create("其他会话"), "u1", "user", "不应读取");
        send(session, "u1", "user", "报告保留 30 天");
        send(session, "a1", "assistant", "收到");
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            assertThat(prompt.getInstructions()).extracting(message -> message.getText())
                    .endsWith("报告保留 30 天", "收到", "报告保留多久？")
                    .doesNotContain("不应读取");
            return new ChatResponse(List.of(new Generation(new AssistantMessage("30 天"))));
        });
        String id = UUID.randomUUID().toString();
        chat(session, id, "报告保留多久？").andExpect(status().isOk())
                .andExpect(jsonPath("$.assistant.content").value("30 天"));
        chat(session, id, "报告保留多久？").andExpect(status().isOk());
        chat(session, id, "另外一个问题").andExpect(status().isConflict());
        verify(model, times(1)).call(any(Prompt.class));
        api.perform(get(session + "/messages")).andExpect(jsonPath("$.messages.length()").value(4));
    }

    @Test
    void failedGenerationCanBeRetriedWithoutPartialWrites() throws Exception {
        String session = create("重试");
        String id = UUID.randomUUID().toString();
        when(model.call(any(Prompt.class))).thenThrow(new IllegalStateException("offline"))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("你好")))));
        chat(session, id, "你好").andExpect(status().isBadGateway());
        api.perform(get(session + "/messages")).andExpect(jsonPath("$.messages").isEmpty());
        chat(session, id, "你好").andExpect(status().isOk());
        api.perform(get(session + "/messages")).andExpect(jsonPath("$.messages.length()").value(2));
    }

    @Test
    void conflictingReplyRollsBackTheUserMessage() throws Exception {
        String session = create("事务回滚");
        String id = UUID.randomUUID().toString();
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            send(session, "reply:" + id, "assistant", "已有回复").andExpect(status().isCreated());
            return new ChatResponse(List.of(new Generation(new AssistantMessage("新回复"))));
        });

        chat(session, id, "你好").andExpect(status().isConflict());
        api.perform(get(session + "/messages"))
                .andExpect(jsonPath("$.messages.length()").value(1))
                .andExpect(jsonPath("$.messages[0].id").value("reply:" + id));
        assertThat(database.queryForObject("SELECT count(*) FROM memory_jobs", Integer.class)).isZero();
    }

    @Test
    void streamSendsDeltasAndReplaysOnlyTheCommittedTurn() throws Exception {
        String session = create("流式回复");
        String id = UUID.randomUUID().toString();
        var first = new ChatResponse(List.of(new Generation(new AssistantMessage("你好"))));
        var last = new ChatResponse(List.of(new Generation(new AssistantMessage("\n世界"))));
        when(model.stream(any(Prompt.class)))
                .thenReturn(Flux.concat(Flux.just(first), Flux.error(new IllegalStateException("offline"))))
                .thenReturn(Flux.just(first, last));

        var failed = streamChat(session, id);
        assertThat(failed).extracting(event -> event.path("type").asText()).containsExactly("delta", "error");
        api.perform(get(session + "/messages")).andExpect(jsonPath("$.messages").isEmpty());

        var events = streamChat(session, id);
        assertThat(events).extracting(event -> event.path("type").asText()).containsExactly("delta", "delta", "done");
        assertThat(events.get(0).path("text").asText()).isEqualTo("你好");
        assertThat(events.get(1).path("text").asText()).isEqualTo("\n世界");
        assertThat(events.get(2).at("/turn/assistant/content").asText()).isEqualTo("你好\n世界");
        assertThat(streamChat(session, id)).containsExactly(events.get(2));
        verify(model, times(2)).stream(any(Prompt.class));
        api.perform(get(session + "/messages")).andExpect(jsonPath("$.messages.length()").value(2));
        assertThat(database.queryForObject("SELECT count(*) FROM memory_jobs", Integer.class)).isEqualTo(1);
    }

    private List<JsonNode> streamChat(String session, String id) throws Exception {
        var request = api.perform(post(session + "/chat/stream").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("id", id, "content", "你好"))))
                .andExpect(request().asyncStarted()).andReturn();
        String body = api.perform(asyncDispatch(request)).andExpect(status().isOk())
                .andExpect(content().contentType("application/x-ndjson"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var events = new ArrayList<JsonNode>();
        for (String line : body.lines().toList()) events.add(json.readTree(line));
        return events;
    }

    @Test
    void retriesAreScopedToOneConversation() throws Exception {
        String a = create("会话 A");
        String b = create("会话 B");
        send(a, "u1", "user", "保留 30 天").andExpect(status().isCreated());
        send(a, "a1", "assistant", "已记录").andExpect(status().isCreated());
        send(a, "u1", "user", "保留 30 天").andExpect(status().isOk());
        send(a, "u1", "user", "保留 14 天").andExpect(status().isConflict());
        send(a, "u1", "assistant", "保留 30 天").andExpect(status().isConflict());
        send(b, "u1", "user", "另一条消息").andExpect(status().isCreated());
        api.perform(get(a + "/messages")).andExpect(jsonPath("$.messages.length()").value(2))
                .andExpect(jsonPath("$.messages[0].content").value("保留 30 天"))
                .andExpect(jsonPath("$.messages[1].role").value("assistant"));
        api.perform(get(b + "/messages")).andExpect(jsonPath("$.messages.length()").value(1))
                .andExpect(jsonPath("$.messages[0].content").value("另一条消息"));
    }

    @Test
    void deletingASessionRemovesItsMessagesAndCanBeRetried() throws Exception {
        String removed = create("待删除");
        String kept = create("保留");
        send(removed, "m1", "user", "第一条").andExpect(status().isCreated());
        send(removed, "m2", "assistant", "第二条").andExpect(status().isCreated());
        send(kept, "m1", "user", "保留消息").andExpect(status().isCreated());

        api.perform(delete(removed)).andExpect(status().isNoContent());
        api.perform(delete(removed)).andExpect(status().isNoContent());
        api.perform(get(removed + "/messages")).andExpect(status().isNotFound());
        api.perform(get(kept + "/messages")).andExpect(jsonPath("$.messages[0].content").value("保留消息"));
        String id = removed.substring(removed.lastIndexOf('/') + 1);
        api.perform(get("/sessions")).andExpect(jsonPath("$[?(@.id == '" + id + "')]").isEmpty());
        assertThat(database.queryForObject("SELECT count(*) FROM messages WHERE session_id = ?", Integer.class, id))
                .isZero();
    }

    @Test
    void extractionKeepsEvidenceDeduplicatesAndVersionsCorrections() throws Exception {
        String session = create("Atlas");
        String initial = "Atlas 的回归报告保留 30 天";
        String duplicate = "Atlas 回归报告的保留期是 30 天";
        String correction = "更正一下，Atlas 回归报告改为保留 14 天";
        enqueue(session, "initial", initial);
        enqueue(session, "duplicate", duplicate);
        enqueue(session, "correction", correction);
        enqueue(session, "greeting", "你好");
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            JsonNode input = json.readTree(prompt.getInstructions().get(1).getText());
            long seq = input.get("messageSeq").asLong();
            String original = input.get("original").asText();
            return switch (original) {
                case "你好" -> extractionResult(seq, List.of());
                case "Atlas 的回归报告保留 30 天" -> extractionResult(seq, List.of(fact("Atlas 回归报告保留期", "30 天")));
                case "Atlas 回归报告的保留期是 30 天" -> {
                    assertThat(input.path("knownKeys").get(0).asText()).isEqualTo("Atlas 回归报告保留期");
                    yield extractionResult(seq, List.of(fact("ATLAS回归报告保留期", "30天")));
                }
                default -> extractionResult(seq, List.of(fact("Atlas 回归报告保留期", "14 天")));
            };
        });
        for (int turn = 0; turn < 4; turn++) extraction.processNext();

        var list = api.perform(get("/memories")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].value").value("14 天"))
                .andExpect(jsonPath("$[0].active").value(true)).andReturn().getResponse();
        long id = json.readTree(list.getContentAsByteArray()).get(0).path("id").asLong();
        api.perform(get("/memories/" + id)).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].sources[0].content").value(correction))
                .andExpect(jsonPath("$[1].memory.value").value("30 天"))
                .andExpect(jsonPath("$[1].memory.active").value(false))
                .andExpect(jsonPath("$[1].sources.length()").value(2))
                .andExpect(jsonPath("$[1].sources[0].content").value(initial))
                .andExpect(jsonPath("$[1].sources[1].content").value(duplicate));
        api.perform(delete(session)).andExpect(status().isNoContent());
        api.perform(get("/memories")).andExpect(jsonPath("$").isEmpty());
        assertThat(database.queryForObject("SELECT count(*) FROM memory_sources", Integer.class)).isZero();
        assertThat(database.queryForObject("SELECT count(*) FROM memory_jobs", Integer.class)).isZero();
    }

    @Test
    void invalidExtractionRetriesWithoutWritingPartialFacts() throws Exception {
        String session = create("模型错误重试");
        long seq = enqueue(session, "first", "报告保留 30 天");
        when(model.call(any(Prompt.class)))
                .thenReturn(response("invalid JSON"))
                .thenReturn(extractionResult(seq, List.of(fact("报告保留期", "30 天"), fact("坏数据", ""))))
                .thenReturn(extractionResult(seq, List.of(fact("报告保留期", "30 天"))));

        extraction.processNext();
        assertPendingWithoutFacts(session, seq);
        makeAvailable(seq);
        extraction.processNext();
        assertPendingWithoutFacts(session, seq);
        makeAvailable(seq);
        extraction.processNext();
        extraction.processNext();
        api.perform(get("/memories")).andExpect(jsonPath("$.length()").value(1));
        assertThat(jobState(seq)).isEqualTo("done");
        assertThat(database.queryForObject("SELECT count(*) FROM memory_sources", Integer.class)).isEqualTo(1);
        verify(model, times(3)).call(any(Prompt.class));
    }

    @Test
    void expiredClaimIsRecoveredOnceAndOldWorkerCannotComplete() throws Exception {
        long seq = enqueue(create("后台重启"), "first", "报告保留 30 天");
        long now = System.currentTimeMillis();
        assertThat(memories.claim(seq, now, now + 120_000, "interrupted", 0)).isEqualTo(1);
        when(model.call(any(Prompt.class)))
                .thenAnswer(invocation -> {
                    assertThat(memories.complete(seq, "interrupted", System.currentTimeMillis())).isZero();
                    return extractionResult(seq, List.of(fact("报告保留期", "30 天")));
                });

        extraction.processNext();
        verifyNoInteractions(model);
        makeAvailable(seq);
        extraction.processNext();
        extraction.processNext();

        assertThat(jobState(seq)).isEqualTo("done");
        assertThat(memories.complete(seq, "interrupted", System.currentTimeMillis())).isZero();
        assertThat(database.queryForObject("SELECT count(*) FROM memories", Integer.class)).isEqualTo(1);
        assertThat(database.queryForObject("SELECT count(*) FROM memory_sources", Integer.class)).isEqualTo(1);
        verify(model).call(any(Prompt.class));
    }

    @Test
    void independentTurnsCompareRecallOffAndSemanticRecallWithSavedCitations() throws Exception {
        String source = create("窗口 A");
        String target = create("窗口 B");
        String original = "Atlas 的回归报告保留 14 天";
        seedFact(source, original);
        String question = "这次验证的产物何时清理？";
        String key = MilvusMemoryVectors.key(memories.listCurrent(Binding.standalone()).get(0));
        when(vectors.search(eq(question), eq(java.util.Set.of(key)), anyInt())).thenReturn(List.of(key));
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            var context = prompt.getInstructions().stream().map(message -> message.getText()).toList();
            assertThat(context).doesNotContain("我不知道。");
            if (context.size() == 2) return response("我不知道。");
            assertThat(context).hasSize(3);
            assertThat(context.get(1)).contains("Atlas 回归报告保留期", "14 天").doesNotContain(original, "30 天");
            assertThat(context.get(2)).isEqualTo(question);
            return response("14 天 [1]。");
        });

        recallChat(target, UUID.randomUUID().toString(), question, false)
                .andExpect(jsonPath("$.assistant.content").value("我不知道。"))
                .andExpect(jsonPath("$.recall.mode").value("off"))
                .andExpect(jsonPath("$.recall.sources").isEmpty());
        verifyNoInteractions(vectors);

        String id = UUID.randomUUID().toString();
        var answer = recallChat(target, id, question, true)
                .andExpect(jsonPath("$.assistant.content").value("14 天 [1]。"))
                .andExpect(jsonPath("$.recall.mode").value("hybrid"))
                .andExpect(jsonPath("$.recall.sources[0].sessionTitle").value("窗口 A"))
                .andExpect(jsonPath("$.recall.sources[0].content").value(original))
                .andReturn().getResponse();
        long seq = json.readTree(answer.getContentAsByteArray()).at("/assistant/seq").asLong();
        api.perform(get(target + "/messages"))
                .andExpect(jsonPath("$.recallByMessage['" + seq + "'].sources[0].content").value(original));
        recallChat(target, id, question, true)
                .andExpect(jsonPath("$.recall.sources[0].content").value(original));
        verify(vectors).search(eq(question), eq(java.util.Set.of(key)), anyInt());
        verify(model, times(2)).call(any(Prompt.class));
    }

    @Test
    void keywordFallbackUsesCurrentFactAndRemovingItsSourceHidesTheCitation() throws Exception {
        String source = create("来源窗口");
        String target = create("提问窗口");
        String original = "Atlas 的回归报告保留 14 天";
        long first = enqueue(source, "old", "Atlas 回归报告保留 30 天");
        long second = enqueue(source, "updated", original);
        when(model.call(any(Prompt.class)))
                .thenReturn(extractionResult(first, List.of(fact("Atlas 回归报告保留期", "30 天"))))
                .thenReturn(extractionResult(second, List.of(fact("Atlas 回归报告保留期", "14 天"))));
        extraction.processNext();
        extraction.processNext();
        reset(model);
        String question = "Atlas回归报告多久能删？";
        when(vectors.search(eq(question), anySet(), anyInt())).thenReturn(null);
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            assertThat(prompt.getInstructions().get(1).getText()).contains("14 天").doesNotContain("30 天");
            return response("14 天 [1]。");
        });
        var answer = recallChat(target, UUID.randomUUID().toString(), question, true)
                .andExpect(jsonPath("$.recall.mode").value("keyword"))
                .andExpect(jsonPath("$.recall.sources[0].content").value(original))
                .andReturn().getResponse();
        long seq = json.readTree(answer.getContentAsByteArray()).at("/assistant/seq").asLong();
        api.perform(delete(source)).andExpect(status().isNoContent());
        api.perform(get(target + "/messages"))
                .andExpect(jsonPath("$.recallByMessage['" + seq + "'].sources").isEmpty());
    }

    @Test
    void projectSummaryUsesCurrentVersionsAndStaysWithinTheNamedProject() throws Exception {
        String atlas = create("Atlas 原话");
        String orion = create("Orion 原话");
        String retentionKey = "Atlas 回归报告保留期";
        String reviewKey = "Atlas 发布审批";
        String first = "Atlas 回归报告保留 14 天";
        String review = "Atlas 发布前要 Reviewer 确认";
        String correction = "更正一下，Atlas 回归报告改为保留 7 天";
        String orionRule = "Orion 发布前由维护者确认";
        extractFact(atlas, first, fact(retentionKey, "14 天"));
        extractFact(atlas, review, Map.of("key", reviewKey, "value", "Reviewer 确认",
                "kind", "project", "project", "Atlas"));
        extractFact(orion, orionRule, Map.of("key", "Orion 发布审批", "value", "维护者确认",
                "kind", "project", "project", "Orion"));
        api.perform(get("/memories/context"))
                .andExpect(jsonPath("$.projects[?(@.name == 'Atlas')].facts[*].value",
                        org.hamcrest.Matchers.containsInAnyOrder("14 天", "Reviewer 确认")));

        String question = "接手 Atlas 发布前，我要知道什么？";
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            assertThat(prompt.getInstructions().get(1).getText())
                    .contains("项目摘要", "14 天", "Reviewer 确认").doesNotContain("Orion", "维护者确认");
            return response("报告保留 14 天，发布前由 Reviewer 确认。");
        });
        var answer = recallChat(create("Atlas 第一次提问"), UUID.randomUUID().toString(), question, true)
                .andExpect(jsonPath("$.recall.sources[*].content", org.hamcrest.Matchers.containsInAnyOrder(first, review)))
                .andReturn().getResponse();
        long questionSeq = json.readTree(answer.getContentAsByteArray()).at("/user/seq").asLong();
        reset(model);
        when(model.call(any(Prompt.class))).thenReturn(extractionResult(questionSeq, List.of()));
        extraction.processNext();
        reset(model);

        extractFact(atlas, correction, Map.of("key", retentionKey, "value", "7 天",
                "kind", "project", "project", "Atlas"));
        api.perform(get("/memories/context"))
                .andExpect(jsonPath("$.projects[?(@.name == 'Atlas')].facts[*].value",
                        org.hamcrest.Matchers.containsInAnyOrder("7 天", "Reviewer 确认")));
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            var instructions = prompt.getInstructions();
            String last = instructions.get(instructions.size() - 1).getText();
            if (last.contains("Nova")) {
                assertThat(instructions).hasSize(2);
                return response("我没有找到 Nova 的发布规定。");
            }
            String context = instructions.get(1).getText();
            if (last.contains("Orion")) {
                assertThat(context).contains("Orion", "维护者确认").doesNotContain("Atlas", "Reviewer", "7 天");
                return response("Orion 发布前由维护者确认。");
            }
            assertThat(context).contains("Atlas", "7 天", "Reviewer 确认").doesNotContain("14 天", "Orion");
            return response("报告保留 7 天，发布前由 Reviewer 确认。");
        });
        recallChat(create("Atlas 更正后提问"), UUID.randomUUID().toString(), question, true)
                .andExpect(jsonPath("$.recall.sources[*].content", org.hamcrest.Matchers.containsInAnyOrder(correction, review)));
        recallChat(create("Orion 提问"), UUID.randomUUID().toString(), "接手 Orion 发布前，我要知道什么？", true)
                .andExpect(jsonPath("$.recall.sources[0].content").value(orionRule));
        recallChat(create("Nova 提问"), UUID.randomUUID().toString(), "接手 Nova 发布前，我要知道什么？", true)
                .andExpect(jsonPath("$.recall.sources").isEmpty());
    }

    @Test
    void preferencesNeedEvidenceFromDistinctSessionsAndDisappearWhenEvidenceIsRemoved() throws Exception {
        String first = create("第一次确认偏好");
        String second = create("另一个项目的偏好");
        var preference = Map.of("key", "汇报结构", "value", "先给结论", "kind", "preference");
        extractFact(first, "我长期偏好汇报时先给结论", preference);
        extractFact(first, "我的汇报习惯是先说结论", preference);
        api.perform(get("/memories/context")).andExpect(jsonPath("$.preferences").isEmpty());

        String original = "换到 Orion 项目后，我仍然希望各项目汇报都先给结论";
        extractFact(second, original, preference);
        api.perform(get("/memories/context"))
                .andExpect(jsonPath("$.preferences[0].memory.value").value("先给结论"))
                .andExpect(jsonPath("$.preferences[0].sourceSessions").value(2));
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            assertThat(prompt.getInstructions().get(1).getText()).contains("长期偏好", "汇报结构", "先给结论");
            return response("先说结论。");
        });
        recallChat(create("换项目仍沿用偏好"), UUID.randomUUID().toString(), "帮我写一份 Nova 项目的汇报", true)
                .andExpect(jsonPath("$.recall.mode").value("context"))
                .andExpect(jsonPath("$.recall.sources[0].content").value(original));

        api.perform(delete(second)).andExpect(status().isNoContent());
        api.perform(get("/memories/context")).andExpect(jsonPath("$.preferences").isEmpty());
    }

    @Test
    void personalInterestsCombineAcrossSessionsDespiteInconsistentExtraction() throws Exception {
        String first = create("兴趣确认 A");
        String second = create("兴趣确认 B");
        String statement = "我喜欢打游戏";
        var firstExtraction = Map.of("key", "用户兴趣爱好", "value", "喜欢打游戏", "kind", "general");
        extractFact(first, statement, firstExtraction);
        extractFact(first, statement, firstExtraction);
        api.perform(get("/memories/context")).andExpect(jsonPath("$.preferences").isEmpty());

        extractFact(second, statement, Map.of("key", "个人爱好", "value", "打游戏", "kind", "general"));
        extractFact(second, "我喜欢睡觉", Map.of("key", "用户兴趣爱好：睡觉", "value", "睡觉", "kind", "preference"));
        api.perform(get("/memories")).andExpect(jsonPath("$.length()").value(2));
        api.perform(get("/memories/context"))
                .andExpect(jsonPath("$.preferences.length()").value(1))
                .andExpect(jsonPath("$.preferences[0].memory.value").value("打游戏"))
                .andExpect(jsonPath("$.preferences[0].memory.version").value(1))
                .andExpect(jsonPath("$.preferences[0].sourceSessions").value(2));
    }

    private void extractFact(String session, String text, Map<String, String> fact) throws Exception {
        long seq = enqueue(session, UUID.randomUUID().toString(), text);
        when(model.call(any(Prompt.class))).thenReturn(extractionResult(seq, List.of(fact)));
        extraction.processNext();
        assertThat(jobState(seq)).isEqualTo("done");
        reset(model);
    }

    private void seedFact(String source, String original) throws Exception {
        long seq = enqueue(source, "seed", original);
        when(model.call(any(Prompt.class)))
                .thenReturn(extractionResult(seq, List.of(fact("Atlas 回归报告保留期", "14 天"))));
        extraction.processNext();
        reset(model);
    }

    private ResultActions recallChat(String session, String id, String question, boolean useMemory) throws Exception {
        return api.perform(post(session + "/chat").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of(
                                "id", id, "content", question, "useMemory", useMemory, "independent", true))))
                .andExpect(status().isOk());
    }

    private long enqueue(String session, String id, String text) throws Exception {
        var result = send(session, id, "user", text).andExpect(status().isCreated()).andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray()).path("seq").asLong();
    }

    private ChatResponse extractionResult(long seq, List<Map<String, String>> facts) throws Exception {
        return response(json.writeValueAsString(Map.of("messageSeq", seq, "facts", facts)));
    }

    private ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private Map<String, String> fact(String key, String value) {
        return Map.of("key", key, "value", value);
    }

    private String jobState(long seq) {
        return database.queryForObject("SELECT state FROM memory_jobs WHERE message_seq = ?", String.class, seq);
    }

    private void assertPendingWithoutFacts(String session, long seq) throws Exception {
        assertThat(jobState(seq)).isEqualTo("pending");
        api.perform(get(session + "/messages")).andExpect(jsonPath("$.messages.length()").value(1));
        api.perform(get("/memories")).andExpect(jsonPath("$").isEmpty());
    }

    private void makeAvailable(long seq) {
        database.update("UPDATE memory_jobs SET available_at = 0 WHERE message_seq = ?", seq);
    }

    @Test
    void pagesRemainStableAfterAnotherWrite() throws Exception {
        String session = create("分页");
        send(session, "1", "user", "甲");
        send(session, "2", "assistant", "乙");
        send(session, "3", "user", "丙");
        var first = api.perform(get(session + "/messages?limit=2"))
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.messages[0].id").value("2")).andReturn().getResponse();
        long cursor = json.readTree(first.getContentAsByteArray()).at("/messages/0/seq").asLong();
        send(session, "4", "user", "丁");
        api.perform(get(session + "/messages?before=" + cursor)).andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.messages.length()").value(1))
                .andExpect(jsonPath("$.messages[0].id").value("1"));
    }

    @Test
    void invalidWritesAreRejected() throws Exception {
        String session = create("输入验证");
        send(session, "1", "user", "  ").andExpect(status().isBadRequest());
        send(session, "1", "system", "测试").andExpect(status().isBadRequest());
        send("/sessions/missing", "1", "user", "测试").andExpect(status().isNotFound());
        api.perform(get(session + "/messages?limit=0")).andExpect(status().isBadRequest());
        api.perform(get(session + "/messages")).andExpect(jsonPath("$.messages").isEmpty());
    }
}
