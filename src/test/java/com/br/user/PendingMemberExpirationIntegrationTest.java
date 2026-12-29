package com.br.user;

import static org.assertj.core.api.Assertions.assertThat;

import com.br.user.entity.CredentialType;
import com.br.user.entity.Member;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.service.PendingMemberExpirationScheduler;
import com.br.user.service.PendingMemberExpirationService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "user.pending-expiration.batch-size=1")
@Testcontainers
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@RequiredArgsConstructor
class PendingMemberExpirationIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-29T00:00:00Z");
    private static final Instant CUTOFF = NOW.minus(Duration.ofDays(7));

    @Container
    static final GenericContainer<?> VALKEY = new GenericContainer<>(
        DockerImageName.parse("valkey/valkey:8.1-alpine")
    ).withExposedPorts(6379);

    @DynamicPropertySource
    static void registerValkeyProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", VALKEY::getHost);
        registry.add("spring.data.redis.port", () -> VALKEY.getMappedPort(6379));
        registry.add("spring.data.redis.ssl.enabled", () -> "false");
    }

    @TestBean
    private Clock utcClock;

    static Clock utcClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    // 최초 자동 실행과의 경합을 막고 실제 분산 락이 적용된 스케줄러를 직접 호출한다.
    @MockitoBean
    private TaskScheduler taskScheduler;

    private final MemberRepository members;
    private final MemberCredentialRepository credentials;
    private final MemberSessionRepository sessions;
    private final PendingMemberExpirationService service;
    private final PendingMemberExpirationScheduler scheduler;
    private final LockProvider lockProvider;

    @Test
    void 정확히_7일이_지난_회원부터_만료하고_동일한_아이디와_해시로_재가입할_수_있다() {
        Member boundary = saveMember(1, MemberStatus.PENDING, CUTOFF);
        Member sameTime = saveMember(2, MemberStatus.PENDING, CUTOFF);
        Member older = saveMember(3, MemberStatus.PENDING, CUTOFF.minusMillis(1));
        credentials.saveAndFlush(MemberCredential.builder()
            .mbrSn(boundary.getSn()).certTypeCd(CredentialType.KAKAO).offrMbrNo("900001").build());

        assertThat(service.expirePendingMembers()).isEqualTo(3);

        for (Member original : List.of(boundary, sameTime, older)) {
            Long sn = original.getSn();
            Member expired = members.findById(sn).orElseThrow();
            assertThat(expired.getSttsCd()).isEqualTo(MemberStatus.EXPIRED);
            assertThat(expired.getCiHash()).isNull();
            assertThat(expired.getTelnoHash()).isNull();
            assertThat(expired.getMdfcnDt()).isEqualTo(NOW);
            assertThat(credentials.existsByMbrSnAndCertTypeCd(sn, CredentialType.LOCAL)).isFalse();
            assertThat(sessions.findSession(sn)).isEmpty();
        }
        assertThat(credentials.existsByMbrSnAndCertTypeCd(boundary.getSn(), CredentialType.KAKAO)).isFalse();
        assertThat(service.expirePendingMembers()).isZero();

        Member rejoined = saveMember(1, MemberStatus.PENDING, NOW);
        assertThat(rejoined.getSn()).isNotEqualTo(boundary.getSn());
        assertThat(credentials.findByLgnId("pending1").orElseThrow().getMbrSn()).isEqualTo(rejoined.getSn());
        assertThat(members.findByCiHash(boundary.getCiHash()).orElseThrow().getSn()).isEqualTo(rejoined.getSn());
        assertThat(members.findByTelnoHash(boundary.getTelnoHash()).orElseThrow().getSn()).isEqualTo(rejoined.getSn());
    }

    @Test
    void 기한_전_가입_대기와_다른_상태의_회원은_변경하지_않는다() {
        List<Member> unaffected = List.of(
            saveMember(4, MemberStatus.PENDING, CUTOFF.plusMillis(1)),
            saveMember(5, MemberStatus.ACTIVE, CUTOFF),
            saveMember(6, MemberStatus.SUSPENDED, CUTOFF),
            saveMember(7, MemberStatus.WITHDRAWN, CUTOFF)
        );
        Member expired = members.saveAndFlush(Member.builder().sttsCd(MemberStatus.EXPIRED).crtDt(CUTOFF).build());

        assertThat(service.expirePendingMembers()).isZero();

        for (Member original : unaffected) {
            Long sn = original.getSn();
            assertThat(members.findById(sn).orElseThrow()).usingRecursiveComparison().isEqualTo(original);
            assertThat(credentials.existsByMbrSnAndCertTypeCd(sn, CredentialType.LOCAL)).isTrue();
            assertThat(sessions.findSession(sn)).isPresent();
        }
        assertThat(members.findById(expired.getSn()).orElseThrow()).usingRecursiveComparison().isEqualTo(expired);
    }

    @Test
    void 다른_실행이_분산_락을_점유하면_건너뛰고_해제된_뒤에만_만료한다() {
        Member pending = saveMember(8, MemberStatus.PENDING, CUTOFF);
        var lock = lockProvider.lock(new LockConfiguration(
            Instant.now(), "user-pending-member-expiration", Duration.ofMinutes(10), Duration.ZERO
        )).orElseThrow();
        try {
            scheduler.expirePendingMembers();
            assertThat(members.findById(pending.getSn()).orElseThrow().getSttsCd()).isEqualTo(MemberStatus.PENDING);
            assertThat(sessions.findSession(pending.getSn())).isPresent();
        } finally {
            lock.unlock();
        }

        scheduler.expirePendingMembers();
        assertThat(members.findById(pending.getSn()).orElseThrow().getSttsCd()).isEqualTo(MemberStatus.EXPIRED);
        assertThat(sessions.findSession(pending.getSn())).isEmpty();
    }

    private Member saveMember(int id, MemberStatus status, Instant createdAt) {
        Member member = Member.builder()
            .rlnm("테스트회원").brdt(LocalDate.of(2000, 1, 1))
            .ciHash("%064x".formatted(id)).telnoHash("%064x".formatted(id + 100))
            .sttsCd(status).crtDt(createdAt).build();
        if (status == MemberStatus.WITHDRAWN) {
            ReflectionTestUtils.setField(member, "whdwlDt", createdAt);
        }
        members.saveAndFlush(member);
        credentials.saveAndFlush(MemberCredential.builder()
            .mbrSn(member.getSn()).certTypeCd(CredentialType.LOCAL)
            .lgnId("pending" + id).pswdHash("test-hash").build());
        Instant now = Instant.now();
        sessions.saveSession(member.getSn(), "test-session-" + id, "test-hash",
            status == MemberStatus.PENDING ? "ONBOARDING" : "USER", now.plusSeconds(600), now);
        assertThat(sessions.findSession(member.getSn())).isPresent();
        return member;
    }
}
