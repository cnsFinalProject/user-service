package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.mockito.InOrder;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.FindLoginIdRequest;
import com.br.user.dto.FindLoginIdResponse;
import com.br.user.dto.PasswordResetRequest;
import com.br.user.entity.IdentityVerificationPurpose;
import com.br.user.event.UserLoggedOutEventPublisher;
import com.br.user.repository.LoginFailureRepository;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.repository.MemberSessionRepository.SessionSnapshot;
import com.br.user.repository.PasswordVerificationTokenRepository;
import com.br.user.repository.VerificationTokenRepository;
import com.br.user.repository.VerificationTokenRepository.VerificationTokenPayload;
import com.br.user.service.AccountRecoveryPersistenceService.ActiveLocalAccount;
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
@DisplayName("API-USR-17·18 아이디 찾기 및 비밀번호 재설정 서비스 단위 테스트")
class AccountRecoveryServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-24T05:00:00Z");
    private static final Instant JOINED_AT = Instant.parse("2026-12-10T01:00:00Z");
    private static final String CI_HASH = "ci-hash-0123456789";

    @Mock
    private VerificationTokenRepository verificationTokenRepository;
    @Mock
    private PasswordVerificationTokenRepository passwordVerificationTokenRepository;
    @Mock
    private AccountRecoveryPersistenceService persistenceService;
    @Mock
    private MemberSessionRepository memberSessionRepository;
    @Mock
    private LoginFailureRepository loginFailureRepository;
    @Mock
    private UserLoggedOutEventPublisher userLoggedOutEventPublisher;
    @Mock
    private PasswordEncoder passwordEncoder;

    private AccountRecoveryService service;

    @BeforeEach
    void setUp() {
        service = new AccountRecoveryService(
            verificationTokenRepository,
            passwordVerificationTokenRepository,
            persistenceService,
            memberSessionRepository,
            loginFailureRepository,
            userLoggedOutEventPublisher,
            passwordEncoder,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    // ==================== API-USR-17 아이디 찾기 ====================

    @Test
    void 유효한_FIND_LOGIN_ID_토큰이면_마스킹_아이디와_가입일과_재설정_토큰을_반환한다() {
        VerificationTokenPayload payload = new VerificationTokenPayload(
            IdentityVerificationPurpose.FIND_LOGIN_ID, CI_HASH, 42L, NOW.minusSeconds(30)
        );
        ActiveLocalAccount account = new ActiveLocalAccount(42L, 100L, "baro2026", "$2a$old", JOINED_AT);
        when(verificationTokenRepository.consume("vt_find", IdentityVerificationPurpose.FIND_LOGIN_ID))
            .thenReturn(Optional.of(payload));
        when(persistenceService.findActiveLocalAccount(42L, CI_HASH))
            .thenReturn(Optional.of(account));
        when(verificationTokenRepository.issue(
            IdentityVerificationPurpose.RESET_PASSWORD,
            CI_HASH,
            42L,
            NOW,
            IdentityVerificationTokenService.VERIFICATION_TOKEN_TTL
        )).thenReturn("vt_reset_issued");

        FindLoginIdResponse response = service.findLoginId(new FindLoginIdRequest("vt_find"));

        assertThat(response.maskedLoginId()).isEqualTo("ba******");
        assertThat(response.createdAt()).isEqualTo(JOINED_AT);
        assertThat(response.passwordResetToken()).isEqualTo("vt_reset_issued");
    }

    @Test
    void 아이디_찾기_토큰이_만료되었거나_용도가_다르면_422_VERIFICATION_TOKEN_INVALID를_던진다() {
        when(verificationTokenRepository.consume("vt_invalid", IdentityVerificationPurpose.FIND_LOGIN_ID))
            .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.findLoginId(new FindLoginIdRequest("vt_invalid")))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.VERIFICATION_TOKEN_INVALID);
        verifyNoInteractions(persistenceService);
    }

    @Test
    void 본인인증_CI로_가입된_ACTIVE_계정이_없으면_404_ACCOUNT_NOT_FOUND를_던진다() {
        VerificationTokenPayload payload = new VerificationTokenPayload(
            IdentityVerificationPurpose.FIND_LOGIN_ID, CI_HASH, null, NOW.minusSeconds(30)
        );
        when(verificationTokenRepository.consume("vt_find", IdentityVerificationPurpose.FIND_LOGIN_ID))
            .thenReturn(Optional.of(payload));
        when(persistenceService.findActiveLocalAccount(null, CI_HASH))
            .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.findLoginId(new FindLoginIdRequest("vt_find")))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.ACCOUNT_NOT_FOUND);
        verify(verificationTokenRepository, never()).issue(any(), any(), any(), any(), any());
    }

    @Test
    void 아이디_찾기_중_재설정_토큰_발급에_Valkey_장애가_나면_503을_던진다() {
        VerificationTokenPayload payload = new VerificationTokenPayload(
            IdentityVerificationPurpose.FIND_LOGIN_ID, CI_HASH, 42L, NOW.minusSeconds(30)
        );
        ActiveLocalAccount account = new ActiveLocalAccount(42L, 100L, "baro2026", "$2a$old", JOINED_AT);
        when(verificationTokenRepository.consume("vt_find", IdentityVerificationPurpose.FIND_LOGIN_ID))
            .thenReturn(Optional.of(payload));
        when(persistenceService.findActiveLocalAccount(42L, CI_HASH))
            .thenReturn(Optional.of(account));
        when(verificationTokenRepository.issue(any(), any(), any(), any(), any()))
            .thenThrow(new RedisConnectionFailureException("연결 실패"));

        assertThatThrownBy(() -> service.findLoginId(new FindLoginIdRequest("vt_find")))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    // ==================== API-USR-18 비밀번호 재설정 ====================

    @Test
    void 비밀번호_재설정_성공시_토큰_소비_DB갱신_세션삭제_실패카운터초기화_이벤트발행을_수행한다() {
        VerificationTokenPayload payload = new VerificationTokenPayload(
            IdentityVerificationPurpose.RESET_PASSWORD, CI_HASH, 42L, NOW.minusSeconds(30)
        );
        ActiveLocalAccount account = new ActiveLocalAccount(42L, 100L, "baro2026", "$2a$old", JOINED_AT);
        when(verificationTokenRepository.find("vt_reset")).thenReturn(Optional.of(payload));
        when(persistenceService.findActiveLocalAccount(42L, CI_HASH)).thenReturn(Optional.of(account));
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(42L), anyString(), any())).thenReturn(true);
        when(memberSessionRepository.isMemberLifecycleLockHeldBy(eq(42L), anyString())).thenReturn(true);
        when(passwordEncoder.matches("NewPass123!", "$2a$old")).thenReturn(false);
        when(passwordEncoder.encode("NewPass123!")).thenReturn("$2a$new");
        when(verificationTokenRepository.consume("vt_reset", IdentityVerificationPurpose.RESET_PASSWORD))
            .thenReturn(Optional.of(payload));
        when(persistenceService.updatePasswordHashIfMatches(100L, "$2a$old", "$2a$new", NOW))
            .thenReturn(true);
        when(memberSessionRepository.deleteSession(42L))
            .thenReturn(Optional.of(new SessionSnapshot("old-sid", "USER", "dev-1")));

        service.resetPassword(new PasswordResetRequest("vt_reset", "NewPass123!", "NewPass123!"));

        InOrder order = inOrder(verificationTokenRepository, persistenceService, memberSessionRepository);
        order.verify(verificationTokenRepository).consume("vt_reset", IdentityVerificationPurpose.RESET_PASSWORD);
        order.verify(persistenceService).updatePasswordHashIfMatches(100L, "$2a$old", "$2a$new", NOW);
        order.verify(memberSessionRepository).deleteSession(42L);
        verify(loginFailureRepository).clearFailures("cred:100");
        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(42L), anyString());
        verify(userLoggedOutEventPublisher).publishUserLoggedOut(42L, "old-sid", "dev-1", NOW);
    }

    @Test
    void 비밀번호_재설정시_활성_세션이_없으면_로그아웃_이벤트를_발행하지_않는다() {
        VerificationTokenPayload payload = new VerificationTokenPayload(
            IdentityVerificationPurpose.RESET_PASSWORD, CI_HASH, 42L, NOW.minusSeconds(30)
        );
        ActiveLocalAccount account = new ActiveLocalAccount(42L, 100L, "baro2026", "$2a$old", JOINED_AT);
        when(verificationTokenRepository.find("vt_reset")).thenReturn(Optional.of(payload));
        when(persistenceService.findActiveLocalAccount(42L, CI_HASH)).thenReturn(Optional.of(account));
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(42L), anyString(), any())).thenReturn(true);
        when(memberSessionRepository.isMemberLifecycleLockHeldBy(eq(42L), anyString())).thenReturn(true);
        when(passwordEncoder.matches("NewPass123!", "$2a$old")).thenReturn(false);
        when(passwordEncoder.encode("NewPass123!")).thenReturn("$2a$new");
        when(verificationTokenRepository.consume("vt_reset", IdentityVerificationPurpose.RESET_PASSWORD))
            .thenReturn(Optional.of(payload));
        when(persistenceService.updatePasswordHashIfMatches(100L, "$2a$old", "$2a$new", NOW))
            .thenReturn(true);
        when(memberSessionRepository.deleteSession(42L)).thenReturn(Optional.empty());

        service.resetPassword(new PasswordResetRequest("vt_reset", "NewPass123!", "NewPass123!"));

        verifyNoInteractions(userLoggedOutEventPublisher);
        verify(loginFailureRepository).clearFailures("cred:100");
    }

    @Test
    void 비밀번호_정책_위반시_확인_토큰을_소비하지_않고_422_PASSWORD_POLICY를_던진다() {
        VerificationTokenPayload payload = new VerificationTokenPayload(
            IdentityVerificationPurpose.RESET_PASSWORD, CI_HASH, 42L, NOW.minusSeconds(30)
        );
        when(verificationTokenRepository.find("vt_reset")).thenReturn(Optional.of(payload));

        assertThatThrownBy(() -> service.resetPassword(new PasswordResetRequest("vt_reset", "short1!", "short1!")))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.PASSWORD_POLICY);

        verify(verificationTokenRepository, never()).consume(any(), any());
        verifyNoInteractions(persistenceService, memberSessionRepository);
    }

    @Test
    void 비밀번호_확인값_불일치시_확인_토큰을_소비하지_않고_422_PASSWORD_CONFIRM_MISMATCH를_던진다() {
        VerificationTokenPayload payload = new VerificationTokenPayload(
            IdentityVerificationPurpose.RESET_PASSWORD, CI_HASH, 42L, NOW.minusSeconds(30)
        );
        when(verificationTokenRepository.find("vt_reset")).thenReturn(Optional.of(payload));

        assertThatThrownBy(() -> service.resetPassword(new PasswordResetRequest("vt_reset", "NewPass123!", "DiffPass123!")))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.PASSWORD_CONFIRM_MISMATCH);

        verify(verificationTokenRepository, never()).consume(any(), any());
    }

    @Test
    void 현재_비밀번호와_같으면_확인_토큰을_소비하지_않고_422_PASSWORD_SAME_AS_BEFORE를_던진다() {
        VerificationTokenPayload payload = new VerificationTokenPayload(
            IdentityVerificationPurpose.RESET_PASSWORD, CI_HASH, 42L, NOW.minusSeconds(30)
        );
        ActiveLocalAccount account = new ActiveLocalAccount(42L, 100L, "baro2026", "$2a$old", JOINED_AT);
        when(verificationTokenRepository.find("vt_reset")).thenReturn(Optional.of(payload));
        when(persistenceService.findActiveLocalAccount(42L, CI_HASH)).thenReturn(Optional.of(account));
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(42L), anyString(), any())).thenReturn(true);
        when(passwordEncoder.matches("SamePass123!", "$2a$old")).thenReturn(true);

        assertThatThrownBy(() -> service.resetPassword(new PasswordResetRequest("vt_reset", "SamePass123!", "SamePass123!")))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.PASSWORD_SAME_AS_BEFORE);

        verify(verificationTokenRepository, never()).consume(any(), any());
        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(42L), anyString());
    }

    @Test
    void 용도가_FIND_LOGIN_ID인_토큰으로_비밀번호_재설정시_422_VERIFICATION_TOKEN_INVALID를_던진다() {
        VerificationTokenPayload wrongPurpose = new VerificationTokenPayload(
            IdentityVerificationPurpose.FIND_LOGIN_ID, CI_HASH, 42L, NOW.minusSeconds(30)
        );
        when(verificationTokenRepository.find("vt_find")).thenReturn(Optional.of(wrongPurpose));

        assertThatThrownBy(() -> service.resetPassword(new PasswordResetRequest("vt_find", "NewPass123!", "NewPass123!")))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.VERIFICATION_TOKEN_INVALID);

        verify(verificationTokenRepository, never()).consume(any(), any());
    }

    @Test
    void 동시_비밀번호_변경으로_조건부_업데이트가_0건이면_409_INVALID_STATE를_던진다() {
        VerificationTokenPayload payload = new VerificationTokenPayload(
            IdentityVerificationPurpose.RESET_PASSWORD, CI_HASH, 42L, NOW.minusSeconds(30)
        );
        ActiveLocalAccount account = new ActiveLocalAccount(42L, 100L, "baro2026", "$2a$old", JOINED_AT);
        when(verificationTokenRepository.find("vt_reset")).thenReturn(Optional.of(payload));
        when(persistenceService.findActiveLocalAccount(42L, CI_HASH)).thenReturn(Optional.of(account));
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(42L), anyString(), any())).thenReturn(true);
        when(memberSessionRepository.isMemberLifecycleLockHeldBy(eq(42L), anyString())).thenReturn(true);
        when(passwordEncoder.matches("NewPass123!", "$2a$old")).thenReturn(false);
        when(passwordEncoder.encode("NewPass123!")).thenReturn("$2a$new");
        when(verificationTokenRepository.consume("vt_reset", IdentityVerificationPurpose.RESET_PASSWORD))
            .thenReturn(Optional.of(payload));
        when(persistenceService.updatePasswordHashIfMatches(100L, "$2a$old", "$2a$new", NOW))
            .thenReturn(false);

        assertThatThrownBy(() -> service.resetPassword(new PasswordResetRequest("vt_reset", "NewPass123!", "NewPass123!")))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.INVALID_STATE);

        verify(memberSessionRepository, never()).deleteSession(42L);
        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(42L), anyString());
    }

    @Test
    void 세션_삭제가_1차_실패해도_재시도에_성공하면_정상_완료된다() {
        VerificationTokenPayload payload = new VerificationTokenPayload(
            IdentityVerificationPurpose.RESET_PASSWORD, CI_HASH, 42L, NOW.minusSeconds(30)
        );
        ActiveLocalAccount account = new ActiveLocalAccount(42L, 100L, "baro2026", "$2a$old", JOINED_AT);
        when(verificationTokenRepository.find("vt_reset")).thenReturn(Optional.of(payload));
        when(persistenceService.findActiveLocalAccount(42L, CI_HASH)).thenReturn(Optional.of(account));
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(42L), anyString(), any())).thenReturn(true);
        when(memberSessionRepository.isMemberLifecycleLockHeldBy(eq(42L), anyString())).thenReturn(true);
        when(passwordEncoder.matches("NewPass123!", "$2a$old")).thenReturn(false);
        when(passwordEncoder.encode("NewPass123!")).thenReturn("$2a$new");
        when(verificationTokenRepository.consume("vt_reset", IdentityVerificationPurpose.RESET_PASSWORD))
            .thenReturn(Optional.of(payload));
        when(persistenceService.updatePasswordHashIfMatches(100L, "$2a$old", "$2a$new", NOW))
            .thenReturn(true);
        when(memberSessionRepository.deleteSession(42L))
            .thenThrow(new RedisConnectionFailureException("일시 장애"))
            .thenReturn(Optional.of(new SessionSnapshot("old-sid", "USER", "dev-1")));

        service.resetPassword(new PasswordResetRequest("vt_reset", "NewPass123!", "NewPass123!"));

        verify(memberSessionRepository, times(2)).deleteSession(42L);
        verify(userLoggedOutEventPublisher).publishUserLoggedOut(42L, "old-sid", "dev-1", NOW);
    }

    @Test
    void 세션_삭제가_재시도까지_모두_실패하면_503_UPSTREAM_UNAVAILABLE을_던진다() {
        VerificationTokenPayload payload = new VerificationTokenPayload(
            IdentityVerificationPurpose.RESET_PASSWORD, CI_HASH, 42L, NOW.minusSeconds(30)
        );
        ActiveLocalAccount account = new ActiveLocalAccount(42L, 100L, "baro2026", "$2a$old", JOINED_AT);
        when(verificationTokenRepository.find("vt_reset")).thenReturn(Optional.of(payload));
        when(persistenceService.findActiveLocalAccount(42L, CI_HASH)).thenReturn(Optional.of(account));
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(42L), anyString(), any())).thenReturn(true);
        when(memberSessionRepository.isMemberLifecycleLockHeldBy(eq(42L), anyString())).thenReturn(true);
        when(passwordEncoder.matches("NewPass123!", "$2a$old")).thenReturn(false);
        when(passwordEncoder.encode("NewPass123!")).thenReturn("$2a$new");
        when(verificationTokenRepository.consume("vt_reset", IdentityVerificationPurpose.RESET_PASSWORD))
            .thenReturn(Optional.of(payload));
        when(persistenceService.updatePasswordHashIfMatches(100L, "$2a$old", "$2a$new", NOW))
            .thenReturn(true);
        when(memberSessionRepository.deleteSession(42L))
            .thenThrow(new RedisConnectionFailureException("장애"));

        assertThatThrownBy(() -> service.resetPassword(new PasswordResetRequest("vt_reset", "NewPass123!", "NewPass123!")))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);

        verify(loginFailureRepository).clearFailures("cred:100");
        verify(memberSessionRepository, times(2)).deleteSession(42L);
        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(42L), anyString());
    }

    @Test
    void 로그인_실패_카운터_초기화나_이벤트_발행이_실패해도_비밀번호_재설정은_성공한다() {
        VerificationTokenPayload payload = new VerificationTokenPayload(
            IdentityVerificationPurpose.RESET_PASSWORD, CI_HASH, 42L, NOW.minusSeconds(30)
        );
        ActiveLocalAccount account = new ActiveLocalAccount(42L, 100L, "baro2026", "$2a$old", JOINED_AT);
        when(verificationTokenRepository.find("vt_reset")).thenReturn(Optional.of(payload));
        when(persistenceService.findActiveLocalAccount(42L, CI_HASH)).thenReturn(Optional.of(account));
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(42L), anyString(), any())).thenReturn(true);
        when(memberSessionRepository.isMemberLifecycleLockHeldBy(eq(42L), anyString())).thenReturn(true);
        when(passwordEncoder.matches("NewPass123!", "$2a$old")).thenReturn(false);
        when(passwordEncoder.encode("NewPass123!")).thenReturn("$2a$new");
        when(verificationTokenRepository.consume("vt_reset", IdentityVerificationPurpose.RESET_PASSWORD))
            .thenReturn(Optional.of(payload));
        when(persistenceService.updatePasswordHashIfMatches(100L, "$2a$old", "$2a$new", NOW))
            .thenReturn(true);
        when(memberSessionRepository.deleteSession(42L))
            .thenReturn(Optional.of(new SessionSnapshot("old-sid", "USER", "dev-1")));
        doThrow(new RedisConnectionFailureException("카운터 삭제 실패"))
            .when(loginFailureRepository).clearFailures("cred:100");
        doThrow(new IllegalStateException("이벤트 실패"))
            .when(userLoggedOutEventPublisher).publishUserLoggedOut(42L, "old-sid", "dev-1", NOW);

        service.resetPassword(new PasswordResetRequest("vt_reset", "NewPass123!", "NewPass123!"));

        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(42L), anyString());
    }

    @Test
    void 락_획득에_실패하면_토큰을_소비하지_않고_503_UPSTREAM_UNAVAILABLE을_던진다() {
        VerificationTokenPayload payload = new VerificationTokenPayload(
            IdentityVerificationPurpose.RESET_PASSWORD, CI_HASH, 42L, NOW.minusSeconds(30)
        );
        ActiveLocalAccount account = new ActiveLocalAccount(42L, 100L, "baro2026", "$2a$old", JOINED_AT);
        when(verificationTokenRepository.find("vt_reset")).thenReturn(Optional.of(payload));
        when(persistenceService.findActiveLocalAccount(42L, CI_HASH)).thenReturn(Optional.of(account));
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(42L), anyString(), any())).thenReturn(false);

        assertThatThrownBy(() -> service.resetPassword(new PasswordResetRequest("vt_reset", "NewPass123!", "NewPass123!")))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);

        verify(verificationTokenRepository, never()).consume(any(), any());
    }

    @Test
    void 최종_소비_직전_락_소유권이_만료되면_503을_던지고_토큰을_소비하지_않는다() {
        VerificationTokenPayload payload = new VerificationTokenPayload(
            IdentityVerificationPurpose.RESET_PASSWORD, CI_HASH, 42L, NOW.minusSeconds(30)
        );
        ActiveLocalAccount account = new ActiveLocalAccount(42L, 100L, "baro2026", "$2a$old", JOINED_AT);
        when(verificationTokenRepository.find("vt_reset")).thenReturn(Optional.of(payload));
        when(persistenceService.findActiveLocalAccount(42L, CI_HASH)).thenReturn(Optional.of(account));
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(42L), anyString(), any())).thenReturn(true);
        when(passwordEncoder.matches("NewPass123!", "$2a$old")).thenReturn(false);
        when(passwordEncoder.encode("NewPass123!")).thenReturn("$2a$new");
        when(memberSessionRepository.isMemberLifecycleLockHeldBy(eq(42L), anyString())).thenReturn(false);

        assertThatThrownBy(() -> service.resetPassword(new PasswordResetRequest("vt_reset", "NewPass123!", "NewPass123!")))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);

        verify(verificationTokenRepository, never()).consume(any(), any());
        verify(persistenceService, never()).updatePasswordHashIfMatches(any(), any(), any(), any());
    }

    @Test
    void 최종_소비_시점에_토큰이_이미_사용되었으면_422를_던지고_DB를_변경하지_않는다() {
        VerificationTokenPayload payload = new VerificationTokenPayload(
            IdentityVerificationPurpose.RESET_PASSWORD, CI_HASH, 42L, NOW.minusSeconds(30)
        );
        ActiveLocalAccount account = new ActiveLocalAccount(42L, 100L, "baro2026", "$2a$old", JOINED_AT);
        when(verificationTokenRepository.find("vt_reset")).thenReturn(Optional.of(payload));
        when(persistenceService.findActiveLocalAccount(42L, CI_HASH)).thenReturn(Optional.of(account));
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(42L), anyString(), any())).thenReturn(true);
        when(passwordEncoder.matches("NewPass123!", "$2a$old")).thenReturn(false);
        when(passwordEncoder.encode("NewPass123!")).thenReturn("$2a$new");
        when(memberSessionRepository.isMemberLifecycleLockHeldBy(eq(42L), anyString())).thenReturn(true);
        when(verificationTokenRepository.consume("vt_reset", IdentityVerificationPurpose.RESET_PASSWORD))
            .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.resetPassword(new PasswordResetRequest("vt_reset", "NewPass123!", "NewPass123!")))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.VERIFICATION_TOKEN_INVALID);

        verify(persistenceService, never()).updatePasswordHashIfMatches(any(), any(), any(), any());
    }

    @Test
    void 락_내부에서_회원이_비활성화되었으면_422를_던지고_토큰을_소비하지_않는다() {
        VerificationTokenPayload payload = new VerificationTokenPayload(
            IdentityVerificationPurpose.RESET_PASSWORD, CI_HASH, 42L, NOW.minusSeconds(30)
        );
        ActiveLocalAccount account = new ActiveLocalAccount(42L, 100L, "baro2026", "$2a$old", JOINED_AT);
        when(verificationTokenRepository.find("vt_reset")).thenReturn(Optional.of(payload));
        when(persistenceService.findActiveLocalAccount(42L, CI_HASH))
            .thenReturn(Optional.of(account))
            .thenReturn(Optional.empty());
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(42L), anyString(), any())).thenReturn(true);

        assertThatThrownBy(() -> service.resetPassword(new PasswordResetRequest("vt_reset", "NewPass123!", "NewPass123!")))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.VERIFICATION_TOKEN_INVALID);

        verify(verificationTokenRepository, never()).consume(any(), any());
        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(42L), anyString());
    }
}
