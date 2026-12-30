package com.example.agentmemory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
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

@SpringBootTest
@ActiveProfiles("sqlite")
@AutoConfigureMockMvc
@DirtiesContext
class ChatApiTest {
    @TempDir static Path directory;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + directory.resolve("test.db"));
    }

    @Autowired MockMvc api;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate database;
    @MockitoBean ChatModel model;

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
