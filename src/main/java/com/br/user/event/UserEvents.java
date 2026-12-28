package com.br.user.event;

/**
 * 회원 도메인 Kafka 이벤트(EVT-11~14)의 토픽 이름.
 */
public final class UserEvents {

    public static final String USER_LOGGED_OUT = "user-logged-out";
    public static final String SESSION_REPLACED = "session-replaced";
    public static final String USER_WITHDRAWN = "user-withdrawn";
    public static final String PIN_LOCKED = "pin-locked";

    private UserEvents() {
    }

    static String deviceIdOrNull(String deviceId) {
        return deviceId == null || deviceId.isBlank() ? null : deviceId.strip();
    }
}
