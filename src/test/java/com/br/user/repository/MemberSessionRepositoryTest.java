package com.br.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

@ExtendWith(MockitoExtension.class)
@DisplayName("Valkey 회원 세션 저장소 CAS 승격 및 생애주기 락 단위 테스트")
class MemberSessionRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-12-22T08:00:00Z");

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private HashOperations<String, Object, Object> hashOperations;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private MemberSessionRepository repository;

    @BeforeEach
    void setUp() {
        repository = new MemberSessionRepository(stringRedisTemplate);
    }

    @Test
    void 토큰_회전은_회원_세션_키와_예상값_및_절대_만료_시각을_스크립트에_전달한다() {
        Instant expiresAt = NOW.plus(Duration.ofDays(14));
        when(stringRedisTemplate.execute(
            MemberSessionRepository.ROTATE_REFRESH_TOKEN_CAS_SCRIPT,
            List.of("session:10"), "sid", "old-hash", "USER", "new-hash", String.valueOf(expiresAt.toEpochMilli())
        )).thenReturn(1L, -2L, -3L);

        assertThat(repository.rotateRefreshTokenCas(10L, "sid", "old-hash", "USER", "new-hash", expiresAt)).isEqualTo(1L);
        assertThat(repository.rotateRefreshTokenCas(10L, "sid", "old-hash", "USER", "new-hash", expiresAt)).isEqualTo(-2L);
        assertThat(repository.rotateRefreshTokenCas(10L, "sid", "old-hash", "USER", "new-hash", expiresAt)).isEqualTo(-3L);
    }

    @Test
    void 로그아웃은_회원_세션_키와_예상_sid로_조건부_삭제한다() {
        when(stringRedisTemplate.execute(
            MemberSessionRepository.DELETE_SESSION_IF_SID_MATCHES_SCRIPT, List.of("session:10"), "sid"
        )).thenReturn(1L, 0L);

        assertThat(repository.deleteSessionIfSidMatches(10L, "sid")).isTrue();
        assertThat(repository.deleteSessionIfSidMatches(10L, "sid")).isFalse();
    }

    @Test
    void 회원_세션_전체_삭제는_기존_스냅샷을_반환하고_없으면_빈_값을_반환한다() {
        when(stringRedisTemplate.execute(
            MemberSessionRepository.DELETE_SESSION_AND_RETURN_SNAPSHOT_SCRIPT, List.of("session:10")
        )).thenReturn(List.of("sid-1", "USER", "dev-1"), List.of());

        assertThat(repository.deleteSession(10L))
            .contains(new MemberSessionRepository.SessionSnapshot("sid-1", "USER", "dev-1"));
        assertThat(repository.deleteSession(10L)).isEmpty();
    }

    @Test
    void 예상_sid가_공백이면_Valkey를_호출하지_않는다() {
        assertThat(repository.deleteSessionIfSidMatches(10L, " ")).isFalse();
        verifyNoInteractions(stringRedisTemplate);
    }

    @Test
    void 현재_세션의_sid와_tokenType을_HMGET으로_원자_조회해_ONBOARDING_활성_여부를_판정한다() {
        when(stringRedisTemplate.opsForHash()).thenReturn(hashOperations);
        when(hashOperations.multiGet("session:10", List.of("sid", "tokenType")))
            .thenReturn(List.of("sid-old", "ONBOARDING"));

        assertThat(repository.isOnboardingSessionActive(10L, "sid-old")).isTrue();
        assertThat(repository.isOnboardingSessionActive(10L, "sid-other")).isFalse();
    }

    @Test
    void 기존_USER_세션이_있으면_ONBOARDING_저장_Lua가_덮어쓰지_않고_false를_반환한다() {
        Instant expiresAt = NOW.plus(Duration.ofDays(7));
        when(stringRedisTemplate.execute(
            eq(MemberSessionRepository.SAVE_ONBOARDING_IF_NOT_USER_SCRIPT),
            eq(List.of("session:10")),
            eq("sid-onb"),
            eq("rt-hash-onb"),
            eq(String.valueOf(expiresAt.toEpochMilli())),
            eq("")
        )).thenReturn(1L, 0L);

        assertThat(repository.saveOnboardingSessionIfNotUser(10L, "sid-onb", "rt-hash-onb", expiresAt, NOW))
            .isTrue();
        assertThat(repository.saveOnboardingSessionIfNotUser(10L, "sid-onb", "rt-hash-onb", expiresAt, NOW))
            .isFalse();
    }

    @Test
    void 기존_ONBOARDING_sid가_일치할_때만_USER_세션으로_원자_승격한다() {
        Instant expiresAt = NOW.plus(Duration.ofDays(14));
        when(stringRedisTemplate.execute(
            eq(MemberSessionRepository.PROMOTE_ONBOARDING_TO_USER_SCRIPT),
            eq(List.of("session:10")),
            eq("sid-old"),
            eq("sid-new"),
            eq("rt-hash-new"),
            eq(String.valueOf(expiresAt.toEpochMilli())),
            eq("")
        )).thenReturn(1L, 0L);

        assertThat(repository.promoteOnboardingToUser(10L, "sid-old", "sid-new", "rt-hash-new", expiresAt, NOW))
            .isTrue();
        assertThat(repository.promoteOnboardingToUser(10L, "sid-old", "sid-new", "rt-hash-new", expiresAt, NOW))
            .isFalse();
    }

    @Test
    void 회원_생애주기_분산_락은_토큰_기반으로_획득_확인_해제한다() {
        Duration ttl = Duration.ofSeconds(15);
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent("member:lifecycle:lock:10", "tok-1", ttl)).thenReturn(true, false);
        when(valueOperations.get("member:lifecycle:lock:10")).thenReturn("tok-1");
        when(stringRedisTemplate.execute(
            eq(MemberSessionRepository.RELEASE_MEMBER_LIFECYCLE_LOCK_SCRIPT),
            eq(List.of("member:lifecycle:lock:10")),
            eq("tok-1")
        )).thenReturn(1L, 0L);

        assertThat(repository.acquireMemberLifecycleLock(10L, "tok-1", ttl)).isTrue();
        assertThat(repository.acquireMemberLifecycleLock(10L, "tok-1", ttl)).isFalse();
        assertThat(repository.isMemberLifecycleLockHeldBy(10L, "tok-1")).isTrue();
        assertThat(repository.isMemberLifecycleLockHeldBy(10L, "tok-other")).isFalse();
        assertThat(repository.releaseMemberLifecycleLock(10L, "tok-1")).isTrue();
        assertThat(repository.releaseMemberLifecycleLock(10L, "tok-1")).isFalse();
    }

    @Test
    void 현재_세션_스냅샷을_HMGET으로_원자_조회한다() {
        when(stringRedisTemplate.opsForHash()).thenReturn(hashOperations);
        when(hashOperations.multiGet("session:10", List.of("sid", "tokenType", "deviceId")))
            .thenReturn(List.of("sid-1", "USER", "dev-a"));

        var snapshot = repository.findSession(10L);

        assertThat(snapshot).isPresent();
        assertThat(snapshot.get().sid()).isEqualTo("sid-1");
        assertThat(snapshot.get().tokenType()).isEqualTo("USER");
        assertThat(snapshot.get().deviceId()).isEqualTo("dev-a");
    }

    @Test
    void 로그인_세션_조건부_교체_Lua는_예상_이전_sid와_deviceId를_전달해_결과를_반환한다() {
        Instant expiresAt = NOW.plus(Duration.ofDays(14));
        when(stringRedisTemplate.execute(
            eq(MemberSessionRepository.REPLACE_SESSION_CAS_SCRIPT),
            eq(List.of("session:10")),
            eq("sid-prev"),
            eq("sid-new"),
            eq("rt-hash-new"),
            eq("USER"),
            eq("dev-b"),
            eq(String.valueOf(expiresAt.toEpochMilli()))
        )).thenReturn(1L, 0L, -1L);

        assertThat(repository.replaceSessionCas(10L, "sid-prev", "sid-new", "rt-hash-new", "USER", "dev-b", expiresAt, NOW))
            .isEqualTo(1L);
        assertThat(repository.replaceSessionCas(10L, "sid-prev", "sid-new", "rt-hash-new", "USER", "dev-b", expiresAt, NOW))
            .isEqualTo(0L);
        assertThat(repository.replaceSessionCas(10L, "sid-prev", "sid-new", "rt-hash-new", "USER", "dev-b", expiresAt, NOW))
            .isEqualTo(-1L);
    }

    @Test
    void 기기_ID_정규화는_128자_절단_후_끝_공백을_제거해_반복_적용해도_동일한_값을_반환한다() {
        String raw = "a".repeat(127) + " b";
        String once = MemberSessionRepository.normalizeDeviceId(raw);
        String twice = MemberSessionRepository.normalizeDeviceId(once);

        assertThat(once).isEqualTo("a".repeat(127));
        assertThat(twice).isEqualTo(once);
    }
}
