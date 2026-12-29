package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.br.common.auth.AuthUser;
import com.br.common.auth.UserRole;
import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.common.error.ErrorCode;
import com.br.user.client.KakaoOAuthClient;
import com.br.user.config.KakaoProperties;
import com.br.user.dto.KakaoLinkRequest;
import com.br.user.entity.CredentialType;
import com.br.user.entity.Member;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.repository.MemberSessionRepository.SessionSnapshot;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.TransactionTimedOutException;

@ExtendWith(MockitoExtension.class)
class KakaoLinkServiceTest {

    private static final AuthUser USER = new AuthUser(10L, UserRole.USER, null, null);
    private static final String SESSION_ID = "sid-current";
    private static final KakaoLinkRequest REQUEST = new KakaoLinkRequest("test-code", "app://callback");
    private static final KakaoProperties PROPERTIES = new KakaoProperties(
        null, null, "test-key", "", null, null, List.of("app://callback")
    );
    private static final SessionSnapshot ACTIVE_SESSION = new SessionSnapshot(
        SESSION_ID, "USER", "device-1"
    );

    @Mock
    private KakaoOAuthClient kakao;
    @Mock
    private MemberRepository members;
    @Mock
    private MemberCredentialRepository credentials;
    @Mock
    private MemberSessionRepository sessions;
    private KakaoLinkService service;

    @BeforeEach
    void setUp() {
        service = new KakaoLinkService(kakao, PROPERTIES, new KakaoLinkPersistenceService(members, credentials), sessions);
        lenient().when(sessions.findSession(10L)).thenReturn(Optional.of(ACTIVE_SESSION));
        lenient().when(sessions.acquireMemberLifecycleLock(eq(10L), anyString(), any())).thenReturn(true);
        lenient().when(sessions.isMemberLifecycleLockHeldBy(eq(10L), anyString())).thenReturn(true);
    }

    @Test
    void 활성_회원에게_카카오_회원번호만_연동한다() {
        prepareLink(MemberStatus.ACTIVE);
        assertThat(service.link(USER, SESSION_ID, REQUEST).kakaoLinked()).isTrue();
        var saved = ArgumentCaptor.forClass(MemberCredential.class);
        verify(credentials).saveAndFlush(saved.capture());
        verify(sessions).releaseMemberLifecycleLock(eq(10L), anyString());
        assertThat(saved.getValue().getMbrSn()).isEqualTo(10L);
        assertThat(saved.getValue().getCertTypeCd()).isEqualTo(CredentialType.KAKAO);
        assertThat(saved.getValue().getOffrMbrNo()).isEqualTo("999");
        assertThat(saved.getValue().getLgnId()).isNull();
        assertThat(saved.getValue().getPswdHash()).isNull();
        assertThat(REQUEST.toString()).doesNotContain(REQUEST.authorizationCode());
    }

    @Test
    void 관리자_권한으로는_연동할_수_없다() {
        var admin = new AuthUser(10L, UserRole.ADMIN, null, null);
        assertThatThrownBy(() -> service.link(admin, SESSION_ID, REQUEST))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.FORBIDDEN));
        verifyNoInteractions(members, credentials, kakao, sessions);
    }

    @Test
    void 세션_헤더가_없으면_카카오_호출_전에_401을_반환한다() {
        assertThatThrownBy(() -> service.link(USER, " ", REQUEST))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.UNAUTHENTICATED));
        verifyNoInteractions(members, credentials, kakao, sessions);
    }

    @Test
    void 허용되지_않은_리다이렉트_주소는_카카오_호출_전에_400을_반환한다() {
        var disallowed = new KakaoLinkRequest("test-code", "https://evil.example/callback");
        assertThatThrownBy(() -> service.link(USER, SESSION_ID, disallowed))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.VALIDATION_FAILED));
        verifyNoInteractions(members, credentials, kakao, sessions);
    }

    @Test
    void DB_트랜잭션_타임아웃이_발생하면_503을_반환하고_락을_해제한다() {
        prepareLink(MemberStatus.ACTIVE);
        when(credentials.saveAndFlush(any())).thenThrow(new QueryTimeoutException("lock wait timeout"));
        assertFailure(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        verify(sessions).releaseMemberLifecycleLock(eq(10L), anyString());
    }

    @Test
    void 트랜잭션_제한시간_예외가_발생하면_503을_반환하고_락을_해제한다() {
        prepareLink(MemberStatus.ACTIVE);
        when(credentials.saveAndFlush(any())).thenThrow(new TransactionTimedOutException("tx timeout"));
        assertFailure(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        verify(sessions).releaseMemberLifecycleLock(eq(10L), anyString());
    }

    @Test
    void 카카오_외부_호출_도중_세션이_교체되면_저장하지_않고_401을_반환한다() {
        when(members.findById(10L)).thenReturn(member(MemberStatus.ACTIVE));
        when(kakao.fetchKakaoUserId("test-code", "app://callback")).thenReturn("999");
        SessionSnapshot replaced = new SessionSnapshot("sid-new-device", "USER", "device-2");
        when(sessions.findSession(10L)).thenReturn(Optional.of(ACTIVE_SESSION), Optional.of(replaced));

        assertFailure(CommonErrorCode.UNAUTHENTICATED);
        verify(members, never()).findByIdForUpdate(anyLong());
        verify(credentials, never()).saveAndFlush(any());
        verify(sessions).releaseMemberLifecycleLock(eq(10L), anyString());
    }

    @Test
    void 카카오_외부_호출_도중_로그아웃되면_저장하지_않고_401을_반환한다() {
        when(members.findById(10L)).thenReturn(member(MemberStatus.ACTIVE));
        when(kakao.fetchKakaoUserId("test-code", "app://callback")).thenReturn("999");
        when(sessions.findSession(10L)).thenReturn(Optional.of(ACTIVE_SESSION), Optional.empty());

        assertFailure(CommonErrorCode.UNAUTHENTICATED);
        verify(members, never()).findByIdForUpdate(anyLong());
        verify(credentials, never()).saveAndFlush(any());
        verify(sessions).releaseMemberLifecycleLock(eq(10L), anyString());
    }

    @ParameterizedTest
    @CsvSource({"WITHDRAWN, ACCOUNT_WITHDRAWN", "SUSPENDED, ACCOUNT_SUSPENDED", "PENDING, FORBIDDEN", "EXPIRED, FORBIDDEN"})
    void 활성_상태가_아니면_카카오_호출_전에_거절한다(MemberStatus status, String error) {
        when(members.findById(10L)).thenReturn(member(status));
        assertFailure(error.equals("FORBIDDEN") ? CommonErrorCode.FORBIDDEN : UserErrorCode.valueOf(error));
        verifyNoInteractions(credentials, kakao);
    }

    @Test
    void 회원이_없으면_인가_코드를_사용하지_않는다() {
        assertFailure(UserErrorCode.MEMBER_NOT_FOUND);
        verifyNoInteractions(credentials, kakao);
    }

    @Test
    void 이미_연동한_회원은_인가_코드를_사용하지_않는다() {
        when(members.findById(10L)).thenReturn(member(MemberStatus.ACTIVE));
        when(credentials.existsByMbrSnAndCertTypeCd(10L, CredentialType.KAKAO)).thenReturn(true);
        assertFailure(UserErrorCode.KAKAO_ALREADY_LINKED);
        verifyNoInteractions(kakao);
    }

    @Test
    void 카카오_인증_실패시_저장하지_않는다() {
        when(members.findById(10L)).thenReturn(member(MemberStatus.ACTIVE));
        when(kakao.fetchKakaoUserId("test-code", "app://callback"))
            .thenThrow(new BusinessException(UserErrorCode.KAKAO_AUTH_FAILED));
        assertFailure(UserErrorCode.KAKAO_AUTH_FAILED);
        verify(members, never()).findByIdForUpdate(10L);
        verify(credentials, never()).saveAndFlush(any());
    }

    @Test
    void 외부_호출_중_정지된_회원은_저장_직전에_거절한다() {
        prepareLink(MemberStatus.SUSPENDED);
        assertFailure(UserErrorCode.ACCOUNT_SUSPENDED);
        verify(credentials, never()).saveAndFlush(any());
        verify(sessions).releaseMemberLifecycleLock(eq(10L), anyString());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void 같은_회원이나_같은_카카오_번호의_동시_연동은_충돌이다(boolean sameMember) {
        prepareLink(MemberStatus.ACTIVE);
        when(credentials.existsByMbrSnAndCertTypeCd(10L, CredentialType.KAKAO)).thenReturn(false, sameMember);
        when(credentials.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("중복"));
        if (!sameMember) {
            when(credentials.findByCertTypeCdAndOffrMbrNo(CredentialType.KAKAO, "999"))
                .thenReturn(Optional.of(MemberCredential.builder().mbrSn(11L).build()));
        }
        assertFailure(UserErrorCode.KAKAO_ALREADY_LINKED);
        verify(sessions).releaseMemberLifecycleLock(eq(10L), anyString());
    }

    @Test
    void 다른_무결성_오류를_중복으로_처리하지_않는다() {
        prepareLink(MemberStatus.ACTIVE);
        var failure = new DataIntegrityViolationException("기타 무결성 오류");
        when(credentials.saveAndFlush(any())).thenThrow(failure);
        assertThatThrownBy(() -> service.link(USER, SESSION_ID, REQUEST)).isSameAs(failure);
        verify(sessions).releaseMemberLifecycleLock(eq(10L), anyString());
    }

    private void prepareLink(MemberStatus finalStatus) {
        when(members.findById(10L)).thenReturn(member(MemberStatus.ACTIVE));
        when(kakao.fetchKakaoUserId("test-code", "app://callback")).thenReturn("999");
        when(members.findByIdForUpdate(10L)).thenReturn(member(finalStatus));
    }

    private Optional<Member> member(MemberStatus status) {
        return Optional.of(Member.builder().sttsCd(status).build());
    }

    private void assertFailure(ErrorCode expected) {
        assertThatThrownBy(() -> service.link(USER, SESSION_ID, REQUEST))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(expected));
    }
}
