package com.br.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.br.user.entity.IdentityVerificationPurpose;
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
@DisplayName("Valkey 공용 본인인증 티켓 저장소 단위 테스트")
class IdentityVerificationTicketRepositoryTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-19T05:00:00Z");

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private JsonMapper jsonMapper;
    private IdentityVerificationTicketRepository repository;

    @BeforeEach
    void setUp() {
        jsonMapper = JsonMapper.builder().build();
        repository = new IdentityVerificationTicketRepository(stringRedisTemplate, jsonMapper);
    }

    @Test
    @DisplayName("가입 예약이 살아 있으면 동적 키 없이 단일 활성 키 Lua로 신규 본인인증 티켓을 발급한다")
    void 가입용_신규_티켓을_원자_발급한다() {
        String candidateJson = jsonMapper.writeValueAsString(
            new IdentityVerificationTicket("iv_new001", IdentityVerificationPurpose.SIGNUP, "signup-1", FIXED_NOW)
        );
        when(stringRedisTemplate.execute(
            eq(IdentityVerificationTicketRepository.ISSUE_SIGNUP_TICKET_SCRIPT),
            eq(List.of("{signup}:req:signup-1", "{signup}:identity:active:signup-1")),
            any(String.class),
            eq("600000")
        )).thenReturn(candidateJson);

        Optional<String> issued = repository.issueSignupTicket(
            "signup-1",
            "iv_new001",
            FIXED_NOW,
            Duration.ofMinutes(10)
        );

        assertThat(issued).contains("iv_new001");
    }

    @Test
    @DisplayName("이미 유효한 활성 티켓이 있으면 기존 ID를 그대로 멱등 반환한다")
    void 활성_티켓이_있으면_기존_ID를_멱등_반환한다() {
        String existingJson = jsonMapper.writeValueAsString(
            new IdentityVerificationTicket("iv_existing001", IdentityVerificationPurpose.SIGNUP, "signup-1", FIXED_NOW)
        );
        when(stringRedisTemplate.execute(
            eq(IdentityVerificationTicketRepository.ISSUE_SIGNUP_TICKET_SCRIPT),
            anyList(),
            any(String.class),
            eq("600000")
        )).thenReturn(existingJson);

        Optional<String> issued = repository.issueSignupTicket(
            "signup-1",
            "iv_new002",
            FIXED_NOW,
            Duration.ofMinutes(10)
        );

        assertThat(issued).contains("iv_existing001");
    }

    @Test
    @DisplayName("가입 예약이 만료되어 Lua가 빈 문자열을 반환하면 Optional.empty를 돌려준다")
    void 가입_예약_만료시_empty를_반환한다() {
        when(stringRedisTemplate.execute(
            eq(IdentityVerificationTicketRepository.ISSUE_SIGNUP_TICKET_SCRIPT),
            anyList(),
            any(),
            any()
        )).thenReturn("");

        Optional<String> issued = repository.issueSignupTicket(
            "expired-1",
            "iv_new003",
            FIXED_NOW,
            Duration.ofMinutes(10)
        );

        assertThat(issued).isEmpty();
    }

    @Test
    @DisplayName("일반 목적 티켓을 저장하고 조회·1회 소비할 수 있다")
    void 일반_목적_티켓_발급_조회_소비() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(stringRedisTemplate.delete("{identity}:ticket:iv_gen001")).thenReturn(true);

        IdentityVerificationTicket ticket = repository.issueGeneralTicket(
            "iv_gen001",
            IdentityVerificationPurpose.RESET_PIN,
            "user-99",
            FIXED_NOW,
            Duration.ofMinutes(10)
        );

        assertThat(ticket.identityVerificationId()).isEqualTo("iv_gen001");
        verify(valueOperations).set(eq("{identity}:ticket:iv_gen001"), any(String.class), eq(Duration.ofMinutes(10)));
        assertThat(repository.consumeGeneralTicket("iv_gen001")).isTrue();
    }

    @Test
    @DisplayName("가입용 티켓 소비 시 기대 ID가 일치할 때만 활성 키를 Lua로 원자 삭제한다")
    void 가입용_티켓을_원자_소비한다() {
        when(stringRedisTemplate.execute(
            eq(IdentityVerificationTicketRepository.CONSUME_SIGNUP_TICKET_SCRIPT),
            eq(List.of("{signup}:identity:active:signup-1")),
            eq("iv_s001")
        )).thenReturn(1L);

        assertThat(repository.consumeSignupTicket("signup-1", "iv_s001")).isTrue();
    }

    @Test
    @DisplayName("완료 처리 락 획득 시 예약·티켓 재검증 결과(ACQUIRED/EXPIRED/TICKET_INVALID/LOCKED)를 반환한다")
    void 완료_처리_락_획득_및_해제() {
        List<String> keys = List.of(
            "{signup}:req:signup-1",
            "{signup}:identity:active:signup-1",
            "{signup}:identity:lock:signup-1"
        );
        when(stringRedisTemplate.execute(
            eq(IdentityVerificationTicketRepository.ACQUIRE_SIGNUP_COMPLETION_LOCK_SCRIPT),
            eq(keys),
            eq("iv_s001"),
            eq("lock-1"),
            eq("30000")
        )).thenReturn("ACQUIRED", "LOCKED", "EXPIRED", "TICKET_INVALID");

        assertThat(repository.acquireSignupCompletionLock("signup-1", "iv_s001", "lock-1", Duration.ofSeconds(30)))
            .isEqualTo(IdentityVerificationTicketRepository.SignupCompletionLockResult.ACQUIRED);
        assertThat(repository.acquireSignupCompletionLock("signup-1", "iv_s001", "lock-1", Duration.ofSeconds(30)))
            .isEqualTo(IdentityVerificationTicketRepository.SignupCompletionLockResult.LOCKED);
        assertThat(repository.acquireSignupCompletionLock("signup-1", "iv_s001", "lock-1", Duration.ofSeconds(30)))
            .isEqualTo(IdentityVerificationTicketRepository.SignupCompletionLockResult.EXPIRED);
        assertThat(repository.acquireSignupCompletionLock("signup-1", "iv_s001", "lock-1", Duration.ofSeconds(30)))
            .isEqualTo(IdentityVerificationTicketRepository.SignupCompletionLockResult.TICKET_INVALID);

        repository.releaseSignupCompletionLock("signup-1", "lock-1");
        verify(stringRedisTemplate).execute(
            eq(IdentityVerificationTicketRepository.RELEASE_SIGNUP_COMPLETION_LOCK_SCRIPT),
            eq(List.of("{signup}:identity:lock:signup-1")),
            eq("lock-1")
        );
    }

    @Test
    @DisplayName("복구 락 획득(SET NX)과 락 소유권 일치 여부를 검증한다")
    void 복구_락_획득_및_소유권_확인() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent("{signup}:identity:lock:signup-1", "lock-rec", Duration.ofSeconds(30)))
            .thenReturn(true, false);
        when(valueOperations.get("{signup}:identity:lock:signup-1"))
            .thenReturn("lock-rec", "other-lock", null);

        assertThat(repository.acquireSignupRecoveryLock("signup-1", "lock-rec", Duration.ofSeconds(30))).isTrue();
        assertThat(repository.acquireSignupRecoveryLock("signup-1", "lock-rec", Duration.ofSeconds(30))).isFalse();
        assertThat(repository.isSignupCompletionLockHeldBy("signup-1", "lock-rec")).isTrue();
        assertThat(repository.isSignupCompletionLockHeldBy("signup-1", "lock-rec")).isFalse();
        assertThat(repository.isSignupCompletionLockHeldBy("signup-1", "lock-rec")).isFalse();
    }
}
