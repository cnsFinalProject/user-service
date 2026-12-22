package com.br.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.br.user.entity.IdentityVerificationPurpose;
import com.br.user.repository.VerificationTokenRepository.VerificationTokenPayload;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
@DisplayName("Valkey 본인인증 확인 토큰 및 Replay 차단 저장소 단위 테스트")
class VerificationTokenRepositoryTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-22T02:00:00Z");

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private JsonMapper jsonMapper;
    private VerificationTokenRepository repository;

    @BeforeEach
    void setUp() {
        jsonMapper = JsonMapper.builder().build();
        repository = new VerificationTokenRepository(stringRedisTemplate, jsonMapper);
    }

    @Test
    @DisplayName("포트원 인증 거래 ID는 SET NX로 1회만 선점할 수 있다")
    void 포트원_거래_ID를_1회_선점한다() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent("{identity}:used:iv_test01", "1", Duration.ofHours(24)))
            .thenReturn(true, false);

        assertThat(repository.claimIdentityVerificationId("iv_test01", Duration.ofHours(24))).isTrue();
        assertThat(repository.claimIdentityVerificationId("iv_test01", Duration.ofHours(24))).isFalse();
    }

    @Test
    @DisplayName("확인 토큰 발급 시 원문이 아닌 SHA-256 해시 키로 5분 TTL 저장한다")
    void 확인_토큰을_해시_키로_저장하고_원문을_반환한다() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);

        String rawToken = repository.issue(
            IdentityVerificationPurpose.FIND_LOGIN_ID,
            "ci-hash-1234",
            10L,
            FIXED_NOW,
            Duration.ofMinutes(5)
        );

        assertThat(rawToken).startsWith("vt_");
        String expectedKey = "{identity}:vtoken:" + VerificationTokenRepository.hashToken(rawToken);
        verify(valueOperations).set(eq(expectedKey), anyString(), eq(Duration.ofMinutes(5)));
    }

    @Test
    @DisplayName("확인 토큰 조회는 토큰을 소비하지 않고 페이로드를 복원한다")
    void 확인_토큰을_소비하지_않고_조회한다() {
        String rawToken = "vt_sample_token";
        String expectedKey = "{identity}:vtoken:" + VerificationTokenRepository.hashToken(rawToken);
        String json = jsonMapper.writeValueAsString(
            new VerificationTokenPayload(IdentityVerificationPurpose.RESET_PASSWORD, "ci-hash", 42L, FIXED_NOW)
        );
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(expectedKey)).thenReturn(json);

        Optional<VerificationTokenPayload> found = repository.find(rawToken);

        assertThat(found).isPresent();
        assertThat(found.get().purpose()).isEqualTo(IdentityVerificationPurpose.RESET_PASSWORD);
        assertThat(found.get().memberSn()).isEqualTo(42L);
    }

    @Test
    @DisplayName("확인 토큰 소비는 단일 Lua 스크립트로 용도 검증과 삭제를 원자 수행한다")
    void 확인_토큰을_Lua로_1회_원자_소비한다() {
        String rawToken = "vt_sample_token";
        String expectedKey = "{identity}:vtoken:" + VerificationTokenRepository.hashToken(rawToken);
        String json = jsonMapper.writeValueAsString(
            new VerificationTokenPayload(IdentityVerificationPurpose.FIND_LOGIN_ID, "ci-hash", 10L, FIXED_NOW)
        );
        when(stringRedisTemplate.execute(
            eq(VerificationTokenRepository.CONSUME_TOKEN_SCRIPT),
            eq(List.of(expectedKey)),
            eq("FIND_LOGIN_ID")
        )).thenReturn(json);

        Optional<VerificationTokenPayload> consumed = repository.consume(
            rawToken,
            IdentityVerificationPurpose.FIND_LOGIN_ID
        );

        assertThat(consumed).isPresent();
        assertThat(consumed.get().ciHash()).isEqualTo("ci-hash");
    }

    @Test
    @DisplayName("만료되었거나 용도가 다른 토큰은 소비 시 빈 Optional을 반환한다")
    void 용도_불일치_또는_만료_토큰은_소비에_실패한다() {
        String rawToken = "vt_expired_or_wrong";
        String expectedKey = "{identity}:vtoken:" + VerificationTokenRepository.hashToken(rawToken);
        when(stringRedisTemplate.execute(
            eq(VerificationTokenRepository.CONSUME_TOKEN_SCRIPT),
            eq(List.of(expectedKey)),
            eq("RESET_PASSWORD")
        )).thenReturn("");

        Optional<VerificationTokenPayload> consumed = repository.consume(
            rawToken,
            IdentityVerificationPurpose.RESET_PASSWORD
        );

        assertThat(consumed).isEmpty();
    }
}
