package com.br.user.service;

import com.br.user.client.IdentityVerificationClient;
import com.br.user.client.ResolvedPrimaryAccount;
import com.br.user.client.VerifiedIdentity;
import com.br.user.entity.TermsCode;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.SignupReservationRepository.AgreedTermsRecord;
import com.br.user.repository.SignupReservationRepository.SignupReservation;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 로컬 개발용 회원 8명 시드 (WBS 2.3.14 / INF-09).
 * local 프로필에서만 동작한다. dev 이상은 팀원이 직접 가입하므로 넣지 않는다.
 * 회원 표가 비어 있을 때 한 번만 넣고, 설정이 비어 있으면 경고만 남기고 건너뛴다.
 * 이름과 주계좌는 open-banking-service 시드와 같아야 계좌가 이어진다.
 * 본인인증 값은 MockIdentityVerificationClient가 주므로 로컬 서명 때 CI가 맞는다. 실명은 로그 · 예외에 남기지 않는다.
 */
@Slf4j
@Service
@Profile("local")
@RequiredArgsConstructor
public class SeedService implements ApplicationRunner {

    static final int PEOPLE = 8;
    /** 회원 실명 칸(rlnm)의 길이. */
    private static final int MAX_NAME = 50;
    private static final Duration PENDING_EXPIRATION = Duration.ofDays(7);

    private final MemberRepository memberRepository;
    private final IdentityVerificationClient identityVerificationClient;
    private final SignupPersistenceService signupPersistenceService;
    private final SignupCompletePersistenceService signupCompletePersistenceService;
    private final PiiCryptoService piiCryptoService;
    private final PasswordEncoder passwordEncoder;
    private final Environment environment;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (memberRepository.count() > 0) {
            log.info("회원이 이미 있어 시드를 건너뛴다");
            return;
        }
        List<String> problems = findProblems();
        if (!problems.isEmpty()) {
            log.warn("회원 시드를 넣지 않았다. infrastructure/local/.env 확인: {}", String.join(", ", problems));
            return;
        }
        String passwordHash = passwordEncoder.encode(setting("SEED_MEMBER_PASSWORD"));
        String pinHash = passwordEncoder.encode(setting("SEED_MEMBER_PIN"));
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        for (int n = 1; n <= PEOPLE; n++) {
            join(n, passwordHash, pinHash, now);
        }
        log.info("회원 시드 {}명을 넣었다", PEOPLE);
    }

    /** 실제 가입과 같은 저장 코드를 태워 회원 · 로그인 수단 · 약관 · 본인인증 · 주계좌를 함께 만든다. */
    private void join(int n, String passwordHash, String pinHash, Instant now) {
        VerifiedIdentity identity = identity(n);
        Long memberSn = signupPersistenceService.confirmPendingMember(
            new SignupReservation(loginId(n), passwordHash, null, null),
            new AgreedTermsRecord(now, terms(TermsCode.SERVICE, TermsCode.PRIVACY, TermsCode.ESIGN)),
            identity,
            piiCryptoService.hashCi(identity.ci()),
            piiCryptoService.hashPhone(identity.phoneNumber()),
            piiCryptoService.encryptPhone(identity.phoneNumber()),
            now,
            PENDING_EXPIRATION
        ).memberSn();

        String accountNumber = accountNumber(n);
        signupCompletePersistenceService.activateMemberWithPrimaryAccount(
            memberSn,
            pinHash,
            new ResolvedPrimaryAccount(null, bankCode(n), null, null, null, identity.name(), fintechUseNum(n), accountNumber, now),
            piiCryptoService.encryptAccountNumber(accountNumber),
            piiCryptoService.hashAccountNumber(accountNumber),
            terms(TermsCode.OPENBANKING_INQUIRY, TermsCode.OPENBANKING_WITHDRAW),
            now,
            PENDING_EXPIRATION
        );
    }

    /** 값은 담지 않고 고칠 환경 변수 이름만 모은다. */
    private List<String> findProblems() {
        List<String> problems = new ArrayList<>();
        // 키가 비면 켤 때마다 임시 키가 생겨 다시 켠 뒤 번호 · 계좌를 읽지 못한다
        if (setting("PII_ENCRYPTION_KEY").isEmpty()) {
            problems.add("PII_ENCRYPTION_KEY 비어 있음");
        }
        if (!PasswordPolicyValidator.isValidFormat(setting("SEED_MEMBER_PASSWORD"))) {
            problems.add("SEED_MEMBER_PASSWORD 비어 있거나 비밀번호 규칙에 안 맞음");
        }
        if (!PinPolicyValidator.isValid(setting("SEED_MEMBER_PIN"), identity(1).birthDate())) {
            problems.add("SEED_MEMBER_PIN 비어 있거나 PIN 규칙에 안 맞음");
        }
        HashSet<String> names = new HashSet<>();
        for (int n = 1; n <= PEOPLE; n++) {
            String name = name(n);
            if (name.isEmpty() || name.codePointCount(0, name.length()) > MAX_NAME || !names.add(name)) {
                problems.add(format("SEED_NAME_%02d 비어 있거나 겹치거나 %d자를 넘음", n, MAX_NAME));
            }
        }
        return problems;
    }

    private String setting(String key) {
        return environment.getProperty(key, "").strip();
    }

    private String name(int n) {
        return setting(format("SEED_NAME_%02d", n));
    }

    private static Map<TermsCode, String> terms(TermsCode... codes) {
        return Arrays.stream(codes)
            .collect(Collectors.toMap(code -> code, code -> TermsCatalog.CURRENT_VERSION));
    }

    static String loginId(int n) {
        return format("seed%02d", n);
    }

    private VerifiedIdentity identity(int n) {
        return identityVerificationClient.verify(format("seed-%02d-signup", n));
    }

    // 아래 세 값은 open-banking-service SeedService의 식과 같다
    static String bankCode(int n) {
        return n % 2 == 1 ? "901" : "902";
    }

    static String accountNumber(int n) {
        return format("%s-100-%06d", bankCode(n), n);
    }

    static String fintechUseNum(int n) {
        return format("1202026%017d", n);
    }

    private static String format(String pattern, Object... values) {
        return String.format(Locale.ROOT, pattern, values);
    }
}
