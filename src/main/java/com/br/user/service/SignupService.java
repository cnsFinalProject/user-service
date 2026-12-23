package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.VerifiedIdentity;
import com.br.user.dto.LoginIdAvailabilityResponse;
import com.br.user.dto.SignupIdentityRequest;
import com.br.user.dto.SignupIdentityResponse;
import com.br.user.dto.SignupStartRequest;
import com.br.user.dto.SignupStartResponse;
import com.br.user.dto.TermsAgreementRequest;
import com.br.user.dto.TermsAgreementResponse;
import com.br.user.dto.TermsListResponse;
import com.br.user.dto.TokenPair;
import com.br.user.entity.CredentialType;
import com.br.user.entity.IdentityVerificationPurpose;
import com.br.user.entity.Member;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.MemberStatus;
import com.br.user.entity.TermsCode;
import com.br.user.repository.IdentityVerificationTicket;
import com.br.user.repository.IdentityVerificationTicketRepository;
import com.br.user.repository.IdentityVerificationTicketRepository.SignupCompletionLockResult;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.repository.SignupReservationRepository;
import com.br.user.repository.SignupReservationRepository.AgreedTermsRecord;
import com.br.user.repository.SignupReservationRepository.CompletedSignupRecord;
import com.br.user.repository.SignupReservationRepository.SignupReservation;
import com.br.user.service.SignupPersistenceService.ConfirmedSignup;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 회원가입(API-USR-01~05) 업무 규칙 및 트랜잭션 서비스.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SignupService {

    /** 가입 대기(PENDING) 회원 만료 기한: 생성 후 7일 */
    private static final Duration PENDING_EXPIRATION = Duration.ofDays(7);

    /** ONBOARDING Access Token 유효 기한: 15분 */
    private static final Duration ONBOARDING_ACCESS_TTL = Duration.ofMinutes(15);

    /** JWT exp(초 단위)로 유효한 토큰을 발급하기 위한 최소 잔여 유효 시간 */
    private static final Duration MIN_VALID_TOKEN_TTL = Duration.ofSeconds(1);

    /** 동일 가입 요청의 동시 완료 처리 직렬화 락 TTL */
    private static final Duration COMPLETION_LOCK_TTL = Duration.ofSeconds(30);

    /** 동일 회원 ONBOARDING 재발급(API-USR-05)과 가입 완료(API-USR-08) 직렬화 락 TTL */
    private static final Duration MEMBER_LIFECYCLE_LOCK_TTL = Duration.ofSeconds(15);

    /** 가입 완료 응답 유실 시 '다시 확인하기' 복구 캐시 최대 보관 시간 */
    private static final Duration COMPLETED_RECOVERY_MAX_TTL = Duration.ofMinutes(10);

    /** 성년 판정 기준 연령 및 시간대(KST) */
    private static final int ADULT_AGE_YEARS = 19;
    private static final ZoneId KOREA_ZONE = ZoneId.of("Asia/Seoul");

    /** 가입 요청(API-USR-02) Valkey 임시 예약 기한: 30분 */
    private static final Duration SIGNUP_REQUEST_TTL = Duration.ofMinutes(30);

    /** BCrypt 최대 입력 길이(UTF-8 기준 72바이트 초과 시 BCryptPasswordEncoder가 예외를 던진다) */
    private static final int MAX_PASSWORD_BYTES = 72;

    /** 비밀번호 정책: 8자 이상, 영문 소문자·숫자·특수문자 각 1개 이상 포함, 공백 금지 */
    private static final Pattern PASSWORD_POLICY_PATTERN =
        Pattern.compile("^(?=.*[a-z])(?=.*\\d)(?=.*[^a-zA-Z0-9\\s])\\S{8,}$");

    /** 표준 UUID(8-4-4-4-12) 형식. Java UUID.fromString()의 축약형(예: 1-2-3-4-5) 허용을 차단한다. */
    private static final Pattern STANDARD_UUID_PATTERN =
        Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final IdentityVerificationService identityVerificationService;
    private final IdentityVerificationTicketRepository identityVerificationTicketRepository;
    private final TermsCatalog termsCatalog;
    private final MemberRepository memberRepository;
    private final MemberCredentialRepository memberCredentialRepository;
    private final SignupReservationRepository signupReservationRepository;
    private final MemberSessionRepository memberSessionRepository;
    private final SignupPersistenceService signupPersistenceService;
    private final PiiCryptoService piiCryptoService;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenIssuer jwtTokenIssuer;
    private final Clock clock;

    /**
     * API-USR-01 / F-USR-01 아이디 중복 확인.
     * 조회만으로 예약하지 않으며, 아래 3단계 순서로 사용 가능 여부를 판정한다.
     * 1) Valkey에 30분 임시 예약 중인 아이디인지 확인 → 있으면 즉시 사용 불가
     * 2) MariaDB(tb_mbr_crdnl_m)에 등록된 아이디인지 확인 → 없으면 사용 가능
     * 3) DB에 있더라도 연결된 회원이 7일 지난 PENDING(만료 대상)이면 사용 가능, 그 외는 사용 불가
     */
    @Transactional(readOnly = true)
    public LoginIdAvailabilityResponse checkLoginIdAvailability(String loginId) {
        // 1단계: 다른 사용자가 가입 진행 중(30분 TTL)인 아이디면 DB 조회 없이 바로 차단
        if (signupReservationRepository.existsReservedLoginId(loginId)) {
            return new LoginIdAvailabilityResponse(false);
        }

        // 2~3단계: DB 점유 여부 및 7일 경과 PENDING 만료 판정
        return new LoginIdAvailabilityResponse(!isLoginIdOccupiedInDb(loginId));
    }

    /**
     * API-USR-02 / F-USR-01 회원가입 시작.
     * USER(tb_mbr_m)를 아직 생성하지 않고, Valkey에 아이디를 30분 임시 예약한 뒤
     * 약관 동의(04)·본인인증(05)에만 쓸 수 있는 SIGNUP 전용 토큰을 발급한다.
     */
    @Transactional(readOnly = true)
    public SignupStartResponse startSignup(SignupStartRequest request) {
        // 1단계: 비밀번호 정책(8자 이상, 소문자/숫자/특수문자, UTF-8 72바이트 이하) 및 확인 일치 검증
        if (!isValidPassword(request.password())) {
            throw new BusinessException(UserErrorCode.PASSWORD_POLICY);
        }
        if (!request.password().equals(request.passwordConfirm())) {
            throw new BusinessException(UserErrorCode.PASSWORD_CONFIRM_MISMATCH);
        }

        // 2단계: DB에 이미 유효하게 점유된 아이디인지 확인 (7일 지난 PENDING은 재가입 허용)
        if (isLoginIdOccupiedInDb(request.loginId())) {
            throw new BusinessException(UserErrorCode.LOGIN_ID_TAKEN);
        }

        // 3단계: 가입 요청 ID(UUID)와 BCrypt 해시, SIGNUP 전용 토큰 생성
        String signupId = UUID.randomUUID().toString();
        String passwordHash = passwordEncoder.encode(request.password());
        TokenPair tokens = jwtTokenIssuer.issueSignupTokens(signupId, SIGNUP_REQUEST_TTL);
        String refreshTokenHash = jwtTokenIssuer.hashRefreshToken(tokens.refreshToken());
        Instant expiresAt = Instant.now(clock).plus(SIGNUP_REQUEST_TTL);

        // 4단계: Valkey SET NX EX(30분)으로 원자적 아이디 선점 및 가입 요청 저장
        boolean reserved = signupReservationRepository.reserveSignup(
            signupId,
            request.loginId(),
            passwordHash,
            refreshTokenHash,
            expiresAt,
            SIGNUP_REQUEST_TTL
        );
        if (!reserved) {
            throw new BusinessException(UserErrorCode.LOGIN_ID_TAKEN);
        }

        return new SignupStartResponse("TERMS", tokens);
    }

    /**
     * API-USR-03 / F-USR-07 약관 목록 조회 (SIGNUP | OPENBANKING).
     */
    public TermsListResponse getTerms(String scope) {
        return new TermsListResponse(termsCatalog.findByScope(scope));
    }

    /**
     * API-USR-04 / F-USR-07 회원가입 필수 약관 3종 동의 및 서버 본인인증 ID 발급.
     * - Gateway가 typ=SIGNUP 토큰에서 주입한 X-Signup-Id를 검증한다.
     * - 필수 약관 3종(SERVICE, PRIVACY, ESIGN) 동의 및 최신 버전 일치를 검증한다.
     * - Valkey 가입 요청 예약에 동의 시각을 기록(잔여 TTL 유지)하고, 목적(SIGNUP)에 바인딩된 본인인증 ID를 반환한다.
     */
    public TermsAgreementResponse agreeTerms(String signupId, TermsAgreementRequest request) {
        String validSignupId = validateSignupId(signupId);
        Map<TermsCode, String> agreedTerms = termsCatalog.validateSignupAgreements(request.agreements());

        Instant now = Instant.now(clock);
        Instant agreedAt = signupReservationRepository.recordTermsAgreement(validSignupId, agreedTerms, now)
            .orElseThrow(() -> new BusinessException(UserErrorCode.SIGNUP_EXPIRED));

        String identityVerificationId = identityVerificationService.issueForSignup(validSignupId);
        return new TermsAgreementResponse(agreedAt, "IDENTITY", identityVerificationId);
    }

    private static String validateSignupId(String signupId) {
        if (signupId == null || signupId.isBlank()) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
        String stripped = signupId.strip();
        if (!STANDARD_UUID_PATTERN.matcher(stripped).matches()) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
        return stripped;
    }

    /**
     * API-USR-05 / F-USR-05 가입 본인인증 완료 검증 및 PENDING 회원 확정.
     *
     * <p>실행 순서:
     * 1) 가입 완료 응답 유실 복구 캐시({signup}:completed:{signupId}) 확인 — 일치 시 유효 PENDING 재검증 후 200 복구
     * 2) X-Signup-Id, 가입 예약(410 SIGNUP_EXPIRED), 약관 동의(422 TERMS_REQUIRED), 티켓 일치(422 IDENTITY_NOT_VERIFIED) 사전 검증
     * 3) DB 트랜잭션 밖에서 포트원 V2 단건 재조회(503 UPSTREAM_UNAVAILABLE 시 예약·티켓 유지)
     * 4) 포트원 조회 직후 단일 Lua로 예약·티켓 재검증 및 완료 처리 락 원자 획득(경합 시 503 재시도 유도)
     * 5) KST 기준 만 19세 미만 검사(422 UNDERAGE 시 예약·아이디 점유·티켓 즉시 해제)
     * 6) 단일 DB 트랜잭션으로 CI·아이디·전화번호 중복 판정 및 4개 테이블 저장(PENDING 확정 또는 기존 PENDING 재개)
     * 7) 고정 PENDING 절대 만료 시각 기준으로 ONBOARDING TokenPair 발급 및 Valkey session:{memberSn} 저장 후
     *    단기 복구 캐시 저장 → 가입 예약·티켓 1회 소비
     */
    public SignupIdentityResponse completeIdentityVerification(String signupId, SignupIdentityRequest request) {
        return completeIdentityVerification(signupId, null, request);
    }

    public SignupIdentityResponse completeIdentityVerification(
        String signupId,
        String rawDeviceId,
        SignupIdentityRequest request
    ) {
        String validSignupId = validateSignupId(signupId);
        String requestedVerificationId = request.identityVerificationId().strip();

        // 0단계: 이전 완료 응답 유실 후 동일 가입 요청으로 '다시 확인하기' 재시도 시 복구
        Optional<CompletedSignupRecord> completed = signupReservationRepository.findCompletedSignup(validSignupId);
        if (completed.isPresent()) {
            return recoverCompletedSignup(validSignupId, completed.get(), requestedVerificationId, rawDeviceId);
        }

        // 1단계: 가입 예약 · 약관 동의 · 발급 티켓 일치 사전 확인 (소비 전 조회만 수행)
        SignupReservation reservation = signupReservationRepository.findReservation(validSignupId)
            .orElseThrow(() -> new BusinessException(UserErrorCode.SIGNUP_EXPIRED));
        AgreedTermsRecord agreedTerms = signupReservationRepository.findTermsAgreement(validSignupId)
            .orElseThrow(() -> new BusinessException(UserErrorCode.TERMS_REQUIRED));

        IdentityVerificationTicket ticket = identityVerificationTicketRepository.findSignupTicket(validSignupId)
            .orElseThrow(() -> new BusinessException(UserErrorCode.IDENTITY_NOT_VERIFIED));
        if (ticket.purpose() != IdentityVerificationPurpose.SIGNUP
            || !validSignupId.equals(ticket.ownerId())
            || !requestedVerificationId.equals(ticket.identityVerificationId())) {
            throw new BusinessException(UserErrorCode.IDENTITY_NOT_VERIFIED);
        }

        // 2단계: 외부 포트원 V2 조회 (DB 트랜잭션·락 밖 — 503 시 예약·티켓 유지)
        VerifiedIdentity verified = identityVerificationService.verifyForSignup(requestedVerificationId);

        // 3단계: 포트원 조회 직후 예약·티켓 유효성 재검증 + 완료 처리 원자 락 획득
        String lockToken = UUID.randomUUID().toString();
        SignupCompletionLockResult lockResult = identityVerificationTicketRepository.acquireSignupCompletionLock(
            validSignupId,
            requestedVerificationId,
            lockToken,
            COMPLETION_LOCK_TTL
        );
        if (lockResult == SignupCompletionLockResult.EXPIRED) {
            throw new BusinessException(UserErrorCode.SIGNUP_EXPIRED);
        }
        if (lockResult == SignupCompletionLockResult.TICKET_INVALID) {
            throw new BusinessException(UserErrorCode.IDENTITY_NOT_VERIFIED);
        }
        if (lockResult == SignupCompletionLockResult.LOCKED) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }

        try {
            // 4단계: 성년(만 19세 이상, KST 기준) 검사 — 미만 시 가입 요청·임시 아이디 예약·티켓 종료
            Instant now = Instant.now(clock);
            if (!isAdult(verified.birthDate(), now)) {
                identityVerificationTicketRepository.consumeSignupTicket(validSignupId, requestedVerificationId);
                signupReservationRepository.releaseReservation(validSignupId, reservation.loginId());
                throw new BusinessException(UserErrorCode.UNDERAGE);
            }

            // 5단계: 개인정보 해시·암호화 및 단일 DB 트랜잭션 확정 (충돌 재판정 예외도 동일하게 정리)
            String ciHash = piiCryptoService.hashCi(verified.ci());
            String phoneHash = piiCryptoService.hashPhone(verified.phoneNumber());
            byte[] phoneEnc = piiCryptoService.encryptPhone(verified.phoneNumber());

            ConfirmedSignup confirmed = confirmWithConflictResolution(
                validSignupId,
                requestedVerificationId,
                reservation,
                agreedTerms,
                verified,
                ciHash,
                phoneHash,
                phoneEnc,
                now
            );

            // 6단계: 발급 직전 시각 기준 절대 PENDING 만료 시각(memberCreatedAt + 7일) 검증
            // 이미 실제 만료된 경우에만 실제 현재 시각(issueNow)으로 1회 재판정하고, 1초 미만 임박 시 조기 만료 없이 거절한다.
            Instant issueNow = Instant.now(clock);
            Instant pendingExpiresAt = confirmed.memberCreatedAt().plus(PENDING_EXPIRATION);
            if (!pendingExpiresAt.isAfter(issueNow)) {
                confirmed = confirmWithConflictResolution(
                    validSignupId,
                    requestedVerificationId,
                    reservation,
                    agreedTerms,
                    verified,
                    ciHash,
                    phoneHash,
                    phoneEnc,
                    issueNow
                );
                issueNow = Instant.now(clock);
                pendingExpiresAt = confirmed.memberCreatedAt().plus(PENDING_EXPIRATION);
            }
            if (Duration.between(issueNow, pendingExpiresAt).compareTo(MIN_VALID_TOKEN_TTL) < 0) {
                throw new BusinessException(UserErrorCode.SIGNUP_EXPIRED);
            }

            // 7단계: 회원 생애주기 락 획득 → 가입 완료 락 재확인 → DB 최신 PENDING 재조회 → USER 비덮어쓰기 Lua로 ONBOARDING 저장
            String memberLockToken = UUID.randomUUID().toString();
            final boolean memberLockAcquired;
            try {
                memberLockAcquired = memberSessionRepository.acquireMemberLifecycleLock(
                    confirmed.memberSn(),
                    memberLockToken,
                    MEMBER_LIFECYCLE_LOCK_TTL
                );
            } catch (DataAccessException e) {
                throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
            }
            if (!memberLockAcquired) {
                throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
            }

            final TokenPair onboardingTokens;
            final Instant savedIssueNow;
            try {
                if (!identityVerificationTicketRepository.isSignupCompletionLockHeldBy(validSignupId, lockToken)) {
                    throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
                }

                Member latestMember = memberRepository.findById(confirmed.memberSn())
                    .orElseThrow(() -> new BusinessException(UserErrorCode.SIGNUP_EXPIRED));
                if (isAlreadyRegisteredStatus(latestMember.getSttsCd())) {
                    cleanupSignupReservationAndTicket(validSignupId, requestedVerificationId, reservation.loginId());
                    throw duplicateIdentityException(latestMember);
                }
                savedIssueNow = Instant.now(clock);
                Instant latestPendingExpiresAt = latestMember.getCrtDt().plus(PENDING_EXPIRATION);
                if (latestMember.getSttsCd() != MemberStatus.PENDING
                    || Duration.between(savedIssueNow, latestPendingExpiresAt).compareTo(MIN_VALID_TOKEN_TTL) < 0) {
                    throw new BusinessException(UserErrorCode.SIGNUP_EXPIRED);
                }

                onboardingTokens = issueAndSaveOnboardingSessionIfNotUser(
                    latestMember.getSn(),
                    savedIssueNow,
                    latestPendingExpiresAt,
                    rawDeviceId
                ).orElseThrow(() -> new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE));
            } finally {
                releaseMemberLifecycleLockSafely(confirmed.memberSn(), memberLockToken);
            }

            Duration recoveryTtl = computeRecoveryTtl(reservation.expiresAt(), savedIssueNow);
            if (recoveryTtl.toMillis() > 0) {
                signupReservationRepository.saveCompletedSignup(
                    validSignupId,
                    new CompletedSignupRecord(requestedVerificationId, confirmed.memberSn(), confirmed.resumeLoginId()),
                    recoveryTtl
                );
            }

            cleanupSignupReservationAndTicket(validSignupId, requestedVerificationId, reservation.loginId());

            return new SignupIdentityResponse(
                "PENDING",
                "ACCOUNT",
                verified.name().strip(),
                PersonalInfoMasker.maskBirthDate(verified.birthDate()),
                PersonalInfoMasker.maskPhone(verified.phoneNumber()),
                onboardingTokens,
                confirmed.resumeLoginId()
            );
        } finally {
            releaseSignupCompletionLockSafely(validSignupId, lockToken);
        }
    }

    private ConfirmedSignup confirmWithConflictResolution(
        String signupId,
        String requestedVerificationId,
        SignupReservation reservation,
        AgreedTermsRecord agreedTerms,
        VerifiedIdentity verified,
        String ciHash,
        String phoneHash,
        byte[] phoneEnc,
        Instant now
    ) {
        try {
            try {
                return signupPersistenceService.confirmPendingMember(
                    reservation,
                    agreedTerms,
                    verified,
                    ciHash,
                    phoneHash,
                    phoneEnc,
                    now,
                    PENDING_EXPIRATION
                );
            } catch (DataIntegrityViolationException e) {
                return signupPersistenceService.resolveConflictAfterIntegrityViolation(
                    ciHash,
                    phoneHash,
                    reservation.loginId(),
                    now,
                    PENDING_EXPIRATION
                );
            }
        } catch (BusinessException e) {
            if (e.getErrorCode() == UserErrorCode.DUPLICATE_IDENTITY) {
                cleanupSignupReservationAndTicket(signupId, requestedVerificationId, reservation.loginId());
            }
            throw e;
        }
    }

    private SignupIdentityResponse recoverCompletedSignup(
        String signupId,
        CompletedSignupRecord completed,
        String requestedVerificationId,
        String rawDeviceId
    ) {
        if (!completed.identityVerificationId().equals(requestedVerificationId)) {
            throw new BusinessException(UserErrorCode.IDENTITY_NOT_VERIFIED);
        }
        String lockToken = UUID.randomUUID().toString();
        if (!identityVerificationTicketRepository.acquireSignupRecoveryLock(signupId, lockToken, COMPLETION_LOCK_TTL)) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        try {
            String memberLockToken = UUID.randomUUID().toString();
            final boolean memberLockAcquired;
            try {
                memberLockAcquired = memberSessionRepository.acquireMemberLifecycleLock(
                    completed.memberSn(),
                    memberLockToken,
                    MEMBER_LIFECYCLE_LOCK_TTL
                );
            } catch (DataAccessException e) {
                throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
            }
            if (!memberLockAcquired) {
                throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
            }

            final Member member;
            final String decryptedPhone;
            final TokenPair onboardingTokens;
            try {
                if (!identityVerificationTicketRepository.isSignupCompletionLockHeldBy(signupId, lockToken)) {
                    throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
                }

                member = memberRepository.findById(completed.memberSn())
                    .orElseThrow(() -> new BusinessException(UserErrorCode.SIGNUP_EXPIRED));
                Instant issueNow = Instant.now(clock);
                Instant pendingExpiresAt = member.getCrtDt().plus(PENDING_EXPIRATION);
                if (member.getSttsCd() != MemberStatus.PENDING
                    || Duration.between(issueNow, pendingExpiresAt).compareTo(MIN_VALID_TOKEN_TTL) < 0) {
                    throw new BusinessException(UserErrorCode.SIGNUP_EXPIRED);
                }

                decryptedPhone = piiCryptoService.decryptPhone(member.getTelnoEnc());
                onboardingTokens = issueAndSaveOnboardingSessionIfNotUser(member.getSn(), issueNow, pendingExpiresAt, rawDeviceId)
                    .orElseThrow(() -> new BusinessException(UserErrorCode.SIGNUP_EXPIRED));
            } finally {
                releaseMemberLifecycleLockSafely(completed.memberSn(), memberLockToken);
            }

            // 이전 완료 직후 정리 단계만 실패해 남아 있을 수 있는 예약·티켓을 멱등하게 정리한다.
            signupReservationRepository.findReservation(signupId).ifPresent(remaining ->
                cleanupSignupReservationAndTicket(signupId, requestedVerificationId, remaining.loginId())
            );

            return new SignupIdentityResponse(
                "PENDING",
                "ACCOUNT",
                member.getRlnm(),
                PersonalInfoMasker.maskBirthDate(member.getBrdt()),
                PersonalInfoMasker.maskPhone(decryptedPhone),
                onboardingTokens,
                completed.resumeLoginId()
            );
        } finally {
            releaseSignupCompletionLockSafely(signupId, lockToken);
        }
    }

    private Optional<TokenPair> issueAndSaveOnboardingSessionIfNotUser(
        Long memberSn,
        Instant issueNow,
        Instant pendingExpiresAt,
        String rawDeviceId
    ) {
        Instant maxAccessExpiresAt = issueNow.plus(ONBOARDING_ACCESS_TTL);
        Instant accessExpiresAt = pendingExpiresAt.isBefore(maxAccessExpiresAt)
            ? pendingExpiresAt
            : maxAccessExpiresAt;
        String sessionId = UUID.randomUUID().toString();
        TokenPair onboardingTokens = jwtTokenIssuer.issueOnboardingTokens(
            memberSn,
            sessionId,
            issueNow,
            accessExpiresAt,
            pendingExpiresAt
        );
        final boolean saved;
        try {
            saved = rawDeviceId == null
                ? memberSessionRepository.saveOnboardingSessionIfNotUser(
                    memberSn,
                    sessionId,
                    jwtTokenIssuer.hashRefreshToken(onboardingTokens.refreshToken()),
                    pendingExpiresAt,
                    issueNow
                )
                : memberSessionRepository.saveOnboardingSessionIfNotUser(
                    memberSn,
                    sessionId,
                    jwtTokenIssuer.hashRefreshToken(onboardingTokens.refreshToken()),
                    rawDeviceId,
                    pendingExpiresAt,
                    issueNow
                );
        } catch (DataAccessException e) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        return saved ? Optional.of(onboardingTokens) : Optional.empty();
    }

    private void cleanupSignupReservationAndTicket(String signupId, String verificationId, String loginId) {
        identityVerificationTicketRepository.consumeSignupTicket(signupId, verificationId);
        signupReservationRepository.releaseReservation(signupId, loginId);
    }

    private void releaseMemberLifecycleLockSafely(Long memberSn, String lockToken) {
        try {
            memberSessionRepository.releaseMemberLifecycleLock(memberSn, lockToken);
        } catch (DataAccessException e) {
            log.warn("회원 생애주기 락 해제 중 Valkey 오류 발생 (TTL 만료로 자동 해제 예정): memberSn={}", memberSn, e);
        }
    }

    private void releaseSignupCompletionLockSafely(String signupId, String lockToken) {
        try {
            identityVerificationTicketRepository.releaseSignupCompletionLock(signupId, lockToken);
        } catch (DataAccessException e) {
            log.warn("가입 완료 락 해제 중 Valkey 오류 발생 (TTL 만료로 자동 해제 예정)", e);
        }
    }

    private static boolean isAlreadyRegisteredStatus(MemberStatus status) {
        return status == MemberStatus.ACTIVE
            || status == MemberStatus.SUSPENDED
            || status == MemberStatus.WITHDRAWN;
    }

    private BusinessException duplicateIdentityException(Member existing) {
        Optional<String> masked = memberCredentialRepository
            .findByMbrSnAndCertTypeCd(existing.getSn(), CredentialType.LOCAL)
            .map(MemberCredential::getLgnId)
            .map(PersonalInfoMasker::maskLoginId)
            .filter(s -> !s.isBlank());
        if (masked.isPresent()) {
            return new BusinessException(
                UserErrorCode.DUPLICATE_IDENTITY,
                Map.of("maskedLoginId", masked.get())
            );
        }
        return new BusinessException(UserErrorCode.DUPLICATE_IDENTITY);
    }

    private static Duration computeRecoveryTtl(Instant reservationExpiresAt, Instant now) {
        Duration remaining = Duration.between(now, reservationExpiresAt);
        if (remaining.isZero() || remaining.isNegative()) {
            return Duration.ZERO;
        }
        return remaining.compareTo(COMPLETED_RECOVERY_MAX_TTL) < 0 ? remaining : COMPLETED_RECOVERY_MAX_TTL;
    }

    private static boolean isAdult(LocalDate birthDate, Instant now) {
        LocalDate todayKst = now.atZone(KOREA_ZONE).toLocalDate();
        return !birthDate.plusYears(ADULT_AGE_YEARS).isAfter(todayKst);
    }

    /** 비밀번호 형식 정책과 BCrypt 72바이트 상한(UTF-8 기준)을 함께 검사한다. */
    private boolean isValidPassword(String password) {
        return PASSWORD_POLICY_PATTERN.matcher(password).matches()
            && password.getBytes(StandardCharsets.UTF_8).length <= MAX_PASSWORD_BYTES;
    }

    /** DB에서 해당 아이디가 유효하게 점유 중인지 확인한다 (7일 경과 PENDING은 점유 해제 대상). */
    private boolean isLoginIdOccupiedInDb(String loginId) {
        Optional<MemberCredential> existingCredential = memberCredentialRepository.findByLgnId(loginId);
        if (existingCredential.isEmpty()) {
            return false;
        }
        Instant pendingCutoff = Instant.now(clock).minus(PENDING_EXPIRATION);
        boolean expiredPending = memberRepository.findById(existingCredential.get().getMbrSn())
            .map(member -> member.isPendingExpired(pendingCutoff))
            .orElse(true);
        return !expiredPending;
    }
}
