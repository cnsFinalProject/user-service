package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.LoginResponse;
import com.br.user.dto.TokenRefreshRequest;
import com.br.user.dto.TokenRefreshResponse;
import com.br.user.entity.Member;
import com.br.user.entity.MemberStatus;
import com.br.user.event.SessionReplacedEventPublisher;
import com.br.user.event.UserLoggedOutEventPublisher;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.repository.MemberSessionRepository.SessionSnapshot;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * WBS 3.2.10 단일 기기 로그인 연계 검증 (Gateway SecurityConfig · SessionCheck 규격 시뮬레이션 ↔ User 세션 계약 단위 검증).
 *
 * <p>실제 Gateway 네트워크 호출이 아닌 {@code gateway-service} {@code SessionCheck} 판정 규격을 단위 테스트로 재현해,
 * Docker 없이도 실제 RS256 JWT 발급·서명 검증, 단일 기기 세션 교체, Refresh Token 회전·교체 차단(SESSION_REPLACED),
 * 구 세션 늦은 로그아웃 방어, ONBOARDING→USER 승격 계약을 검증한다.
 * 실제 Valkey Lua CAS·분산 락 경합은 {@code MemberSessionConcurrencyTest} 및 {@code SingleDeviceLoginIntegrationTest}에서 검증한다.
 */
@DisplayName("WBS 3.2.10 단일 기기 로그인 Gateway 규격 시뮬레이션 ↔ User 계약 단위 검증")
class SingleDeviceSessionContractTest {

    private static final Instant NOW = Instant.parse("2026-12-30T01:00:00Z");
    private static final long MEMBER_SN = 77L;

    private static RSAPrivateKey privateKey;
    private static RSAPublicKey publicKey;

    private MemberRepository memberRepository;
    private MemberSessionRepository sessionRepository;
    private LoginPersistenceService loginPersistenceService;
    private JwtTokenIssuer jwtTokenIssuer;
    private LoginSessionService loginSessionService;
    private TokenRefreshService tokenRefreshService;
    private LogoutService logoutService;

    private Map<Long, StoredSession> store;
    private List<ReplacedRecord> replacedEvents;
    private List<LoggedOutRecord> loggedOutEvents;
    private Member currentMember;

    @BeforeAll
    static void 키쌍을_준비한다() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        privateKey = (RSAPrivateKey) pair.getPrivate();
        publicKey = (RSAPublicKey) pair.getPublic();
    }

    @BeforeEach
    void 환경을_초기화한다() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        store = new ConcurrentHashMap<>();
        replacedEvents = new ArrayList<>();
        loggedOutEvents = new ArrayList<>();
        currentMember = buildMember(MEMBER_SN, MemberStatus.ACTIVE, NOW.minus(Duration.ofDays(2)));

        memberRepository = mock(MemberRepository.class);
        when(memberRepository.findById(MEMBER_SN)).thenAnswer(inv -> Optional.of(currentMember));

        loginPersistenceService = mock(LoginPersistenceService.class);
        jwtTokenIssuer = new JwtTokenIssuer(privateKey, clock);
        sessionRepository = createInMemorySessionRepositoryMock();

        SessionReplacedEventPublisher replacedPublisher = (memberSn, prevSid, newSid, prevDevice, newDevice, at) ->
            replacedEvents.add(new ReplacedRecord(memberSn, prevSid, newSid, prevDevice, newDevice));
        UserLoggedOutEventPublisher loggedOutPublisher = (memberSn, sid, deviceId, at) ->
            loggedOutEvents.add(new LoggedOutRecord(memberSn, sid, deviceId));

        loginSessionService = new LoginSessionService(
            memberRepository, sessionRepository, loginPersistenceService, jwtTokenIssuer, replacedPublisher, clock
        );
        tokenRefreshService = new TokenRefreshService(jwtTokenIssuer, memberRepository, sessionRepository, clock);
        logoutService = new LogoutService(sessionRepository, loggedOutPublisher, clock);
    }

    @Test
    void A기기_로그인_후_B기기_로그인시_Gateway_세션_계약이_갱신되고_A기기_토큰과_늦은_로그아웃을_차단한다() throws Exception {
        // 1. A기기 로그인
        LoginResponse loginA = loginSessionService.issueSession(MEMBER_SN, 101L, "device-a", true);
        assertThat(loginA.replacedOtherDevice()).isFalse();
        assertThat(replacedEvents).isEmpty();

        JWTClaimsSet claimsA = parseAndVerifyAccessToken(loginA.tokens().accessToken());
        String sidA = claimsA.getStringClaim("sid");
        assertGatewayContract(claimsA, "USER", MEMBER_SN);
        assertThat(simulateGatewaySessionCheck(claimsA)).isEqualTo(GatewayResult.ALLOW);

        // 2. B기기 로그인(예: 카카오 로그인 등 다른 기기/수단)
        LoginResponse loginB = loginSessionService.issueSession(MEMBER_SN, 102L, "device-b", false);
        assertThat(loginB.replacedOtherDevice()).isTrue();
        assertThat(replacedEvents).hasSize(1);

        JWTClaimsSet claimsB = parseAndVerifyAccessToken(loginB.tokens().accessToken());
        String sidB = claimsB.getStringClaim("sid");
        assertThat(sidB).isNotEqualTo(sidA);
        assertGatewayContract(claimsB, "USER", MEMBER_SN);
        assertThat(replacedEvents.getFirst())
            .isEqualTo(new ReplacedRecord(MEMBER_SN, sidA, sidB, "device-a", "device-b"));

        // 3. Gateway SessionCheck 시뮬레이션: A기기 Access는 SESSION_REPLACED, B기기 Access는 통과
        assertThat(simulateGatewaySessionCheck(claimsA)).isEqualTo(GatewayResult.SESSION_REPLACED);
        assertThat(simulateGatewaySessionCheck(claimsB)).isEqualTo(GatewayResult.ALLOW);

        // 4. A기기 Refresh Token 재발급 시도 -> 401 SESSION_REPLACED
        assertThatExceptionOfType(BusinessException.class)
            .isThrownBy(() -> tokenRefreshService.refresh(new TokenRefreshRequest(loginA.tokens().refreshToken())))
            .satisfies(e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.SESSION_REPLACED));

        // 5. A기기 늦은 로그아웃 -> B기기 세션 유지 및 EVT-11 미발행
        logoutService.logout(MEMBER_SN, sidA, "device-a");
        assertThat(loggedOutEvents).isEmpty();
        assertThat(simulateGatewaySessionCheck(claimsB)).isEqualTo(GatewayResult.ALLOW);

        // 6. B기기 Refresh Token 정상 회전 (sidB 유지 + 새 Refresh Token 발급 + 구 Refresh Token 재사용 차단)
        String initialRefreshB = loginB.tokens().refreshToken();
        TokenRefreshResponse refreshedB = tokenRefreshService.refresh(new TokenRefreshRequest(initialRefreshB));
        String rotatedRefreshB = refreshedB.tokens().refreshToken();
        assertThat(rotatedRefreshB).isNotEqualTo(initialRefreshB);

        JWTClaimsSet refreshedClaimsB = parseAndVerifyAccessToken(refreshedB.tokens().accessToken());
        assertThat(refreshedClaimsB.getStringClaim("sid")).isEqualTo(sidB);
        assertThat(simulateGatewaySessionCheck(refreshedClaimsB)).isEqualTo(GatewayResult.ALLOW);

        // 회전 직후 이전 Refresh Token 재사용 -> 401 UNAUTHENTICATED
        assertThatExceptionOfType(BusinessException.class)
            .isThrownBy(() -> tokenRefreshService.refresh(new TokenRefreshRequest(initialRefreshB)))
            .satisfies(e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.UNAUTHENTICATED));

        // 새로 발급된 Refresh Token으로 추가 재발급 성공
        TokenRefreshResponse secondRefreshedB = tokenRefreshService.refresh(new TokenRefreshRequest(rotatedRefreshB));
        assertThat(secondRefreshedB.tokens().refreshToken()).isNotEqualTo(rotatedRefreshB);
        assertThat(parseAndVerifyAccessToken(secondRefreshedB.tokens().accessToken()).getStringClaim("sid"))
            .isEqualTo(sidB);
    }

    @Test
    void 동일_기기_재로그인시_EVT_12는_미발행되지만_새_sid로_교체되어_이전_토큰은_차단된다() throws Exception {
        LoginResponse first = loginSessionService.issueSession(MEMBER_SN, 101L, "device-a", true);
        LoginResponse second = loginSessionService.issueSession(MEMBER_SN, 101L, "device-a", true);

        assertThat(second.replacedOtherDevice()).isFalse();
        assertThat(replacedEvents).isEmpty();

        JWTClaimsSet firstClaims = parseAndVerifyAccessToken(first.tokens().accessToken());
        JWTClaimsSet secondClaims = parseAndVerifyAccessToken(second.tokens().accessToken());
        assertThat(secondClaims.getStringClaim("sid")).isNotEqualTo(firstClaims.getStringClaim("sid"));
        assertThat(simulateGatewaySessionCheck(firstClaims)).isEqualTo(GatewayResult.SESSION_REPLACED);
        assertThat(simulateGatewaySessionCheck(secondClaims)).isEqualTo(GatewayResult.ALLOW);

        assertThatExceptionOfType(BusinessException.class)
            .isThrownBy(() -> tokenRefreshService.refresh(new TokenRefreshRequest(first.tokens().refreshToken())))
            .satisfies(e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.SESSION_REPLACED));
    }

    @Test
    void ONBOARDING_다른_기기_교체_및_USER_승격_후_이전_ONBOARDING_토큰은_UNAUTHENTICATED로_거절된다() throws Exception {
        currentMember = buildMember(MEMBER_SN, MemberStatus.PENDING, NOW.minus(Duration.ofDays(1)));

        // 1. A기기 ONBOARDING 로그인
        LoginResponse onbA = loginSessionService.issueSession(MEMBER_SN, 101L, "device-a", true);
        JWTClaimsSet onbClaimsA = parseAndVerifyAccessToken(onbA.tokens().accessToken());
        assertGatewayContract(onbClaimsA, "ONBOARDING", MEMBER_SN);
        assertThat(simulateGatewaySessionCheck(onbClaimsA)).isEqualTo(GatewayResult.ALLOW);

        // 2. B기기 ONBOARDING 로그인 -> 교체 및 EVT-12 발행
        LoginResponse onbB = loginSessionService.issueSession(MEMBER_SN, 101L, "device-b", true);
        assertThat(onbB.replacedOtherDevice()).isTrue();
        assertThat(replacedEvents).hasSize(1);

        JWTClaimsSet onbClaimsB = parseAndVerifyAccessToken(onbB.tokens().accessToken());
        assertThat(simulateGatewaySessionCheck(onbClaimsA)).isEqualTo(GatewayResult.SESSION_REPLACED);
        assertThat(simulateGatewaySessionCheck(onbClaimsB)).isEqualTo(GatewayResult.ALLOW);

        assertThatExceptionOfType(BusinessException.class)
            .isThrownBy(() -> tokenRefreshService.refresh(new TokenRefreshRequest(onbA.tokens().refreshToken())))
            .satisfies(e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.SESSION_REPLACED));

        // 3. B기기 가입 완료로 USER 승격 -> 이전 ONBOARDING Access/Refresh는 SESSION_REPLACED가 아닌 UNAUTHENTICATED
        currentMember = buildMember(MEMBER_SN, MemberStatus.ACTIVE, NOW.minus(Duration.ofDays(1)));
        store.put(MEMBER_SN, new StoredSession("sid-user-promoted", "hash-user", "USER", "device-b"));

        assertThat(simulateGatewaySessionCheck(onbClaimsB)).isEqualTo(GatewayResult.UNAUTHENTICATED);
        assertThatExceptionOfType(BusinessException.class)
            .isThrownBy(() -> tokenRefreshService.refresh(new TokenRefreshRequest(onbB.tokens().refreshToken())))
            .satisfies(e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.UNAUTHENTICATED));
    }

    @Test
    void 현재_세션_로그아웃_후_Gateway와_Refresh_모두_UNAUTHENTICATED로_차단된다() throws Exception {
        LoginResponse login = loginSessionService.issueSession(MEMBER_SN, 101L, "device-a", true);
        JWTClaimsSet claims = parseAndVerifyAccessToken(login.tokens().accessToken());
        String sid = claims.getStringClaim("sid");

        logoutService.logout(MEMBER_SN, sid, "device-a");

        assertThat(loggedOutEvents).containsExactly(new LoggedOutRecord(MEMBER_SN, sid, "device-a"));
        assertThat(simulateGatewaySessionCheck(claims)).isEqualTo(GatewayResult.UNAUTHENTICATED);
        assertThatExceptionOfType(BusinessException.class)
            .isThrownBy(() -> tokenRefreshService.refresh(new TokenRefreshRequest(login.tokens().refreshToken())))
            .satisfies(e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.UNAUTHENTICATED));
    }

    private JWTClaimsSet parseAndVerifyAccessToken(String accessToken) throws Exception {
        SignedJWT jwt = SignedJWT.parse(accessToken);
        assertThat(jwt.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.RS256);
        assertThat(jwt.verify(new RSASSAVerifier(publicKey))).isTrue();
        return jwt.getJWTClaimsSet();
    }

    private void assertGatewayContract(JWTClaimsSet claims, String expectedTyp, long expectedMemberSn) throws Exception {
        assertThat(claims.getIssuer()).isEqualTo("baroborrow-user");
        assertThat(claims.getSubject()).isEqualTo(String.valueOf(expectedMemberSn));
        assertThat(claims.getStringClaim("typ")).isEqualTo(expectedTyp);
        assertThat(claims.getStringClaim("sid")).isNotBlank();
        assertThat(claims.getExpirationTime().toInstant()).isAfter(NOW);
    }

    /** gateway-service SessionCheck.verify(Jwt)의 판정 계약을 그대로 재현한다. */
    private GatewayResult simulateGatewaySessionCheck(JWTClaimsSet claims) throws Exception {
        String typ = claims.getStringClaim("typ");
        String sid = claims.getStringClaim("sid");
        long memberSn = Long.parseLong(claims.getSubject());
        if (sid == null || sid.isBlank()) {
            return GatewayResult.UNAUTHENTICATED;
        }
        StoredSession current = store.get(memberSn);
        if (current == null || current.sid() == null || current.sid().isBlank()) {
            return GatewayResult.UNAUTHENTICATED;
        }
        if (current.tokenType() != null && !current.tokenType().isBlank() && !current.tokenType().equals(typ)) {
            return GatewayResult.UNAUTHENTICATED;
        }
        return current.sid().equals(sid) ? GatewayResult.ALLOW : GatewayResult.SESSION_REPLACED;
    }

    private MemberSessionRepository createInMemorySessionRepositoryMock() {
        MemberSessionRepository repo = mock(MemberSessionRepository.class);
        when(repo.acquireMemberLifecycleLock(anyLong(), anyString(), any())).thenReturn(true);
        when(repo.isMemberLifecycleLockHeldBy(anyLong(), anyString())).thenReturn(true);
        when(repo.releaseMemberLifecycleLock(anyLong(), anyString())).thenReturn(true);

        when(repo.findSession(anyLong())).thenAnswer(inv -> {
            StoredSession s = store.get(inv.getArgument(0, Long.class));
            return s == null ? Optional.empty() : Optional.of(new SessionSnapshot(s.sid(), s.tokenType(), s.deviceId()));
        });

        when(repo.replaceSessionCas(anyLong(), any(), anyString(), anyString(), anyString(), any(), any(), any()))
            .thenAnswer(inv -> {
                long memberSn = inv.getArgument(0);
                String expectedPrevSid = inv.getArgument(1) == null ? "" : inv.getArgument(1);
                String newSid = inv.getArgument(2);
                String newHash = inv.getArgument(3);
                String newType = inv.getArgument(4);
                String newDeviceId = MemberSessionRepository.normalizeDeviceId(inv.getArgument(5));
                StoredSession current = store.get(memberSn);
                String curSid = current == null ? "" : current.sid();
                String curType = current == null ? "" : current.tokenType();
                if (!curSid.equals(expectedPrevSid)) {
                    return 0L;
                }
                if ("ONBOARDING".equals(newType) && "USER".equals(curType)) {
                    return -1L;
                }
                store.put(memberSn, new StoredSession(newSid, newHash, newType, newDeviceId));
                return 1L;
            });

        when(repo.rotateRefreshTokenCas(anyLong(), anyString(), anyString(), anyString(), anyString(), any()))
            .thenAnswer(inv -> {
                long memberSn = inv.getArgument(0);
                String expectedSid = inv.getArgument(1);
                String expectedOldHash = inv.getArgument(2);
                String expectedType = inv.getArgument(3);
                String newHash = inv.getArgument(4);
                StoredSession current = store.get(memberSn);
                if (current == null || current.sid().isBlank()) {
                    return 0L;
                }
                if (!current.tokenType().equals(expectedType)) {
                    return -1L;
                }
                if (!current.sid().equals(expectedSid)) {
                    return -2L;
                }
                if (!current.refreshTokenHash().equals(expectedOldHash)) {
                    return -3L;
                }
                store.put(memberSn, new StoredSession(current.sid(), newHash, current.tokenType(), current.deviceId()));
                return 1L;
            });

        when(repo.deleteSessionIfSidMatches(anyLong(), anyString())).thenAnswer(inv -> {
            long memberSn = inv.getArgument(0);
            String expectedSid = inv.getArgument(1);
            StoredSession current = store.get(memberSn);
            if (current != null && current.sid().equals(expectedSid)) {
                store.remove(memberSn);
                return true;
            }
            return false;
        });

        return repo;
    }

    private static Member buildMember(Long sn, MemberStatus status, Instant crtDt) {
        Member member = Member.builder()
            .sttsCd(status)
            .crtDt(crtDt)
            .mdfcnDt(crtDt)
            .build();
        ReflectionTestUtils.setField(member, "sn", sn);
        return member;
    }

    private enum GatewayResult {
        ALLOW,
        SESSION_REPLACED,
        UNAUTHENTICATED
    }

    private record StoredSession(String sid, String refreshTokenHash, String tokenType, String deviceId) {
    }

    private record ReplacedRecord(long memberSn, String oldSid, String newSid, String oldDeviceId, String newDeviceId) {
    }

    private record LoggedOutRecord(long memberSn, String sid, String deviceId) {
    }
}
