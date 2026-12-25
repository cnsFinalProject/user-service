package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.ConsumePinApprovalRequest;
import com.br.user.dto.ConsumePinApprovalResponse;
import com.br.user.dto.PinApprovalPurpose;
import com.br.user.dto.PinApprovalRequest;
import com.br.user.dto.PinApprovalResponse;
import com.br.user.repository.PinApprovalTokenRepository;
import com.br.user.repository.PinApprovalTokenRepository.ConsumeResult;
import com.br.user.service.PinApprovalPersistenceService.PinVerificationOutcome;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
@DisplayName("API-USR-09 · INT-USR-03 PIN 승인 토큰 서비스 단위 테스트")
class PinApprovalServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-25T02:00:00Z");

    @Mock
    private PinApprovalPersistenceService persistenceService;
    @Mock
    private PinApprovalTokenRepository tokenRepository;
    @Mock
    private PasswordEncoder passwordEncoder;

    private PinApprovalService service;

    @BeforeEach
    void setUp() {
        service = new PinApprovalService(
            persistenceService,
            tokenRepository,
            passwordEncoder,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void PIN이_일치하면_3분_유효한_1회용_승인_토큰을_발급한다() {
        when(tokenRepository.currentGeneration(10L)).thenReturn("0");
        when(persistenceService.loadPinHashForVerification(10L)).thenReturn("$2a$pin");
        when(passwordEncoder.matches("258147", "$2a$pin")).thenReturn(true);
        when(persistenceService.recordVerificationOutcome(10L, "$2a$pin", true, NOW))
            .thenReturn(PinVerificationOutcome.success());
        when(tokenRepository.issueIfGenerationMatches(
            10L, PinApprovalPurpose.DISBURSE, 55L, "0", NOW, PinApprovalService.APPROVAL_TOKEN_TTL
        )).thenReturn(Optional.of("pat_issued"));

        PinApprovalResponse response = service.issueApprovalToken(
            10L, new PinApprovalRequest("258147", PinApprovalPurpose.DISBURSE, 55L)
        );

        assertThat(response.approvalToken()).isEqualTo("pat_issued");
        assertThat(response.expiresAt()).isEqualTo(NOW.plus(PinApprovalService.APPROVAL_TOKEN_TTL));
        assertThat(response.toString()).doesNotContain("pat_issued");
    }

    @Test
    void 검증_도중_PIN_변경으로_승인_세대가_바뀌면_409_INVALID_STATE로_발급을_차단한다() {
        when(tokenRepository.currentGeneration(10L)).thenReturn("0");
        when(persistenceService.loadPinHashForVerification(10L)).thenReturn("$2a$pin");
        when(passwordEncoder.matches("258147", "$2a$pin")).thenReturn(true);
        when(persistenceService.recordVerificationOutcome(10L, "$2a$pin", true, NOW))
            .thenReturn(PinVerificationOutcome.success());
        when(tokenRepository.issueIfGenerationMatches(
            10L, PinApprovalPurpose.DISBURSE, 55L, "0", NOW, PinApprovalService.APPROVAL_TOKEN_TTL
        )).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.issueApprovalToken(
            10L, new PinApprovalRequest("258147", PinApprovalPurpose.DISBURSE, 55L)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.INVALID_STATE);
    }

    @Test
    void PIN이_1_4회_틀리면_422_PIN_MISMATCH와_남은_횟수를_반환한다() {
        when(tokenRepository.currentGeneration(10L)).thenReturn("0");
        when(persistenceService.loadPinHashForVerification(10L)).thenReturn("$2a$pin");
        when(passwordEncoder.matches("000000", "$2a$pin")).thenReturn(false);
        when(persistenceService.recordVerificationOutcome(10L, "$2a$pin", false, NOW))
            .thenReturn(PinVerificationOutcome.mismatch(2));

        assertThatThrownBy(() -> service.issueApprovalToken(
            10L, new PinApprovalRequest("000000", PinApprovalPurpose.REPAY, 88L)
        ))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> {
                BusinessException be = (BusinessException) ex;
                assertThat(be.getErrorCode()).isEqualTo(UserErrorCode.PIN_MISMATCH);
                assertThat(be.getDetails()).containsEntry("remainingAttempts", 2);
            });
    }

    @Test
    void PIN이_5회째_틀리면_423_PIN_LOCKED를_반환한다() {
        when(tokenRepository.currentGeneration(10L)).thenReturn("0");
        when(persistenceService.loadPinHashForVerification(10L)).thenReturn("$2a$pin");
        when(passwordEncoder.matches("000000", "$2a$pin")).thenReturn(false);
        when(persistenceService.recordVerificationOutcome(10L, "$2a$pin", false, NOW))
            .thenReturn(PinVerificationOutcome.locked());

        assertThatThrownBy(() -> service.issueApprovalToken(
            10L, new PinApprovalRequest("000000", PinApprovalPurpose.CHANGE_PIN, null)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.PIN_LOCKED);
    }

    @Test
    void BCrypt_검증_중_PIN이_변경되었으면_409_INVALID_STATE로_차단한다() {
        when(tokenRepository.currentGeneration(10L)).thenReturn("0");
        when(persistenceService.loadPinHashForVerification(10L)).thenReturn("$2a$old");
        when(passwordEncoder.matches("258147", "$2a$old")).thenReturn(true);
        when(persistenceService.recordVerificationOutcome(10L, "$2a$old", true, NOW))
            .thenReturn(PinVerificationOutcome.pinChanged());

        assertThatThrownBy(() -> service.issueApprovalToken(
            10L, new PinApprovalRequest("258147", PinApprovalPurpose.DISBURSE, 55L)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.INVALID_STATE);
    }

    @Test
    void DISBURSE에_targetId가_없거나_CHANGE_PIN에_targetId가_있으면_400을_반환한다() {
        assertThatThrownBy(() -> service.issueApprovalToken(
            10L, new PinApprovalRequest("258147", PinApprovalPurpose.DISBURSE, null)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.VALIDATION_FAILED);

        assertThatThrownBy(() -> service.issueApprovalToken(
            10L, new PinApprovalRequest("258147", PinApprovalPurpose.CHANGE_PIN, 10L)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.VALIDATION_FAILED);

        verifyNoInteractions(persistenceService, tokenRepository);
    }

    @Test
    void 승인_토큰_소비_성공과_Valkey_장애_503을_정상_처리한다() {
        ConsumePinApprovalRequest req = new ConsumePinApprovalRequest(
            "pat_tok", 10L, PinApprovalPurpose.DISBURSE, 55L, "op-1"
        );
        when(tokenRepository.consume(
            10L, "pat_tok", PinApprovalPurpose.DISBURSE, 55L, "op-1", NOW, PinApprovalService.CONSUME_IDEMPOTENCY_TTL
        )).thenReturn(new ConsumeResult(true, null));

        ConsumePinApprovalResponse res = service.consumeApprovalToken(req);
        assertThat(res.valid()).isTrue();
        assertThat(res.reason()).isNull();
        verify(tokenRepository).consume(any(Long.class), any(), any(), any(), any(), any(), any());

        when(tokenRepository.consume(
            10L, "pat_tok", PinApprovalPurpose.DISBURSE, 55L, "op-1", NOW, PinApprovalService.CONSUME_IDEMPOTENCY_TTL
        )).thenThrow(new RedisConnectionFailureException("연결 실패"));

        assertThatThrownBy(() -> service.consumeApprovalToken(req))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }
}
