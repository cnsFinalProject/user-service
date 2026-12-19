package com.br.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
@DisplayName("Valkey 회원가입 임시 예약 저장소 단위 테스트")
class SignupReservationRepositoryTest {

    private static final Duration TTL = Duration.ofMinutes(30);
    private static final Instant EXPIRES_AT = Instant.parse("2026-12-18T06:30:00Z");

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private JsonMapper jsonMapper;
    private SignupReservationRepository repository;

    @BeforeEach
    void setUp() {
        jsonMapper = JsonMapper.builder().build();
        repository = new SignupReservationRepository(stringRedisTemplate, jsonMapper);
    }

    @Test
    void 예약_성공_시_상세_JSON과_TTL을_단일_SET으로_저장하고_별도_expire를_호출하지_않는다() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent("signup:login-id:baro2026", "signup-1", TTL)).thenReturn(true);

        boolean reserved = repository.reserveSignup(
            "signup-1",
            "baro2026",
            "$2a$10$hash",
            "sha256-refresh",
            EXPIRES_AT,
            TTL
        );

        assertThat(reserved).isTrue();

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(eq("signup:req:signup-1"), payloadCaptor.capture(), eq(TTL));
        verify(stringRedisTemplate, never()).expire(anyString(), any(Duration.class));

        JsonNode saved = jsonMapper.readTree(payloadCaptor.getValue());
        assertThat(saved.get("loginId").asString()).isEqualTo("baro2026");
        assertThat(saved.get("passwordHash").asString()).isEqualTo("$2a$10$hash");
        assertThat(saved.get("refreshTokenHash").asString()).isEqualTo("sha256-refresh");
        assertThat(saved.get("expiresAt").asString()).isEqualTo(EXPIRES_AT.toString());
    }

    @Test
    void 이미_다른_요청이_아이디를_선점_중이면_상세_저장_없이_false를_반환한다() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent("signup:login-id:baro2026", "signup-2", TTL)).thenReturn(false);

        boolean reserved = repository.reserveSignup(
            "signup-2",
            "baro2026",
            "$2a$10$hash",
            "sha256-refresh",
            EXPIRES_AT,
            TTL
        );

        assertThat(reserved).isFalse();
        verify(valueOperations, never()).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    void 상세_저장_실패_시_소유자_일치_조건부_Lua_스크립트로만_아이디_점유를_회수한다() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent("signup:login-id:baro2026", "signup-1", TTL)).thenReturn(true);
        doThrow(new RedisConnectionFailureException("valkey timeout"))
            .when(valueOperations)
            .set(eq("signup:req:signup-1"), anyString(), eq(TTL));

        assertThatThrownBy(() -> repository.reserveSignup(
            "signup-1",
            "baro2026",
            "$2a$10$hash",
            "sha256-refresh",
            EXPIRES_AT,
            TTL
        )).isInstanceOf(RedisConnectionFailureException.class);

        verify(stringRedisTemplate, never()).delete(anyString());
        verify(stringRedisTemplate).execute(
            SignupReservationRepository.RELEASE_LOGIN_ID_SCRIPT,
            List.of("signup:login-id:baro2026"),
            "signup-1"
        );
        assertThat(SignupReservationRepository.RELEASE_LOGIN_ID_SCRIPT.getScriptAsString())
            .contains("redis.call('get', KEYS[1]) == ARGV[1]")
            .contains("redis.call('del', KEYS[1])");
    }

    @Test
    void 상세_저장_실패_후_롤백까지_실패해도_원래_예외를_그대로_전파한다() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent("signup:login-id:baro2026", "signup-1", TTL)).thenReturn(true);
        RedisConnectionFailureException primary = new RedisConnectionFailureException("primary failure");
        RedisConnectionFailureException cleanup = new RedisConnectionFailureException("cleanup failure");
        doThrow(primary).when(valueOperations).set(eq("signup:req:signup-1"), anyString(), eq(TTL));
        doThrow(cleanup).when(stringRedisTemplate).execute(
            SignupReservationRepository.RELEASE_LOGIN_ID_SCRIPT,
            List.of("signup:login-id:baro2026"),
            "signup-1"
        );

        assertThatThrownBy(() -> repository.reserveSignup(
            "signup-1",
            "baro2026",
            "$2a$10$hash",
            "sha256-refresh",
            EXPIRES_AT,
            TTL
        ))
            .isSameAs(primary)
            .satisfies(ex -> assertThat(ex.getSuppressed()).containsExactly(cleanup));
    }
}
