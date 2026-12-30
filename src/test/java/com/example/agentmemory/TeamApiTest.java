package com.example.agentmemory;

import com.example.agentmemory.service.MemoryExtractionService;
import com.example.agentmemory.service.MilvusMemoryVectors;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"memory.worker.enabled=false",
        "memory.user-keys=alice=alice-test-key-1,bob=bob-test-key-234,carol=carol-test-key-3"})
@ActiveProfiles("sqlite")
@AutoConfigureMockMvc
@DirtiesContext
@Transactional
class TeamApiTest {
    private static final String ALICE = "alice-test-key-1";
    private static final String BOB = "bob-test-key-234";
    private static final String CAROL = "carol-test-key-3";
    private static final String QUESTION = "Atlas 回归报告保留多久？";

    @TempDir static Path directory;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + directory.resolve("team.db") + "?foreign_keys=on");
    }

    @Autowired MockMvc api;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired MemoryExtractionService extraction;
    @MockitoBean ChatModel model;
    @MockitoBean MilvusMemoryVectors vectors;

    record Team(String id, String agent, String task) {
        String path() { return "/teams/" + id; }
        String asset(long id) { return path() + "/assets/" + id; }
        String binding(long id) { return path() + "/agents/" + agent + "/assets/" + id; }
        Map<String, String> session() {
            return Map.of("title", "私人会话", "teamId", id, "agentId", agent, "taskId", task);
        }
    }

    private JsonNode request(String key, MockHttpServletRequestBuilder req, Object body, int expected) throws Exception {
        if (key != null) req.header("X-User-Key", key);
        if (body != null) req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body));
        var response = api.perform(req).andExpect(status().is(expected)).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray());
    }

    private JsonNode read(String key, String path) throws Exception {
        return request(key, get(path), null, 200);
    }

    private String create(String key, String path, Object input) throws Exception {
        return request(key, post(path), input, 201).get("id").asText();
    }

    private Team team(String key, String name) throws Exception {
        String id = create(key, "/teams", Map.of("name", name));
        String agent = create(key, "/teams/" + id + "/agents", Map.of("name", "小智"));
        String task = create(key, "/teams/" + id + "/tasks", Map.of("name", "发布", "agentId", agent));
        return new Team(id, agent, task);
    }

    private void member(Team team, String userId) throws Exception {
        request(ALICE, put(team.path() + "/members/" + userId), Map.of("role", "member"), 204);
    }

    private ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private Map<String, String> rule(int days) {
        return Map.of("key", "Atlas 回归报告保留期", "value", days + " 天", "kind", "project", "project", "Atlas");
    }

    private long remember(String key, String session, String text, List<Map<String, String>> facts) throws Exception {
        var message = request(key, post("/sessions/" + session + "/messages"),
                Map.of("id", UUID.randomUUID(), "role", "user", "content", text), 201);
        long seq = message.get("seq").asLong();
        when(model.call(any(Prompt.class))).thenAnswer(call -> {
            Prompt prompt = call.getArgument(0);
            var input = json.readTree(prompt.getInstructions().get(1).getText());
            assertThat(input.get("messageSeq").asLong()).isEqualTo(seq);
            if (text.contains("首次")) assertThat(input.get("knownKeys").size()).isZero();
            return response(json.writeValueAsString(Map.of("messageSeq", seq, "facts", facts)));
        });
        extraction.processNext();
        reset(model);
        assertThat(db.queryForObject("SELECT state FROM memory_jobs WHERE message_seq = ?", String.class, seq)).isEqualTo("done");
        return seq;
    }

    private long asset(String key, Team team, int days) throws Exception {
        String source = create(key, "/sessions", team.session());
        remember(key, source, "首次规定 Atlas 回归报告保留 " + days + " 天", List.of(rule(days)));
        var asset = read(key, team.path() + "/assets").get(0);
        assertThat(asset.path("visibility").asText()).isEqualTo("private");
        assertThat(asset.path("version").asInt()).isEqualTo(1);
        return asset.get("memoryId").asLong();
    }

    private void share(String key, Team team, long id, String visibility) throws Exception {
        request(key, put(team.asset(id) + "/visibility"), Map.of("visibility", visibility), 204);
        request(key, put(team.binding(id)), null, 204);
    }

    private JsonNode ask(String key, String session, UUID id, boolean independent) throws Exception {
        return request(key, post("/sessions/" + session + "/chat"),
                Map.of("id", id, "content", QUESTION, "useMemory", true, "independent", independent), 200);
    }

    private void answerFromPrompt() {
        when(model.call(any(Prompt.class))).thenAnswer(call -> {
            Prompt prompt = call.getArgument(0);
            var text = prompt.getInstructions().stream().skip(1).map(m -> m.getText()).toList().toString();
            assertThat(text).doesNotContain("私密偏好");
            if (text.contains("14 天")) {
                assertThat(text).doesNotContain("30 天");
                return response("14 天");
            }
            return response(text.contains("30 天") ? "30 天" : "未知");
        });
    }

    @Test
    void sameOwnerAndProjectInTwoTeamsAreIsolatedBeforeRankingAndInPrompts() throws Exception {
        var a = team(ALICE, "A");
        var b = team(ALICE, "B");
        member(a, "bob");
        member(b, "carol");
        long first = asset(ALICE, a, 14);
        share(ALICE, a, first, "team");
        long second = asset(ALICE, b, 30);
        share(ALICE, b, second, "team");
        String bob = create(BOB, "/sessions", a.session());
        String carol = create(CAROL, "/sessions", b.session());
        answerFromPrompt();

        var result = ask(BOB, bob, UUID.randomUUID(), true);
        assertThat(result.at("/assistant/content").asText()).isEqualTo("14 天");
        assertThat(result.at("/recall/sources/0/memoryId").asLong()).isEqualTo(first);
        assertThat(result.toString()).doesNotContain("私人会话", "30 天");
        assertThat(ask(CAROL, carol, UUID.randomUUID(), true).at("/assistant/content").asText()).isEqualTo("30 天");

        var facts = read(BOB, "/memories?sessionId=" + bob);
        assertThat(facts.size()).isEqualTo(1);
        String allowed = first + "_" + facts.at("/0/createdAt").asLong();
        verify(vectors).search(eq(QUESTION), eq(Set.of(allowed)), anyInt());
        assertThat(read(BOB, "/memories/context?sessionId=" + bob).toString()).contains("14 天").doesNotContain("30 天");
        assertThat(read(CAROL, "/memories/search?q=Atlas&sessionId=" + carol).toString()).contains("30 天").doesNotContain("14 天");
        request(BOB, get("/memories/" + second + "?sessionId=" + bob), null, 404);
        request(BOB, get("/memories?sessionId=" + carol), null, 404);
        request(ALICE, put(a.path() + "/agents/" + b.agent + "/assets/" + first), null, 404);
    }

    @Test
    void adminCannotReadPrivateMemoryImpersonateItsOwnerOrChangePermissions() throws Exception {
        var team = team(ALICE, "A");
        member(team, "bob");
        String admin = create(ALICE, "/sessions", team.session());
        String owner = create(BOB, "/sessions", team.session());
        long seq = remember(BOB, owner, "私密偏好", List.of(Map.of("key", "汇报结构", "value", "私密偏好", "kind", "preference")));
        long id = read(BOB, team.path() + "/assets").get(0).get("memoryId").asLong();
        assertThat(read(BOB, "/memories?sessionId=" + owner).size()).isZero();
        request(BOB, put(team.binding(id)), null, 204);
        assertThat(read(BOB, "/memories?sessionId=" + owner).size()).isEqualTo(1);
        assertThat(read(ALICE, "/memories?sessionId=" + admin).size()).isZero();
        assertThat(read(ALICE, team.path() + "/assets").size()).isZero();
        request(ALICE, get("/memories/" + id + "?sessionId=" + admin), null, 404);
        request(ALICE, get("/memories/" + id + "/sources/" + seq + "?sessionId=" + admin), null, 404);
        request(ALICE, put(team.asset(id) + "/visibility"), Map.of("visibility", "team"), 404);
        request(ALICE, put(team.binding(id)), null, 404);
        request(ALICE, get("/sessions/" + owner + "/messages"), null, 404);
        request(ALICE, patch("/sessions/" + owner), Map.of("title", "偷改"), 404);
        request(ALICE, delete("/sessions/" + owner), null, 204);
        assertThat(read(BOB, "/sessions/" + owner + "/messages").toString()).contains("私密偏好");
        request(ALICE, post("/sessions/" + owner + "/chat/stream"), Map.of("id", UUID.randomUUID(), "content", QUESTION), 404);
        verifyNoInteractions(model, vectors);
    }

    @Test
    void revocationAndUnbindingTakeEffectOnSearchLinksReplaysAndFollowUps() throws Exception {
        var team = team(ALICE, "A");
        member(team, "bob");
        member(team, "carol");
        long id = asset(ALICE, team, 14);
        share(ALICE, team, id, "restricted");
        String grant = team.asset(id) + "/grants/bob";
        String session = create(BOB, "/sessions", team.session());
        String other = create(CAROL, "/sessions", team.session());
        String query = "?sessionId=" + session;
        String search = "/memories/search" + query + "&q=Atlas";
        String detail = "/memories/" + id + query;
        assertThat(read(BOB, search).path("matches").size()).isZero();
        request(ALICE, put(grant), null, 204);
        request(ALICE, put(grant), null, 204);
        assertThat(read(CAROL, "/memories?sessionId=" + other).size()).isZero();
        assertThat(read(BOB, search).at("/matches/0/id").asLong()).isEqualTo(id);
        long seq = read(BOB, detail).at("/0/sources/0/messageSeq").asLong();
        String link = "/memories/" + id + "/sources/" + seq + query;
        assertThat(read(BOB, link).get("content").asText()).contains("14 天");
        answerFromPrompt();
        var turn = UUID.randomUUID();
        assertThat(ask(BOB, session, turn, false).at("/assistant/content").asText()).isEqualTo("14 天");
        assertThat(ask(BOB, session, UUID.randomUUID(), false).toString()).contains("14 天");

        request(ALICE, delete(grant), null, 204);
        assertThat(read(BOB, search).path("matches").size()).isZero();
        request(BOB, get(detail), null, 404);
        request(BOB, get(link), null, 404);
        assertThat(read(BOB, "/sessions").toString()).doesNotContain("14 天");
        assertThat(read(BOB, "/sessions/" + session + "/messages").toString()).doesNotContain("14 天");
        assertThat(ask(BOB, session, turn, false).toString()).doesNotContain("14 天");
        assertThat(ask(BOB, session, UUID.randomUUID(), false).at("/assistant/content").asText()).isEqualTo("未知");

        request(ALICE, put(grant), null, 204);
        assertThat(read(BOB, search).path("matches").size()).isEqualTo(1);
        request(ALICE, delete(team.binding(id)), null, 204);
        assertThat(read(BOB, search).path("matches").size()).isZero();
        request(BOB, get(link), null, 404);
        assertThat(ask(BOB, session, turn, false).toString()).doesNotContain("14 天");
        request(ALICE, put(team.binding(id)), null, 204);
        request(ALICE, delete(team.path() + "/members/bob"), null, 204);
        request(BOB, get(search), null, 404);
        assertThat(read(BOB, "/sessions").size()).isZero();
        member(team, "bob");
        request(BOB, get(link), null, 404);
    }

    @Test
    void sharingOneVersionDoesNotExposePrivateHistoryOrSiblingFacts() throws Exception {
        var team = team(ALICE, "A");
        member(team, "bob");
        String owner = create(ALICE, "/sessions", team.session());
        String session = create(BOB, "/sessions", team.session());
        remember(ALICE, owner, "Atlas 旧规则保留 30 天", List.of(rule(30)));
        long old = read(ALICE, team.path() + "/assets").get(0).get("memoryId").asLong();
        request(ALICE, put(team.binding(old)), null, 204);
        long seq = remember(ALICE, owner, "Atlas 改为 14 天，同时有私密偏好",
                List.of(Map.of("key", "汇报结构", "value", "私密偏好", "kind", "preference"), rule(14)));
        long current = read(ALICE, team.path() + "/assets").get(0).get("memoryId").asLong();
        share(ALICE, team, current, "team");
        String path = "/memories/" + current;
        var versions = read(BOB, path + "?sessionId=" + session);
        assertThat(versions.size()).isEqualTo(1);
        assertThat(versions.at("/0/memory/version").asInt()).isEqualTo(2);
        assertThat(versions.toString()).contains("14 天").doesNotContain("30 天", "私密偏好");
        request(BOB, get(path + "/sources/" + seq + "?sessionId=" + session), null, 404);
        request(BOB, get("/memories/" + old + "?sessionId=" + session), null, 404);
        assertThat(read(ALICE, path + "?sessionId=" + owner).size()).isEqualTo(2);
        // 同一个项目的同名键由另一成员写入，不能覆盖原所有者的规则。
        long personal = asset(BOB, team, 30);
        assertThat(personal).isNotEqualTo(current);
        answerFromPrompt();
        var turn = ask(BOB, session, UUID.randomUUID(), true);
        assertThat(turn.at("/assistant/content").asText()).isEqualTo("14 天");
        assertThat(turn.toString()).doesNotContain("私密偏好", "30 天");
    }

    @Test
    void sessionRequiresValidKeyTeamAgentAndMatchingTask() throws Exception {
        var a = team(ALICE, "A");
        var b = team(ALICE, "B");
        member(a, "bob");
        request(null, get("/sessions"), null, 401);
        request(null, post("/teams"), Map.of("name", "A"), 401);
        request("unknown", get("/memories"), null, 401);
        request(ALICE, get("/sessions").header("X-User-Key", BOB), null, 401);
        request(BOB, get("/memories"), null, 400);
        request(BOB, post("/sessions"), Map.of("title", "无绑定"), 400);
        request(BOB, post("/sessions"), b.session(), 404);
        request(BOB, post("/sessions"), Map.of("title", "混用", "teamId", a.id, "agentId", a.agent, "taskId", b.task), 404);
        request(BOB, post(a.path() + "/agents"), Map.of("name", "自建"), 403);
        request(BOB, put(a.path() + "/members/bob"), Map.of("role", "admin"), 403);
        var config = read(BOB, a.path());
        assertThat(config.path("members").size()).isEqualTo(2);
        assertThat(config.at("/agents/0/id").asText()).isEqualTo(a.agent);
        assertThat(config.at("/tasks/0/id").asText()).isEqualTo(a.task);
        String otherAgent = create(ALICE, a.path() + "/agents", Map.of("name", "Reviewer"));
        request(BOB, post("/sessions"), Map.of("title", "选错", "teamId", a.id, "agentId", otherAgent, "taskId", a.task), 404);
        String otherTask = create(ALICE, a.path() + "/tasks", Map.of("name", "验收", "agentId", otherAgent));
        String session = create(BOB, "/sessions", new Team(a.id, otherAgent, otherTask).session());
        long id = asset(ALICE, a, 14);
        share(ALICE, a, id, "team");
        assertThat(read(BOB, "/memories?sessionId=" + session).size()).isZero();
        request(ALICE, put(a.path() + "/agents/" + otherAgent + "/assets/" + id), null, 204);
        assertThat(read(BOB, "/memories?sessionId=" + session).size()).isEqualTo(1);
    }
}
