package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.PasswordVerificationRequest;
import com.br.user.dto.PasswordVerificationResponse;
import com.br.user.entity.CredentialType;
import com.br.user.entity.Member;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.LoginFailureRepository;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.PasswordVerificationTokenRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * API-USR-24 현재 비밀번호 확인(POST /api/v1/me/password/verifications) 서비스.
 *
 * <p>보안 및 동시성 원칙:
 * <ul>
 *   <li>BCrypt 검증 전 {@code pwdverify:{memberSn}} 키로 5회/15분 시도 횟수를 원자 선점해 브루트포스를 차단한다.</li>
 *   <li>검증 전 비밀번호 확인 토큰 세대(generation)를 확보하고, BCrypt 통과 후 세대가 일치할 때만
 *       5분 1회용 토큰을 발급해 검증 중 비밀번호 변경과의 경합을 차단한다.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PasswordVerificationService {

    /** 비밀번호 확인 토큰 유효 시간: 5분 */
    public static final Duration VERIFICATION_TOKEN_TTL = Duration.ofMinutes(5);

    /** 연속 비밀번호 확인 실패 허용 상한 (5회째 실패부터 429 RATE_LIMITED) */
    static final long MAX_FAILURES = 5L;

    /** 실패 카운터 윈도우 TTL: 15분 */
    static final Duration FAILURE_WINDOW = Duration.ofMinutes(15);

    private static final int BCRYPT_MAX_BYTES = 72;

    private final MemberRepository memberRepository;
    private final MemberCredentialRepository memberCredentialRepository;
    private final LoginFailureRepository loginFailureRepository;
    private final PasswordVerificationTokenRepository tokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    public PasswordVerificationResponse verifyCurrentPassword(
        long memberSn,
        PasswordVerificationRequest request
    ) {
        if (memberSn <= 0) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }

        // 1단계: DB 비밀번호 해시 조회 전에 현재 토큰 세대(generation)를 먼저 확보한다.
        // 해시 조회 후 세대를 읽으면 비밀번호 변경·재설정 직후 구 비밀번호로 새 세대 토큰을 발급하는 경합이 열린다.
        final String expectedGeneration;
        try {
            expectedGeneration = tokenRepository.currentGeneration(memberSn);
        } catch (DataAccessException e) {
            log.error("비밀번호 확인 세대 조회 중 Valkey 오류가 발생했습니다. memberSn={}", memberSn, e);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }

        // 2단계: ACTIVE 회원 및 LOCAL 자격증명 조회
        Member member = memberRepository.findById(memberSn)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.UNAUTHENTICATED));
        validateActiveMember(member);

        MemberCredential credential = memberCredentialRepository
            .findByMbrSnAndCertTypeCd(memberSn, CredentialType.LOCAL)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.FORBIDDEN));
        if (credential.getPswdHash() == null || credential.getPswdHash().isBlank()) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }

        // 3단계: BCrypt 검증 전 실패 시도 횟수 원자 선점
        String failureKey = failureKey(memberSn);
        final long attemptCount;
        try {
            attemptCount = loginFailureRepository.reserveAttempt(failureKey, MAX_FAILURES, FAILURE_WINDOW);
        } catch (DataAccessException e) {
            log.error("비밀번호 확인 사전 검증 중 Valkey 오류가 발생했습니다. memberSn={}", memberSn, e);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (attemptCount < 0) {
            throw new BusinessException(CommonErrorCode.RATE_LIMITED);
        }

        // 3단계: 트랜잭션 밖에서 BCrypt 검증
        String rawPassword = request.password();
        boolean withinLimit = rawPassword.getBytes(StandardCharsets.UTF_8).length <= BCRYPT_MAX_BYTES;
        boolean matched = withinLimit && passwordEncoder.matches(rawPassword, credential.getPswdHash());
        if (!matched) {
            if (attemptCount >= MAX_FAILURES) {
                throw new BusinessException(CommonErrorCode.RATE_LIMITED);
            }
            throw new BusinessException(UserErrorCode.CURRENT_PASSWORD_MISMATCH);
        }

        // 4단계: 성공 시 실패 카운터 초기화 및 세대 일치 조건부 5분 1회용 토큰 발급
        Instant now = Instant.now(clock);
        try {
            loginFailureRepository.clearFailures(failureKey);
            String rawToken = tokenRepository.issueIfGenerationMatches(
                memberSn,
                request.purpose(),
                expectedGeneration,
                now,
                VERIFICATION_TOKEN_TTL
            ).orElseThrow(() -> new BusinessException(CommonErrorCode.INVALID_STATE));
            return new PasswordVerificationResponse(rawToken);
        } catch (DataAccessException e) {
            log.error("비밀번호 확인 토큰 발급 중 Valkey 오류가 발생했습니다. memberSn={}, purpose={}",
                memberSn, request.purpose(), e);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
    }

    public static String failureKey(long memberSn) {
        return "pwdverify:" + memberSn;
    }

    private static void validateActiveMember(Member member) {
        MemberStatus status = member.getSttsCd();
        if (status == MemberStatus.SUSPENDED) {
            throw new BusinessException(UserErrorCode.ACCOUNT_SUSPENDED);
        }
        if (status == MemberStatus.WITHDRAWN || status == MemberStatus.EXPIRED) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
        if (status != MemberStatus.ACTIVE) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
    }
}
