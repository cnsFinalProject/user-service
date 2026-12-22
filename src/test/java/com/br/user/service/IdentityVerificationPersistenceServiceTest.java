package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.user.entity.IdentityVerification;
import com.br.user.entity.IdentityVerificationPurpose;
import com.br.user.entity.Member;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.IdentityVerificationRepository;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

@ExtendWith(MockitoExtension.class)
@DisplayName("API-USR-16 본인인증 DB 트랜잭션 서비스 단위 테스트")
class IdentityVerificationPersistenceServiceTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-22T02:00:00Z");

    @Mock
    private MemberRepository memberRepository;

    @Mock
    private MemberCredentialRepository memberCredentialRepository;

    @Mock
    private IdentityVerificationRepository identityVerificationRepository;

    private IdentityVerificationPersistenceService persistenceService;

    @BeforeEach
    void setUp() {
        persistenceService = new IdentityVerificationPersistenceService(
            memberRepository,
            memberCredentialRepository,
            identityVerificationRepository
        );
    }

    @Test
    @DisplayName("tb_onslf_cert_l 유니크 제약 위반 시 422 IDENTITY_NOT_VERIFIED로 변환한다")
    void 본인인증_이력_중복_저장_충돌은_422로_변환한다() {
        when(identityVerificationRepository.saveAndFlush(any(IdentityVerification.class)))
            .thenThrow(new DataIntegrityViolationException("Duplicate entry"));

        assertThatThrownBy(() -> persistenceService.recordVerificationSuccess(
            1L,
            IdentityVerificationPurpose.RESET_PASSWORD,
            "iv_dup01",
            FIXED_NOW,
            FIXED_NOW
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(UserErrorCode.IDENTITY_NOT_VERIFIED);
    }

    @Test
    @DisplayName("PENDING 회원은 ACTIVE 회원 조회에서 제외된다")
    void PENDING_회원은_ACTIVE_조회에서_제외된다() {
        Member pending = Member.builder()
            .sttsCd(MemberStatus.PENDING)
            .ciHash("ci-hash")
            .crtDt(FIXED_NOW)
            .build();
        when(memberRepository.findById(1L)).thenReturn(Optional.of(pending));

        assertThat(persistenceService.findActiveMemberById(1L)).isEmpty();
    }
}
