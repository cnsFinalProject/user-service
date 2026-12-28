package com.br.user.client;

import com.br.user.client.IdentityVerificationRejectedException.Reason;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 로컬 개발 및 테스트용 Mock 본인인증 구현체. 인증 ID만 보고 항상 같은 사람을 돌려준다.
 * <ul>
 *   <li>{@code seed-01-<아무 글자>} ~ {@code seed-08-<아무 글자>}: 로컬 시드 회원. 서명할 때마다 뒤 글자를 새로 쓴다.</li>
 *   <li>{@code iv_<32자>}(가입 때 서버가 발급): 지어낸 새 사람. 이름은 Mock 계좌 예금주와 같다.</li>
 *   <li>그 밖의 ID: 포트원의 404처럼 거절한다.</li>
 * </ul>
 * shortcut: 서버 발급 ID만으로는 기존 회원을 알 수 없어 앱에서는 아이디 찾기 · 비밀번호 · PIN 재설정이 통과하지 않는다. API에 시드 ID를 직접 보내면 시드 회원으로 통과한다. 로컬에서 필요해지면 회원을 고르는 방법을 더한다.
 */
@Component
@Profile({"local", "test"})
public class MockIdentityVerificationClient implements IdentityVerificationClient {

    private static final Pattern SEED_ID = Pattern.compile("^seed-(0[1-8])-[A-Za-z0-9._-]{1,50}$");
    private static final Pattern ISSUED_ID = Pattern.compile("^iv_[0-9a-f]{32}$");
    private static final LocalDate BIRTH_DATE = LocalDate.of(1990, 1, 1);

    private final Environment environment;

    public MockIdentityVerificationClient(Environment environment) {
        this.environment = environment;
    }

    @Override
    public VerifiedIdentity verify(String identityVerificationId) {
        String id = identityVerificationId == null ? "" : identityVerificationId;
        Matcher seed = SEED_ID.matcher(id);
        if (seed.matches()) {
            String no = seed.group(1);
            return identity(id, "SEED-CI-" + no, environment.getProperty("SEED_NAME_" + no, "").strip(), "010000000" + no);
        }
        if (ISSUED_ID.matcher(id).matches()) {
            // 실제로 쓰이는 번호가 나오지 않게 010-0으로 시작하고, 시드 번호(끝 01~08)는 피한다
            // shortcut: 번호가 천만 개라 드물게 겹칠 수 있다(100명 가입에 약 0.05%). 겹치면 새 ID로 다시 가입한다
            String phone = String.format(Locale.ROOT, "0100%07d", 100 + Math.floorMod(id.hashCode(), 9_999_900));
            return identity(id, "MOCK-CI-" + id, environment.getProperty("user.trade.mock-holder-name", "홍길동"), phone);
        }
        throw new IdentityVerificationRejectedException(Reason.NOT_FOUND, "본인인증 내역을 찾을 수 없습니다.");
    }

    private static VerifiedIdentity identity(String id, String ci, String name, String phone) {
        return new VerifiedIdentity(id, ci, name, BIRTH_DATE, phone, Instant.now().truncatedTo(ChronoUnit.MILLIS));
    }
}
