package com.example.agentmemory.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface TeamMapper {
    record Team(String id, String name, String role) {}
    record Member(String userId, String role) {}
    record Agent(String id, String name) {}
    record Task(String id, String agentId, String name) {}
    record Binding(String sessionId, String userId, String teamId, String agentId, String taskId) {
        public static Binding standalone() {
            return new Binding(null, null, null, null, null);
        }
    }
    record Asset(long memoryId, String label, String value, int version, boolean active, String visibility) {}

    List<Team> teams(String userId);
    void createTeam(String id, String name);
    List<Member> members(String teamId);
    String role(String teamId, String userId);
    void addMember(String teamId, String userId, String role);
    void changeRole(String teamId, String userId, String role);
    void removeMember(String teamId, String userId);

    List<Agent> agents(String teamId);
    boolean hasAgent(String teamId, String agentId);
    void createAgent(String teamId, Agent agent);
    List<Task> tasks(String teamId);
    boolean hasTask(String teamId, String agentId, String taskId);
    void createTask(String teamId, Task task);
    void bindSession(Binding binding);
    Binding session(String sessionId, String userId);

    void createAsset(long memoryId, String teamId, String ownerId, String key);
    List<Asset> ownedAssets(String teamId, String ownerId);
    String ownedVisibility(String teamId, String ownerId, long memoryId);
    void setVisibility(long memoryId, String visibility);
    List<String> grants(long memoryId);
    void grant(String teamId, long memoryId, String userId);
    void revoke(long memoryId, String userId);
    void clearGrants(long memoryId);
    List<String> bindings(long memoryId);
    void bind(String teamId, long memoryId, String agentId);
    void unbind(long memoryId, String agentId);
}
