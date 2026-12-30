package com.example.agentmemory.controller;

import com.example.agentmemory.mapper.TeamMapper;
import com.example.agentmemory.mapper.TeamMapper.*;
import com.example.agentmemory.service.UserKeys;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.*;

@RestController
@RequestMapping("/teams")
@Transactional
public class TeamController {
    public record Name(@NotBlank @Size(max = 80) String name) {}
    public record Role(@NotBlank @Pattern(regexp = "admin|member") String role) {}
    public record NewTask(@NotBlank @Size(max = 80) String name, @NotBlank String agentId) {}
    public record Visibility(@NotBlank @Pattern(regexp = "private|team|restricted") String visibility) {}
    public record Configuration(List<Member> members, List<Agent> agents, List<Task> tasks) {}
    public record Permissions(String visibility, List<String> userIds, List<String> agentIds) {}

    private final TeamMapper teams;
    private final UserKeys keys;

    public TeamController(TeamMapper teams, UserKeys keys) {
        this.teams = teams;
        this.keys = keys;
    }

    @PostMapping
    @ResponseStatus(CREATED)
    public Team create(@Valid @RequestBody Name input) {
        String user = keys.teamUser();
        var team = new Team(UUID.randomUUID().toString(), input.name().strip(), "admin");
        teams.createTeam(team.id(), team.name());
        teams.addMember(team.id(), user, team.role());
        return team;
    }

    @GetMapping
    public List<Team> list() {
        return teams.teams(keys.teamUser());
    }

    @GetMapping("/{teamId}")
    public Configuration configuration(@PathVariable String teamId) {
        member(teamId);
        return new Configuration(teams.members(teamId), teams.agents(teamId), teams.tasks(teamId));
    }

    @PutMapping("/{teamId}/members/{userId}")
    @ResponseStatus(NO_CONTENT)
    public void putMember(@PathVariable String teamId, @PathVariable String userId, @Valid @RequestBody Role input) {
        if (admin(teamId).equals(userId)) throw new ResponseStatusException(CONFLICT);
        if (!keys.registered(userId)) throw new ResponseStatusException(NOT_FOUND);
        if (teams.role(teamId, userId) == null) teams.addMember(teamId, userId, input.role());
        else teams.changeRole(teamId, userId, input.role());
    }

    @DeleteMapping("/{teamId}/members/{userId}")
    @ResponseStatus(NO_CONTENT)
    public void removeMember(@PathVariable String teamId, @PathVariable String userId) {
        if (admin(teamId).equals(userId)) throw new ResponseStatusException(CONFLICT);
        teams.removeMember(teamId, userId);
    }

    @PostMapping("/{teamId}/agents")
    @ResponseStatus(CREATED)
    public Agent createAgent(@PathVariable String teamId, @Valid @RequestBody Name input) {
        admin(teamId);
        var agent = new Agent(UUID.randomUUID().toString(), input.name().strip());
        teams.createAgent(teamId, agent);
        return agent;
    }

    @PostMapping("/{teamId}/tasks")
    @ResponseStatus(CREATED)
    public Task createTask(@PathVariable String teamId, @Valid @RequestBody NewTask input) {
        admin(teamId);
        if (!teams.hasAgent(teamId, input.agentId())) throw new ResponseStatusException(NOT_FOUND);
        var task = new Task(UUID.randomUUID().toString(), input.agentId(), input.name().strip());
        teams.createTask(teamId, task);
        return task;
    }

    // 所有者用管理接口找到尚未绑定、无法被 Agent 召回的资产。
    @GetMapping("/{teamId}/assets")
    public List<Asset> assets(@PathVariable String teamId) {
        return teams.ownedAssets(teamId, member(teamId));
    }

    @GetMapping("/{teamId}/assets/{id}")
    public Permissions permissions(@PathVariable String teamId, @PathVariable long id) {
        return new Permissions(owned(teamId, id), teams.grants(id), teams.bindings(id));
    }

    @PutMapping("/{teamId}/assets/{id}/visibility")
    @ResponseStatus(NO_CONTENT)
    public void visibility(@PathVariable String teamId, @PathVariable long id, @Valid @RequestBody Visibility input) {
        if (owned(teamId, id).equals(input.visibility())) return;
        teams.clearGrants(id);
        teams.setVisibility(id, input.visibility());
    }

    @PutMapping("/{teamId}/assets/{id}/grants/{userId}")
    @ResponseStatus(NO_CONTENT)
    public void grant(@PathVariable String teamId, @PathVariable long id, @PathVariable String userId) {
        if (!"restricted".equals(owned(teamId, id))) throw new ResponseStatusException(CONFLICT);
        if (teams.role(teamId, userId) == null) throw new ResponseStatusException(NOT_FOUND);
        if (!teams.grants(id).contains(userId)) teams.grant(teamId, id, userId);
    }

    @DeleteMapping("/{teamId}/assets/{id}/grants/{userId}")
    @ResponseStatus(NO_CONTENT)
    public void revoke(@PathVariable String teamId, @PathVariable long id, @PathVariable String userId) {
        if (!"restricted".equals(owned(teamId, id))) throw new ResponseStatusException(CONFLICT);
        teams.revoke(id, userId);
    }

    @PutMapping("/{teamId}/agents/{agentId}/assets/{id}")
    @ResponseStatus(NO_CONTENT)
    public void bind(@PathVariable String teamId, @PathVariable String agentId, @PathVariable long id) {
        owned(teamId, id);
        if (!teams.hasAgent(teamId, agentId)) throw new ResponseStatusException(NOT_FOUND);
        if (!teams.bindings(id).contains(agentId)) teams.bind(teamId, id, agentId);
    }

    @DeleteMapping("/{teamId}/agents/{agentId}/assets/{id}")
    @ResponseStatus(NO_CONTENT)
    public void unbind(@PathVariable String teamId, @PathVariable String agentId, @PathVariable long id) {
        owned(teamId, id);
        teams.unbind(id, agentId);
    }

    private String member(String teamId) {
        String user = keys.teamUser();
        if (teams.role(teamId, user) == null) throw new ResponseStatusException(NOT_FOUND);
        return user;
    }

    private String admin(String teamId) {
        String user = member(teamId);
        if (!"admin".equals(teams.role(teamId, user))) throw new ResponseStatusException(FORBIDDEN);
        return user;
    }

    private String owned(String teamId, long id) {
        String visibility = teams.ownedVisibility(teamId, member(teamId), id);
        if (visibility == null) throw new ResponseStatusException(NOT_FOUND);
        return visibility;
    }
}
