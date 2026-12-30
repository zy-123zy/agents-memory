package com.example.agentmemory.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface RecallMapper {
    record Citation(long replySeq, int number, String label, String value, long sourceSeq,
                    String sessionId, String sessionTitle, String content) {}
    record Run(long replySeq, String mode) {}
    record VectorEntry(String vectorKey, boolean ready) {}

    List<MemoryMapper.Memory> activeMemories();
    MemoryMapper.Source latestActiveSource(@Param("id") long id);
    List<Run> runs(@Param("replies") List<Long> replies);
    List<Citation> citations(@Param("replies") List<Long> replies);
    void saveRun(@Param("replySeq") long replySeq, @Param("mode") String mode);
    void saveCitation(@Param("replySeq") long replySeq, @Param("number") int number,
                      @Param("memoryId") long memoryId, @Param("sourceSeq") long sourceSeq);

    List<VectorEntry> vectorEntries(@Param("collection") String collection);
    void addVector(@Param("collection") String collection, @Param("key") String key);
    void markReady(@Param("collection") String collection, @Param("keys") List<String> keys);
    void markPending(@Param("collection") String collection);
    void forgetVectors(@Param("collection") String collection, @Param("keys") List<String> keys);
}
