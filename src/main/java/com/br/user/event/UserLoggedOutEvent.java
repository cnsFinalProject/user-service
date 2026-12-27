package com.br.user.event;

public record UserLoggedOutEvent(Long userId, String deviceId, String sessionId) {
}
