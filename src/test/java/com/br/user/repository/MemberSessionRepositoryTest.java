package com.br.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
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

@ExtendWith(MockitoExtension.class)
@DisplayName("Valkey 회원 세션 저장소 CAS 승격 단위 테스트")
class MemberSessionRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-12-22T08:00:00Z");

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private HashOperations<String, Object, Object> hashOperations;

    private MemberSessionRepository repository;

    @BeforeEach
    void setUp() {
        repository = new MemberSessionRepository(stringRedisTemplate);
    }

    @Test
    void 현재_세션의_sid와_tokenType이_ONBOARDING으로_일치하면_활성으로_판정한다() {
        when(stringRedisTemplate.opsForHash()).thenReturn(hashOperations);
        when(hashOperations.get("session:10", "sid")).thenReturn("sid-old");
        when(hashOperations.get("session:10", "tokenType")).thenReturn("ONBOARDING");

        assertThat(repository.isOnboardingSessionActive(10L, "sid-old")).isTrue();
        assertThat(repository.isOnboardingSessionActive(10L, "sid-other")).isFalse();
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
            eq(String.valueOf(expiresAt.toEpochMilli()))
        )).thenReturn(1L, 0L);

        assertThat(repository.promoteOnboardingToUser(10L, "sid-old", "sid-new", "rt-hash-new", expiresAt, NOW))
            .isTrue();
        assertThat(repository.promoteOnboardingToUser(10L, "sid-old", "sid-new", "rt-hash-new", expiresAt, NOW))
            .isFalse();
    }
}
