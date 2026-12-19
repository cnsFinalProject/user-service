package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.LoginIdAvailabilityResponse;
import com.br.user.dto.SignupIdentityRequest;
import com.br.user.dto.SignupStartRequest;
import com.br.user.dto.SignupStartResponse;
import com.br.user.dto.TermsAgreementRequest;
import com.br.user.dto.TermsAgreementResponse;
import com.br.user.dto.TermsListResponse;
import com.br.user.dto.TokenPair;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.TermsCode;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.SignupReservationRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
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
    private final TermsCatalog termsCatalog;
    private final MemberRepository memberRepository;
    private final MemberCredentialRepository memberCredentialRepository;
    private final SignupReservationRepository signupReservationRepository;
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

    public void completeIdentityVerification(SignupIdentityRequest request) {
        // TODO: WBS 3.2.1 — API-USR-05 구현 및 테스트 항목:
        //  1) SIGNUP 가입 요청 토큰과 identityVerificationId 1:1 연결 검증
        //  2) 포트원 본인인증 조회(트랜잭션 밖) · 인증 완료 여부/CI 유효성 확인 · 인증 결과 재사용 차단
        //  3) 중복 가입(ACTIVE 409 / 유효 PENDING 재개) 판정 후 DB 4개 표 단일 트랜잭션 저장(PENDING)
        throw new UnsupportedOperationException("TODO: API-USR-05 회원가입 본인인증 및 DB 저장 미구현");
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
