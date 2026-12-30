package com.example.agentmemory.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface MemoryMapper {
    record Job(long messageSeq, String sessionId, String content, int attempts, long availableAt) {}
    record Memory(long id, String key, String label, String value, int version, boolean active, long createdAt) {}
    record Source(long messageSeq, String sessionId, String sessionTitle, String content) {}

    void enqueue(@Param("messageSeq") long messageSeq);
    Job nextJob();
    int claim(@Param("messageSeq") long messageSeq, @Param("now") long now,
              @Param("leaseUntil") long leaseUntil, @Param("token") String token, @Param("attempts") int attempts);
    void expire(@Param("messageSeq") long messageSeq, @Param("now") long now, @Param("maxAttempts") int maxAttempts);
    int complete(@Param("messageSeq") long messageSeq, @Param("token") String token, @Param("now") long now);
    void fail(@Param("messageSeq") long messageSeq, @Param("token") String token, @Param("state") String state,
              @Param("availableAt") long availableAt, @Param("error") String error);

    List<Memory> listCurrent();
    List<Memory> recentKeys();
    Memory find(@Param("id") long id);
    Memory findActive(@Param("key") String key);
    List<Memory> versions(@Param("key") String key);
    List<Source> sources(@Param("id") long id);
    int lastVersion(@Param("key") String key);
    void retire(@Param("id") long id);
    void insert(@Param("key") String key, @Param("label") String label, @Param("value") String value,
                @Param("version") int version, @Param("now") long now);
    void link(@Param("memoryId") long memoryId, @Param("messageSeq") long messageSeq);
    void deleteUnsharedMemories(@Param("sessionId") String sessionId);
}
