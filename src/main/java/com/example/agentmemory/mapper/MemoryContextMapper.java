package com.example.agentmemory.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface MemoryContextMapper {
    record Scope(String kind, String projectKey, String projectName) {}

    record Fact(MemoryMapper.Memory memory, Scope scope, long sourceSessions) {}

    Scope lastScope(@Param("key") String key);
    void saveScope(@Param("memoryId") long memoryId, @Param("scope") Scope scope);
    List<Fact> activeFacts(@Param("access") TeamMapper.Binding access);
}
