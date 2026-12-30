package com.example.agentmemory.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.agentmemory.mapper.ChatMapper;
import com.example.agentmemory.service.ChatService;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
public class ChatController {
    public record SessionInput(@NotBlank @Size(max = 80) String title) {}
    public record ChatInput(@NotNull UUID id, @NotBlank @Size(max = 5000) String content,
                            boolean useMemory, boolean independent) {
        ChatService.ChatOptions options() {
            return new ChatService.ChatOptions(useMemory, independent);
        }
    }
    public record MessageInput(
            @NotBlank @Size(max = 128) String id,
            @NotBlank @Pattern(regexp = "user|assistant") String role,
            @NotBlank @Size(max = 10000) String content) {}

    private final ChatService service;
    private final ObjectMapper json;
    private final String provider;
    private final String model;

    public ChatController(ChatService service, ObjectMapper json,
                          @Value("${spring.ai.model.chat}") String provider,
                          @Value("${spring.ai.${spring.ai.model.chat}.chat.options.model}") String model) {
        this.service = service;
        this.json = json;
        this.provider = provider;
        this.model = model;
    }

    @GetMapping("/model")
    public Map<String, String> model() {
        return Map.of("provider", provider, "model", model, "database", service.database());
    }

    @PostMapping("/sessions/{sessionId}/chat")
    public ChatService.Turn chat(@PathVariable String sessionId, @Valid @RequestBody ChatInput input) {
        return service.chat(sessionId, input.id().toString(), input.content(), input.options());
    }

    @PostMapping("/sessions/{sessionId}/chat/stream")
    public ResponseEntity<StreamingResponseBody> streamChat(@PathVariable String sessionId,
                                                           @Valid @RequestBody ChatInput input) {
        StreamingResponseBody body = output -> {
            try {
                var turn = service.streamChat(sessionId, input.id().toString(), input.content(), input.options(),
                        delta -> writeDelta(output, delta));
                writeEvent(output, Map.of("type", "done", "turn", turn));
            } catch (ChatService.SessionBusy error) {
                writeError(output, busy());
            } catch (ChatService.SessionMissing error) {
                writeError(output, missing());
            } catch (ChatService.MessageConflict error) {
                writeError(output, conflict());
            } catch (ChatService.ModelUnavailable error) {
                writeError(output, unavailable());
            } catch (UncheckedIOException disconnected) {
                throw disconnected.getCause();
            }
        };
        return ResponseEntity.ok()
                .header("Content-Type", "application/x-ndjson")
                .header("Cache-Control", "no-store")
                .body(body);
    }

    private void writeDelta(OutputStream output, String delta) {
        try {
            writeEvent(output, Map.of("type", "delta", "text", delta));
        } catch (IOException disconnected) {
            throw new UncheckedIOException(disconnected);
        }
    }

    private void writeError(OutputStream output, Map<String, String> error) throws IOException {
        writeEvent(output, Map.of("type", "error", "message", error.get("message")));
    }

    private void writeEvent(OutputStream output, Map<String, ?> event) throws IOException {
        output.write(json.writeValueAsBytes(event));
        output.write('\n');
        output.flush();
    }

    @ExceptionHandler(ChatService.SessionBusy.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, String> busy() {
        return Map.of("message", "小智正在回复这个会话，请稍后重试");
    }

    @ExceptionHandler(ChatService.ModelUnavailable.class)
    @ResponseStatus(HttpStatus.BAD_GATEWAY)
    public Map<String, String> unavailable() {
        return Map.of("message", "小智未能生成回复，请检查 " + model + " 的服务配置后重试");
    }

    @GetMapping("/health")
    public String health() {
        return "ok";
    }

    @GetMapping("/sessions")
    public List<ChatMapper.Session> sessions() {
        return service.listSessions();
    }

    @PostMapping("/sessions")
    @ResponseStatus(HttpStatus.CREATED)
    public ChatMapper.Session create(@Valid @RequestBody(required = false) SessionInput input) {
        return service.createSession(input == null ? "新会话" : input.title().strip());
    }

    @PatchMapping("/sessions/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void rename(@PathVariable String sessionId, @Valid @RequestBody SessionInput input) {
        service.rename(sessionId, input.title().strip());
    }

    @DeleteMapping("/sessions/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String sessionId) {
        service.delete(sessionId);
    }

    @GetMapping("/sessions/{sessionId}/messages")
    public ChatService.Page messages(@PathVariable String sessionId,
                                   @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit,
                                   @RequestParam(required = false) @Min(1) Long before) {
        return service.messages(sessionId, before == null ? Long.MAX_VALUE : before, limit);
    }

    @PostMapping("/sessions/{sessionId}/messages")
    public ResponseEntity<ChatMapper.Message> append(@PathVariable String sessionId,
                                                     @Valid @RequestBody MessageInput input) {
        var result = service.append(sessionId, input.id(), input.role(), input.content());
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(result.message());
    }

    @ExceptionHandler(ChatService.SessionMissing.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public Map<String, String> missing() {
        return Map.of("message", "找不到这个会话");
    }

    @ExceptionHandler(ChatService.MessageConflict.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, String> conflict() {
        return Map.of("message", "该消息编号已用于其他内容");
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HandlerMethodValidationException.class,
            MethodArgumentTypeMismatchException.class, HttpMessageNotReadableException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> invalid() {
        return Map.of("message", "请检查会话名称、消息编号、角色、内容或分页参数");
    }
}
