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
import com.br.user.entity.IdentityVerificationPurpose;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.TermsCode;
import com.br.user.repository.IdentityVerificationTicket;
import com.br.user.repository.IdentityVerificationTicketRepository;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.repository.SignupReservationRepository;
import com.br.user.repository.SignupReservationRepository.AgreedTermsRecord;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 회원가입(API-USR-01~05) 업무 규칙 및 트랜잭션 서비스.
 */
@Service
@RequiredArgsConstructor
public class SignupService {

    /** 가입 대기(PENDING) 회원 만료 기한: 생성 후 7일 */
    private static final Duration PENDING_EXPIRATION = Duration.ofDays(7);

    /** ONBOARDING Access Token 유효 기한: 15분 */
    private static final Duration ONBOARDING_ACCESS_TTL = Duration.ofMinutes(15);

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
     * 1) X-Signup-Id, 가입 예약(410 SIGNUP_EXPIRED), 약관 동의(422 TERMS_REQUIRED), 티켓 일치(422 IDENTITY_NOT_VERIFIED) 검증
     * 2) DB 트랜잭션 밖에서 포트원 V2 단건 재조회(503 UPSTREAM_UNAVAILABLE 시 예약·티켓 유지)
     * 3) KST 기준 만 19세 미만 검사(422 UNDERAGE 시 예약·아이디 점유·티켓 즉시 해제)
     * 4) 단일 DB 트랜잭션으로 CI 중복 판정 및 4개 테이블 저장(PENDING 확정 또는 기존 PENDING 재개)
     * 5) ONBOARDING TokenPair(sid 포함) 발급 및 Valkey session:{memberSn} 저장 후 가입 예약·티켓 1회 소비
     */
    public SignupIdentityResponse completeIdentityVerification(String signupId, SignupIdentityRequest request) {
        String validSignupId = validateSignupId(signupId);
        String requestedVerificationId = request.identityVerificationId().strip();

        // 1단계: 가입 예약 · 약관 동의 · 발급 티켓 일치 확인 (소비 전 조회만 수행)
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

        // 2단계: 외부 포트원 V2 조회 (DB 트랜잭션 밖 — 503 시 예약·티켓 유지)
        VerifiedIdentity verified = identityVerificationService.verifyForSignup(requestedVerificationId);

        // 3단계: 성년(만 19세 이상, KST 기준) 검사 — 미만 시 가입 요청·임시 아이디 예약·티켓 종료
        Instant now = Instant.now(clock);
        if (!isAdult(verified.birthDate(), now)) {
            identityVerificationTicketRepository.consumeSignupTicket(validSignupId, requestedVerificationId);
            signupReservationRepository.releaseReservation(validSignupId, reservation.loginId());
            throw new BusinessException(UserErrorCode.UNDERAGE);
        }

        // 4단계: 개인정보 해시·암호화 및 단일 DB 트랜잭션 확정
        String ciHash = piiCryptoService.hashCi(verified.ci());
        String phoneHash = piiCryptoService.hashPhone(verified.phoneNumber());
        byte[] phoneEnc = piiCryptoService.encryptPhone(verified.phoneNumber());

        ConfirmedSignup confirmed;
        try {
            confirmed = signupPersistenceService.confirmPendingMember(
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
            confirmed = signupPersistenceService.resolveConflictAfterIntegrityViolation(
                ciHash,
                reservation.loginId(),
                now,
                PENDING_EXPIRATION
            );
        } catch (BusinessException e) {
            if (e.getErrorCode() == UserErrorCode.DUPLICATE_IDENTITY) {
                identityVerificationTicketRepository.consumeSignupTicket(validSignupId, requestedVerificationId);
                signupReservationRepository.releaseReservation(validSignupId, reservation.loginId());
            }
            throw e;
        }

        // 5단계: DB 커밋 후 ONBOARDING 세션 먼저 저장 → 그 다음 가입 예약·티켓 정리
        Duration remainingPendingTtl = computeRemainingPendingTtl(confirmed.memberCreatedAt(), now);
        Duration accessTtl = remainingPendingTtl.compareTo(ONBOARDING_ACCESS_TTL) < 0
            ? remainingPendingTtl
            : ONBOARDING_ACCESS_TTL;
        String sessionId = UUID.randomUUID().toString();
        TokenPair onboardingTokens = jwtTokenIssuer.issueOnboardingTokens(
            confirmed.memberSn(),
            sessionId,
            accessTtl,
            remainingPendingTtl
        );
        memberSessionRepository.saveSession(
            confirmed.memberSn(),
            sessionId,
            jwtTokenIssuer.hashRefreshToken(onboardingTokens.refreshToken()),
            "ONBOARDING",
            remainingPendingTtl
        );

        identityVerificationTicketRepository.consumeSignupTicket(validSignupId, requestedVerificationId);
        signupReservationRepository.releaseReservation(validSignupId, reservation.loginId());

        return new SignupIdentityResponse(
            "PENDING",
            "ACCOUNT",
            verified.name().strip(),
            PersonalInfoMasker.maskBirthDate(verified.birthDate()),
            PersonalInfoMasker.maskPhone(verified.phoneNumber()),
            onboardingTokens,
            confirmed.resumeLoginId()
        );
    }

    private static boolean isAdult(LocalDate birthDate, Instant now) {
        LocalDate todayKst = now.atZone(KOREA_ZONE).toLocalDate();
        return !birthDate.plusYears(ADULT_AGE_YEARS).isAfter(todayKst);
    }

    private static Duration computeRemainingPendingTtl(Instant memberCreatedAt, Instant now) {
        Duration remaining = Duration.between(now, memberCreatedAt.plus(PENDING_EXPIRATION));
        return remaining.toSeconds() > 0 ? remaining : Duration.ofMinutes(1);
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
