package com.br.common.auth;

/**
 * gateway 헤더에서 꺼낸 로그인 사용자.
 * 당사자인지, 지금 단계에서 할 수 있는지는 각 서비스가 DB로 따로 확인한다(NOT_PARTY, INVALID_STATE).
 *
 * @param userId    X-User-Id
 * @param role      X-User-Role
 * @param sessionId X-Session-Id, 없으면 null
 * @param deviceId  X-Device-Id, 없으면 null
 */
public record AuthUser(long userId, UserRole role, String sessionId, String deviceId) {

    public boolean isAdmin() {
        return role == UserRole.ADMIN;
    }
}
