package com.example.agentmemory.service;

import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class UserKeys {
    private final Map<String, String> users = new HashMap<>();
    private final HttpServletRequest request;

    public UserKeys(@Value("${memory.user-keys:}") String keys, HttpServletRequest request) {
        this.request = request;
        if (keys.isEmpty()) return;
        for (String entry : keys.split(",", -1)) {
            String[] pair = entry.strip().split("=", 2);
            if (pair.length != 2 || !pair[0].matches("[a-z0-9_-]{1,64}") || !pair[1].matches("[!-~]{16,256}")
                    || users.containsValue(pair[0]) || users.putIfAbsent(pair[1], pair[0]) != null) {
                throw new IllegalArgumentException("Invalid or duplicate MEMORY_USER_KEYS entry");
            }
        }
    }

    // null 只表示未配置任何密钥的旧单机空间，绝不能匹配团队会话。
    public String current() {
        var headers = request.getHeaders("X-User-Key");
        if (!headers.hasMoreElements() && users.isEmpty()) return null;
        String user = headers.hasMoreElements() ? users.get(headers.nextElement()) : null;
        if (user == null || headers.hasMoreElements()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return user;
    }

    public String teamUser() {
        String user = current();
        if (user == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return user;
    }

    public boolean registered(String userId) {
        return users.containsValue(userId);
    }
}
