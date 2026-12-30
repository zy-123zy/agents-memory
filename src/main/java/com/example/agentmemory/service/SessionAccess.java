package com.example.agentmemory.service;

import com.example.agentmemory.mapper.TeamMapper;
import com.example.agentmemory.mapper.TeamMapper.Binding;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class SessionAccess {
    private final UserKeys keys;
    private final TeamMapper teams;

    public SessionAccess(UserKeys keys, TeamMapper teams) {
        this.keys = keys;
        this.teams = teams;
    }

    public String user() {
        return keys.current();
    }

    public Binding forCreation(String sessionId, String teamId, String agentId, String taskId) {
        String userId = user();
        if (userId == null) {
            if (teamId != null || agentId != null || taskId != null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        } else {
            if (teamId == null || agentId == null || taskId == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            if (teams.role(teamId, userId) == null || !teams.hasTask(teamId, agentId, taskId)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
        }
        return new Binding(sessionId, userId, teamId, agentId, taskId);
    }

    public Binding find(String sessionId) {
        return teams.session(sessionId, user());
    }

    public Binding require(String sessionId) {
        var binding = find(sessionId);
        if (binding == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return binding;
    }

    public Binding forMemories(String sessionId) {
        if (sessionId != null) return require(sessionId);
        if (user() != null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return Binding.standalone();
    }
}
