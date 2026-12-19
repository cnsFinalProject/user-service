package com.br.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.br.user.entity.TermsCode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
@DisplayName("Valkey 회원가입 임시 예약 저장소 단위 테스트")
class SignupReservationRepositoryTest {

    private static final Duration TTL = Duration.ofMinutes(30);
    private static final Instant EXPIRES_AT = Instant.parse("2026-12-18T06:30:00Z");

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    private JsonMapper jsonMapper;
    private SignupReservationRepository repository;

    @BeforeEach
    void setUp() {
        jsonMapper = JsonMapper.builder().build();
        repository = new SignupReservationRepository(stringRedisTemplate, jsonMapper);
    }

    @Test
    void 예약_성공_시_동일_해시_태그_두_키를_단일_Lua_스크립트로_원자_저장한다() {
        when(stringRedisTemplate.execute(
            eq(SignupReservationRepository.RESERVE_SIGNUP_SCRIPT),
            eq(List.of("{signup}:login-id:baro2026", "{signup}:req:signup-1")),
            eq("signup-1"),
            any(),
            eq("1800000")
        )).thenReturn(1L);

        boolean reserved = repository.reserveSignup(
            "signup-1",
            "baro2026",
            "$2a$10$hash",
            "sha256-refresh",
            EXPIRES_AT,
            TTL
        );

        assertThat(reserved).isTrue();

        ArgumentCaptor<Object> payloadCaptor = ArgumentCaptor.forClass(Object.class);
        verify(stringRedisTemplate).execute(
            eq(SignupReservationRepository.RESERVE_SIGNUP_SCRIPT),
            eq(List.of("{signup}:login-id:baro2026", "{signup}:req:signup-1")),
            eq("signup-1"),
            payloadCaptor.capture(),
            eq("1800000")
        );
        verify(stringRedisTemplate, never()).opsForValue();
        verify(stringRedisTemplate, never()).opsForHash();
        verify(stringRedisTemplate, never()).expire(any(), any(Duration.class));

        JsonNode saved = jsonMapper.readTree((String) payloadCaptor.getValue());
        assertThat(saved.get("loginId").asString()).isEqualTo("baro2026");
        assertThat(saved.get("passwordHash").asString()).isEqualTo("$2a$10$hash");
        assertThat(saved.get("refreshTokenHash").asString()).isEqualTo("sha256-refresh");
        assertThat(saved.get("expiresAt").asString()).isEqualTo(EXPIRES_AT.toString());

        assertThat(SignupReservationRepository.RESERVE_SIGNUP_SCRIPT.getScriptAsString())
            .contains("redis.call('set', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[3])")
            .contains("redis.call('set', KEYS[2], ARGV[2], 'PX', ARGV[3])");
    }

    @Test
    void 이미_다른_요청이_아이디를_선점_중이면_false를_반환한다() {
        when(stringRedisTemplate.execute(
            eq(SignupReservationRepository.RESERVE_SIGNUP_SCRIPT),
            eq(List.of("{signup}:login-id:baro2026", "{signup}:req:signup-2")),
            eq("signup-2"),
            any(),
            eq("1800000")
        )).thenReturn(0L);

        boolean reserved = repository.reserveSignup(
            "signup-2",
            "baro2026",
            "$2a$10$hash",
            "sha256-refresh",
            EXPIRES_AT,
            TTL
        );

        assertThat(reserved).isFalse();
    }

    @Test
    void 아이디_중복_조회도_동일한_해시_태그_접두사_키를_사용한다() {
        when(stringRedisTemplate.hasKey("{signup}:login-id:baro2026")).thenReturn(true);

        boolean exists = repository.existsReservedLoginId("baro2026");

        assertThat(exists).isTrue();
    }

    @Test
    void Valkey_실행_중_장애가_발생하면_별도_정리_호출_없이_예외를_전파한다() {
        when(stringRedisTemplate.execute(
            eq(SignupReservationRepository.RESERVE_SIGNUP_SCRIPT),
            anyList(),
            any(),
            any(),
            any()
        )).thenThrow(new RedisConnectionFailureException("valkey unavailable"));

        assertThatThrownBy(() -> repository.reserveSignup(
            "signup-1",
            "baro2026",
            "$2a$10$hash",
            "sha256-refresh",
            EXPIRES_AT,
            TTL
        )).isInstanceOf(RedisConnectionFailureException.class);

        verify(stringRedisTemplate, never()).delete(any(String.class));
    }

    @Test
    void TTL이_0_이하이면_Valkey를_호출하지_않고_예외를_던진다() {
        assertThatThrownBy(() -> repository.reserveSignup(
            "signup-1",
            "baro2026",
            "$2a$10$hash",
            "sha256-refresh",
            EXPIRES_AT,
            Duration.ZERO
        )).isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(stringRedisTemplate);
    }

    @Test
    void 약관_동의는_별도_키에_단일_Lua로_원자_기록하고_재호출시_최초_시각을_멱등_반환한다() {
        Instant firstAgreedAt = Instant.parse("2026-12-19T05:00:00Z");
        Instant secondCallAt = Instant.parse("2026-12-19T05:05:00Z");
        Map<TermsCode, String> terms = Map.of(TermsCode.SERVICE, "2026-12-01");
        String storedJson = "{\"agreedAt\":\"" + firstAgreedAt + "\",\"agreedTerms\":{\"SERVICE\":\"2026-12-01\"}}";

        when(stringRedisTemplate.execute(
            eq(SignupReservationRepository.RECORD_TERMS_AGREEMENT_SCRIPT),
            eq(List.of("{signup}:req:signup-1", "{signup}:terms:signup-1")),
            any(String.class)
        )).thenReturn(storedJson);

        Optional<Instant> result = repository.recordTermsAgreement("signup-1", terms, secondCallAt);

        assertThat(result).contains(firstAgreedAt);
    }

    @Test
    void 가입_예약이_만료되면_약관_동의_Lua는_empty를_반환한다() {
        when(stringRedisTemplate.execute(
            eq(SignupReservationRepository.RECORD_TERMS_AGREEMENT_SCRIPT),
            eq(List.of("{signup}:req:expired-1", "{signup}:terms:expired-1")),
            any(String.class)
        )).thenReturn("");

        Optional<Instant> result = repository.recordTermsAgreement(
            "expired-1",
            Map.of(TermsCode.SERVICE, "2026-12-01"),
            Instant.parse("2026-12-19T05:00:00Z")
        );

        assertThat(result).isEmpty();
    }
}
