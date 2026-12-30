package com.example.agentmemory.service;

import com.example.agentmemory.mapper.ChatMapper;
import com.example.agentmemory.mapper.MemoryMapper;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;

import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.Exceptions;

@Service
public class ChatService {
    public record Page(List<ChatMapper.Message> messages, boolean hasMore) {}
    public record WriteResult(ChatMapper.Message message, boolean created) {}
    public record Turn(ChatMapper.Message user, ChatMapper.Message assistant) {}

    public static class SessionMissing extends RuntimeException {}
    public static class MessageConflict extends RuntimeException {}
    public static class SessionBusy extends RuntimeException {}
    public static class ModelUnavailable extends RuntimeException {
        ModelUnavailable(Throwable cause) {
            super(cause);
        }
    }

    private final ChatMapper mapper;
    private final MemoryMapper memories;
    private final ChatModel model;
    private final TransactionTemplate transactions;
    private final String database;
    private final Set<String> generating = ConcurrentHashMap.newKeySet();

    public ChatService(ChatMapper mapper, MemoryMapper memories, ChatModel model, TransactionTemplate transactions,
                       SqlSessionFactory sessions) {
        this.mapper = mapper;
        this.memories = memories;
        this.model = model;
        this.transactions = transactions;
        this.database = sessions.getConfiguration().getDatabaseId();
    }

    public String database() {
        return database;
    }

    public List<ChatMapper.Session> listSessions() {
        return mapper.listSessions();
    }

    public ChatMapper.Session createSession(String title) {
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        mapper.insertSession(id, title, now);
        return new ChatMapper.Session(id, title, now, now, 0, null);
    }

    public void rename(String sessionId, String title) {
        if (mapper.rename(sessionId, title) == 0) throw new SessionMissing();
    }

    public void delete(String sessionId) {
        if (!generating.add(sessionId)) throw new SessionBusy();
        try {
            transactions.executeWithoutResult(status -> {
                if (mapper.lockSession(sessionId) == null) return;
                memories.deleteUnsharedMemories(sessionId);
                mapper.deleteMessages(sessionId);
                mapper.deleteSession(sessionId);
            });
        } finally {
            generating.remove(sessionId);
        }
    }

    public Page messages(String sessionId, long before, int limit) {
        if (mapper.findSessionId(sessionId) == null) throw new SessionMissing();
        var rows = new ArrayList<>(mapper.listMessages(sessionId, before, limit + 1));
        boolean hasMore = rows.size() > limit;
        if (hasMore) rows.remove(limit);
        Collections.reverse(rows);
        return new Page(rows, hasMore);
    }

    public WriteResult append(String sessionId, String id, String role, String content) {
        return transactions.execute(status -> {
            lockSession(sessionId);
            return appendMessage(sessionId, id, role, content);
        });
    }

    public Turn chat(String sessionId, String id, String content) {
        return chat(sessionId, id, content, this::generate);
    }

    public Turn streamChat(String sessionId, String id, String content, Consumer<String> onDelta) {
        return chat(sessionId, id, content, prompt -> generateStream(prompt, onDelta));
    }

    private Turn chat(String sessionId, String id, String content, Function<Prompt, String> generateReply) {
        if (!generating.add(sessionId)) throw new SessionBusy();
        try {
            String replyId = "reply:" + id;
            var saved = mapper.findTurnMessages(sessionId, id, replyId);
            if (!saved.isEmpty()) {
                if (saved.size() != 2 || !saved.get(0).id().equals(id)
                        || !saved.get(0).role().equals("user") || !saved.get(0).content().equals(content)
                        || !saved.get(1).role().equals("assistant")) {
                    throw new MessageConflict();
                }
                return new Turn(saved.get(0), saved.get(1));
            }

            var history = messages(sessionId, Long.MAX_VALUE, 12).messages();
            var context = new ArrayList<Message>();
            context.add(new SystemMessage("你是小智。用简洁、自然的中文回答。只根据当前对话回答用户的个人信息，未知时说明不知道。"));
            // 按最近消息取上下文，完整聊天记录仍保存在数据库。
            int remaining = 5000 - content.length();
            for (int i = history.size() - 1; i >= 0; i--) {
                var previous = history.get(i);
                remaining -= previous.content().length();
                if (remaining < 0) break;
                context.add(1, previous.role().equals("user")
                        ? new UserMessage(previous.content()) : new AssistantMessage(previous.content()));
            }
            context.add(new UserMessage(content));
            // 模型调用在事务外进行，等待回复时其他会话仍可读写。
            String reply = generateReply.apply(new Prompt(context));
            return transactions.execute(status -> {
                lockSession(sessionId);
                var user = appendMessage(sessionId, id, "user", content);
                var assistant = appendMessage(sessionId, replyId, "assistant", reply);
                if (!user.created() || !assistant.created()) throw new MessageConflict();
                return new Turn(user.message(), assistant.message());
            });
        } finally {
            generating.remove(sessionId);
        }
    }

    private void lockSession(String sessionId) {
        // MySQL 锁住会话行。SQLite 使用单连接池串行执行写入。
        if (mapper.lockSession(sessionId) == null) throw new SessionMissing();
    }

    private WriteResult appendMessage(String sessionId, String id, String role, String content) {
        var existing = mapper.findMessage(sessionId, id);
        if (existing != null) {
            if (!existing.role().equals(role) || !existing.content().equals(content)) throw new MessageConflict();
            return new WriteResult(existing, false);
        }
        long now = System.currentTimeMillis();
        mapper.insertMessage(sessionId, id, role, content, now);
        mapper.touchSession(sessionId, now);
        var message = mapper.findMessage(sessionId, id);
        if ("user".equals(role)) memories.enqueue(message.seq());
        return new WriteResult(message, true);
    }

    private String generate(Prompt prompt) {
        String answer;
        try {
            var result = model.call(prompt).getResult();
            answer = result == null ? null : result.getOutput().getText();
        } catch (RuntimeException error) {
            throw new ModelUnavailable(error);
        }
        return requireAnswer(answer);
    }

    private String generateStream(Prompt prompt, Consumer<String> onDelta) {
        var answer = new StringBuilder();
        // 将错误排在已收到的片段之后，避免阻塞迭代器提前抛出错误。
        try (var responses = model.stream(prompt).timeout(Duration.ofSeconds(90)).materialize().toStream(1)) {
            responses.forEach(signal -> {
                if (signal.isOnError()) throw Exceptions.propagate(signal.getThrowable());
                if (!signal.isOnNext()) return;
                var result = signal.get().getResult();
                String delta = result == null ? null : result.getOutput().getText();
                if (delta != null && !delta.isEmpty()) {
                    onDelta.accept(delta);
                    answer.append(delta);
                }
            });
        } catch (UncheckedIOException disconnected) {
            throw disconnected;
        } catch (RuntimeException error) {
            throw new ModelUnavailable(error);
        }
        return requireAnswer(answer.toString());
    }

    private String requireAnswer(String answer) {
        if (answer == null || answer.isBlank()) {
            throw new ModelUnavailable(new IllegalStateException("Model returned no content"));
        }
        return answer;
    }
}
