package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.LoginRequest;
import com.br.user.dto.LoginResponse;
import com.br.user.entity.CredentialType;
import com.br.user.entity.MemberCredential;
import com.br.user.repository.LoginFailureRepository;
import com.br.user.repository.MemberCredentialRepository;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * API-USR-11 일반 로그인(ID/PW) 인증 서비스.
 *
 * <p>MariaDB 대소문자 비구분 콜레이션 및 만료 PENDING 아이디 재할당을 고려해,
 * 자격증명을 먼저 조회한 뒤 존재하는 계정은 자격증명 ID({@code cred:{sn}}) 기준으로,
 * 미존재 아이디는 소문자 정규화 HMAC({@code id:{hmac}}) 기준으로 BCrypt 검증 전에 시도 횟수를 원자 선점한다.
 */
@Service
@RequiredArgsConstructor
public class AuthService {

    /** 계정별 연속 로그인 실패 허용 상한 (도달 시 429 RATE_LIMITED) */
    static final long MAX_LOGIN_FAILURES = 5L;

    /** 실패 카운터 고정 윈도우 TTL: 15분 */
    static final Duration LOGIN_FAILURE_WINDOW = Duration.ofMinutes(15);

    /** BCrypt 입력 상한(UTF-8 72바이트) */
    private static final int BCRYPT_MAX_BYTES = 72;

    /** 미존재 아이디에도 동일한 BCrypt 검증 비용을 적용하기 위한 고정 더미 해시(cost 10) */
    private static final String DUMMY_BCRYPT_HASH =
        "$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy";

    private final MemberCredentialRepository memberCredentialRepository;
    private final LoginFailureRepository loginFailureRepository;
    private final PiiCryptoService piiCryptoService;
    private final PasswordEncoder passwordEncoder;
    private final LoginSessionService loginSessionService;

    public LoginResponse login(LoginRequest request, String rawDeviceId) {
        String normalizedLoginId = request.loginId().strip();
        String rawPassword = request.password();

        // 1단계: LOCAL 자격증명 조회 후 카운터 식별 키 결정 (존재 계정은 cred:{sn}, 미존재는 소문자 정규화 HMAC)
        Optional<MemberCredential> credentialOpt =
            memberCredentialRepository.findByCertTypeCdAndLgnId(CredentialType.LOCAL, normalizedLoginId);

        String failureSubjectKey = credentialOpt
            .map(cred -> "cred:" + cred.getSn())
            .orElseGet(() -> "id:" + piiCryptoService.hmacSha256Hex(normalizedLoginId.toLowerCase(Locale.ROOT)));

        // 2단계: BCrypt 검증 전 계정별 시도 횟수 원자 선점 (동시 요청 5회 초과 검증 차단)
        final long attemptCount;
        try {
            attemptCount = loginFailureRepository.reserveAttempt(
                failureSubjectKey,
                MAX_LOGIN_FAILURES,
                LOGIN_FAILURE_WINDOW
            );
        } catch (DataAccessException e) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (attemptCount < 0) {
            throw new BusinessException(CommonErrorCode.RATE_LIMITED);
        }

        // 3단계: BCrypt 검증 (미존재 아이디도 동일 비용 더미 검증으로 타이밍 공격 완화)
        boolean passwordWithinLimit = rawPassword.getBytes(StandardCharsets.UTF_8).length <= BCRYPT_MAX_BYTES;
        if (credentialOpt.isEmpty()) {
            if (passwordWithinLimit) {
                passwordEncoder.matches(rawPassword, DUMMY_BCRYPT_HASH);
            }
            throwFailureException(attemptCount);
        }

        MemberCredential credential = credentialOpt.get();
        if (!passwordWithinLimit
            || credential.getPswdHash() == null
            || !passwordEncoder.matches(rawPassword, credential.getPswdHash())) {
            throwFailureException(attemptCount);
        }

        // 4단계: 비밀번호 검증 성공 → 선점된 실패 카운터 초기화
        try {
            loginFailureRepository.clearFailures(failureSubjectKey);
        } catch (DataAccessException e) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }

        // 5단계: 공통 세션 발급 파이프라인 호출 (일반 로그인은 PENDING 허용)
        return loginSessionService.issueSession(
            credential.getMbrSn(),
            credential.getSn(),
            rawDeviceId,
            true
        );
    }

    private static void throwFailureException(long attemptCount) {
        if (attemptCount >= MAX_LOGIN_FAILURES) {
            throw new BusinessException(CommonErrorCode.RATE_LIMITED);
        }
        throw new BusinessException(UserErrorCode.LOGIN_FAILED);
    }
}
