package com.br.user.event;

/**
 * 회원 도메인 Kafka 이벤트(EVT-11~13: user-logged-out, session-replaced, user-withdrawn) 패키지.
 */
public final class UserEvents {

    public static final String USER_LOGGED_OUT = "user-logged-out";
    public static final String SESSION_REPLACED = "session-replaced";
    public static final String USER_WITHDRAWN = "user-withdrawn";

    private UserEvents() {
    }

    static String deviceIdOrNull(String deviceId) {
        return deviceId == null || deviceId.isBlank() ? null : deviceId.strip();
    }
}
