package com.br.common.web;

/**
 * gateway가 토큰을 확인한 뒤 서비스로 넘기는 헤더 이름.
 * 밖에서 온 같은 이름의 헤더는 gateway가 지우므로 서비스는 이 값을 믿고 쓴다.
 */
public final class GatewayHeaders {

    /** 토큰의 sub. ONBOARDING, USER, ADMIN 토큰일 때 */
    public static final String USER_ID = "X-User-Id";
    /** USER 또는 ADMIN */
    public static final String USER_ROLE = "X-User-Role";
    /** 토큰에 sid가 있을 때 */
    public static final String SESSION_ID = "X-Session-Id";
    /** 가입 중 SIGNUP 토큰의 sub. user-service만 쓴다 */
    public static final String SIGNUP_ID = "X-Signup-Id";
    /** 앱이 보낸 값 그대로. 항상 */
    public static final String DEVICE_ID = "X-Device-Id";
    /** gateway가 요청마다 만든 값. 항상 */
    public static final String TRACE_ID = "X-Trace-Id";

    private GatewayHeaders() {
    }
}
