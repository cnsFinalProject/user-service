package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.IdentityVerificationClient;
import com.br.user.client.IdentityVerificationRejectedException;
import com.br.user.client.IdentityVerificationRejectedException.Reason;
import com.br.user.client.VerifiedIdentity;
import com.br.user.entity.IdentityVerificationPurpose;
import com.br.user.repository.IdentityVerificationTicket;
import com.br.user.repository.IdentityVerificationTicketRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

@ExtendWith(MockitoExtension.class)
@DisplayName("공용 본인인증 서비스 단위 테스트")
class IdentityVerificationServiceTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-19T05:00:00Z");

    @Mock
    private IdentityVerificationClient identityVerificationClient;

    @Mock
    private IdentityVerificationTicketRepository ticketRepository;

    private IdentityVerificationService identityVerificationService;

    @BeforeEach
    void setUp() {
        identityVerificationService = new IdentityVerificationService(
            identityVerificationClient,
            ticketRepository,
            Clock.fixed(FIXED_NOW, ZoneOffset.UTC)
        );
    }

    @Test
    @DisplayName("회원가입용 본인인증 ID 발급 시 iv_ 35자 포맷을 생성해 Valkey 티켓 저장소에 위임한다")
    void 회원가입용_본인인증_ID를_발급한다() {
        given(ticketRepository.issueSignupTicket(
            eq("signup-uuid-1"),
            any(String.class),
            eq(FIXED_NOW),
            eq(IdentityVerificationService.DEFAULT_TICKET_TTL)
        )).willAnswer(inv -> Optional.of(inv.getArgument(1, String.class)));

        String issuedId = identityVerificationService.issueForSignup("signup-uuid-1");

        assertThat(issuedId)
            .startsWith("iv_")
            .hasSize(35)
            .matches("^iv_[0-9a-f]{32}$");
    }

    @Test
    @DisplayName("가입 예약이 만료된 상태에서 본인인증 ID 발급을 요청하면 410 SIGNUP_EXPIRED를 던진다")
    void 가입_예약_만료시_본인인증_ID_발급은_SIGNUP_EXPIRED로_거절한다() {
        given(ticketRepository.issueSignupTicket(any(), any(), any(), any())).willReturn(Optional.empty());

        assertThatThrownBy(() -> identityVerificationService.issueForSignup("expired-signup-id"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> {
                BusinessException be = (BusinessException) ex;
                assertThat(be.getErrorCode()).isEqualTo(UserErrorCode.SIGNUP_EXPIRED);
                assertThat(be.getErrorCode().status()).isEqualTo(HttpStatus.GONE);
            });
    }

    @Test
    @DisplayName("일반 목적(RESET_PIN 등) 본인인증 ID를 발급한다")
    void 일반_목적_본인인증_ID를_발급한다() {
        given(ticketRepository.issueGeneralTicket(
            any(String.class),
            eq(IdentityVerificationPurpose.RESET_PIN),
            eq("42"),
            eq(FIXED_NOW),
            eq(IdentityVerificationService.DEFAULT_TICKET_TTL)
        )).willAnswer(inv -> new IdentityVerificationTicket(
            inv.getArgument(0, String.class),
            IdentityVerificationPurpose.RESET_PIN,
            "42",
            FIXED_NOW,
            FIXED_NOW.plus(IdentityVerificationService.DEFAULT_TICKET_TTL)
        ));

        IdentityVerificationTicket ticket = identityVerificationService.issueGeneral(
            IdentityVerificationPurpose.RESET_PIN,
            "42"
        );

        assertThat(ticket.identityVerificationId()).matches("^iv_[0-9a-f]{32}$");
        assertThat(ticket.purpose()).isEqualTo(IdentityVerificationPurpose.RESET_PIN);
        assertThat(ticket.ownerId()).isEqualTo("42");
    }

    @Test
    @DisplayName("포트원 클라이언트가 정상 검증 결과를 반환하면 그대로 돌려준다")
    void 정상_본인인증_결과를_반환한다() {
        VerifiedIdentity expected = new VerifiedIdentity(
            "iv_test_001",
            "fake-ci-001",
            null,
            null,
            null,
            Instant.parse("2026-12-19T04:00:00Z")
        );
        given(identityVerificationClient.verify("iv_test_001")).willReturn(expected);

        VerifiedIdentity actual = identityVerificationService.verify("iv_test_001");

        assertThat(actual).isEqualTo(expected);
    }

    @ParameterizedTest
    @EnumSource(Reason.class)
    @DisplayName("클라이언트의 모든 거절 사유는 422 IDENTITY_NOT_VERIFIED로 변환한다")
    void 인증_거절_예외는_422_IDENTITY_NOT_VERIFIED로_변환한다(Reason reason) {
        given(identityVerificationClient.verify("iv_rejected"))
            .willThrow(new IdentityVerificationRejectedException(reason, "거절"));

        assertThatThrownBy(() -> identityVerificationService.verifyForSignup("iv_rejected"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> {
                BusinessException be = (BusinessException) ex;
                assertThat(be.getErrorCode()).isEqualTo(UserErrorCode.IDENTITY_NOT_VERIFIED);
                assertThat(be.getErrorCode().status()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
            });
    }

    @Test
    @DisplayName("외부 장애(503 UPSTREAM_UNAVAILABLE)는 그대로 전파한다")
    void 외부_장애는_503으로_그대로_전파한다() {
        given(identityVerificationClient.verify("iv_timeout"))
            .willThrow(new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE));

        assertThatThrownBy(() -> identityVerificationService.verify("iv_timeout"))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }
}
