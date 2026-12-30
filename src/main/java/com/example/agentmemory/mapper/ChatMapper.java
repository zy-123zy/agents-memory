package com.example.agentmemory.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ChatMapper {
    record Session(String id, String title, long createdAt, long updatedAt,
                   int messageCount, String lastMessage, String teamId, String agentId, String taskId) {}
    record Message(long seq, String id, String role, String content, long createdAt) {}

    List<Session> listSessions(@Param("userId") String userId);

    void insertSession(@Param("id") String id, @Param("title") String title, @Param("now") long now);

    int rename(@Param("sessionId") String sessionId, @Param("title") String title);
    void deleteMessages(@Param("sessionId") String sessionId);
    void deleteSession(@Param("sessionId") String sessionId);

    String lockSession(@Param("sessionId") String sessionId);

    List<Message> listMessages(@Param("sessionId") String sessionId, @Param("before") long before,
                               @Param("limit") int limit);

    List<Message> findTurnMessages(@Param("sessionId") String sessionId, @Param("id") String id,
                                   @Param("replyId") String replyId);

    Message findMessage(@Param("sessionId") String sessionId, @Param("id") String id);

    void insertMessage(@Param("sessionId") String sessionId, @Param("id") String id,
                       @Param("role") String role, @Param("content") String content, @Param("now") long now);

    void touchSession(@Param("sessionId") String sessionId, @Param("now") long now);
}
