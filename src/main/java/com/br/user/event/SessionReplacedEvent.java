package com.br.user.event;

public record SessionReplacedEvent(Long userId, String oldDeviceId, String oldSessionId, String newDeviceId) {
}
