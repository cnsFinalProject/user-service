package com.br.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.event.NoOpUserLoggedOutEventPublisher;
import com.br.user.service.LogoutService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@DisplayName("USR-05 실제 Valkey 세션 경합 검증")
class MemberSessionConcurrencyTest {

    private static final long MEMBER_SN = 42L;
    private static final String KEY = "session:42";
    private static final String LOCK_KEY = "member:lifecycle:lock:42";
    private static final int TIMEOUT_SECONDS = 10;

    @Container
    private static final GenericContainer<?> VALKEY =
        new GenericContainer<>(DockerImageName.parse("valkey/valkey:8.1")).withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;
    private static StringRedisTemplate redis;
    private static MemberSessionRepository repository;

    private Instant now;
    private Instant initialExpiry;
    private Instant refreshExpiry;
    private Instant loginExpiry;

    @BeforeAll
    static void 연결한다() {
        connectionFactory = new LettuceConnectionFactory(VALKEY.getHost(), VALKEY.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        redis = new StringRedisTemplate(connectionFactory);
        repository = new MemberSessionRepository(redis);
    }

    @AfterAll
    static void 연결을_정리한다() {
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @BeforeEach
    void 세션을_초기화한다() {
        redis.delete(KEY);
        redis.delete(LOCK_KEY);
        now = Instant.now();
        initialExpiry = now.plusSeconds(60);
        refreshExpiry = now.plusSeconds(120);
        loginExpiry = now.plusSeconds(180);
    }

    @Test
    void B가_먼저_로그인하면_A의_재발급은_거절되고_B_세션을_보존한다() throws Exception {
        saveUserSessionA();
        assertThat(after(() -> assertThat(loginB()).isEqualTo(1L), () -> rotateA("hash-a-new"))).isEqualTo(-2L);
        assertSession("sid-b", "hash-b", "USER", "device-b", loginExpiry);
    }

    @Test
    void A가_먼저_재발급해도_B의_로그인이_세션을_교체한다() throws Exception {
        saveUserSessionA();
        long result = after(() -> {
            assertThat(rotateA("hash-a-new")).isEqualTo(1L);
            assertSession("sid-a", "hash-a-new", "USER", "device-a", refreshExpiry);
        }, this::loginB);
        assertThat(result).isEqualTo(1L);
        assertSession("sid-b", "hash-b", "USER", "device-b", loginExpiry);
    }

    @Test
    void B의_로그인과_A의_재발급이_경합하면_최종_세션은_B다() throws Exception {
        saveUserSessionA();
        CyclicBarrier start = new CyclicBarrier(2);
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            Future<Long> login = workers.submit(() -> {
                start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                return loginB();
            });
            Future<Long> refresh = workers.submit(() -> {
                start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                return rotateA("hash-a-new");
            });
            assertThat(login.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isEqualTo(1L);
            assertThat(refresh.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isIn(1L, -2L);
        }
        assertSession("sid-b", "hash-b", "USER", "device-b", loginExpiry);
    }

    @Test
    void 동일한_리프레시_토큰을_동시에_회전하면_한_요청만_성공한다() throws Exception {
        saveUserSessionA();
        CyclicBarrier start = new CyclicBarrier(2);
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            Future<Long> first = workers.submit(() -> {
                start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                return rotateA("hash-first");
            });
            Future<Long> second = workers.submit(() -> {
                start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                return rotateA("hash-second");
            });
            long firstResult = first.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            long secondResult = second.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertThat(new long[]{firstResult, secondResult}).containsExactlyInAnyOrder(1L, -3L);
            String winningHash = firstResult == 1L ? "hash-first" : "hash-second";
            assertSession("sid-a", winningHash, "USER", "device-a", refreshExpiry);
        }
    }

    @Test
    void B가_로그인한_후_A가_로그아웃해도_B_세션을_보존한다() throws Exception {
        saveUserSessionA();
        boolean deleted = after(
            () -> assertThat(loginB()).isEqualTo(1L),
            () -> repository.deleteSessionIfSidMatches(MEMBER_SN, "sid-a")
        );
        assertThat(deleted).isFalse();
        assertSession("sid-b", "hash-b", "USER", "device-b", loginExpiry);
    }

    @Test
    void USER로_승격하면_이전_ONBOARDING_토큰을_유형_불일치로_거절한다() throws Exception {
        assertThat(repository.saveOnboardingSessionIfNotUser(
            MEMBER_SN, "sid-a", "hash-a", "device-a", initialExpiry, now
        )).isTrue();
        long result = after(
            () -> assertThat(repository.promoteOnboardingToUser(
                MEMBER_SN, "sid-a", "sid-user", "hash-user", loginExpiry, now
            )).isTrue(),
            () -> repository.rotateRefreshTokenCas(
                MEMBER_SN, "sid-a", "hash-a", "ONBOARDING", "hash-old-onboarding", refreshExpiry
            )
        );
        assertThat(result).isEqualTo(-1L);
        assertSession("sid-user", "hash-user", "USER", "device-a", loginExpiry);
    }

    @Test
    void 현재_세션을_로그아웃하면_키가_삭제되고_재시도는_멱등하다() {
        saveUserSessionA();
        assertThat(repository.deleteSessionIfSidMatches(MEMBER_SN, "sid-a")).isTrue();
        assertThat(repository.deleteSessionIfSidMatches(MEMBER_SN, "sid-a")).isFalse();
        assertThat(rotateA("hash-a-new")).isZero();
        assertThat(redis.opsForHash().entries(KEY)).isEmpty();
        assertThat(redis.getExpire(KEY, TimeUnit.MILLISECONDS)).isEqualTo(-2L);
    }

    @Test
    void 가입_완료가_생애주기_락을_보유한_동안_ONBOARDING_로그아웃은_세션을_지우지_못하고_승격이_성공한다() throws Exception {
        assertThat(repository.saveOnboardingSessionIfNotUser(
            MEMBER_SN, "sid-onboarding", "hash-onboarding", "device-a", initialExpiry, now
        )).isTrue();
        LogoutService logoutService = new LogoutService(
            repository,
            new NoOpUserLoggedOutEventPublisher(),
            Clock.fixed(now, ZoneOffset.UTC)
        );
        CountDownLatch lockAcquired = new CountDownLatch(1);
        CountDownLatch logoutAttempted = new CountDownLatch(1);

        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            Future<Boolean> promoteFuture = workers.submit(() -> {
                assertThat(repository.acquireMemberLifecycleLock(MEMBER_SN, "signup-lock", Duration.ofSeconds(15))).isTrue();
                try {
                    lockAcquired.countDown();
                    assertThat(logoutAttempted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
                    return repository.promoteOnboardingToUser(
                        MEMBER_SN, "sid-onboarding", "sid-user", "hash-user", "device-a", loginExpiry, now
                    );
                } finally {
                    repository.releaseMemberLifecycleLock(MEMBER_SN, "signup-lock");
                }
            });

            Future<?> logoutFuture = workers.submit(() -> {
                assertThat(lockAcquired.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
                try {
                    assertThatExceptionOfType(BusinessException.class)
                        .isThrownBy(() -> logoutService.logout(MEMBER_SN, "sid-onboarding", "device-a"))
                        .satisfies(e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE));
                } finally {
                    logoutAttempted.countDown();
                }
                return null;
            });

            logoutFuture.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertThat(promoteFuture.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
        }
        assertSession("sid-user", "hash-user", "USER", "device-a", loginExpiry);
        assertThat(redis.opsForValue().get(LOCK_KEY)).isNull();
    }

    private void saveUserSessionA() {
        assertThat(repository.replaceSessionCas(
            MEMBER_SN, null, "sid-a", "hash-a", "USER", "device-a", initialExpiry, now
        )).isEqualTo(1L);
    }

    private long loginB() {
        return repository.replaceSessionCas(MEMBER_SN, "sid-a", "sid-b", "hash-b", "USER", "device-b", loginExpiry, now);
    }

    private long rotateA(String newHash) {
        return repository.rotateRefreshTokenCas(MEMBER_SN, "sid-a", "hash-a", "USER", newHash, refreshExpiry);
    }

    private static <T> T after(Runnable first, Callable<T> second) throws Exception {
        CountDownLatch completed = new CountDownLatch(1);
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            Future<T> next = worker.submit(() -> {
                assertThat(completed.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
                return second.call();
            });
            try {
                first.run();
            } finally {
                completed.countDown();
            }
            return next.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }
    }

    private void assertSession(String sid, String hash, String type, String deviceId, Instant expiry) {
        assertThat(redis.opsForHash().entries(KEY))
            .hasSize(4)
            .containsEntry("sid", sid)
            .containsEntry("refreshTokenHash", hash)
            .containsEntry("tokenType", type)
            .containsEntry("deviceId", deviceId);
        Instant beforeRead = Instant.now();
        Long remaining = redis.getExpire(KEY, TimeUnit.MILLISECONDS);
        Instant afterRead = Instant.now();
        assertThat(remaining).isBetween(
            Duration.between(afterRead, expiry).toMillis() - 1000,
            Duration.between(beforeRead, expiry).toMillis() + 1000
        );
    }

    @Test
    void 비밀번호_재설정_전체_세션_삭제는_기존_스냅샷을_반환하고_키를_완전히_제거한다() {
        long replaced = repository.replaceSessionCas(
            MEMBER_SN, "", "sid-reset", "rt-hash", "USER", "dev-reset", initialExpiry, now
        );
        assertThat(replaced).isEqualTo(1L);

        var deleted = repository.deleteSession(MEMBER_SN);

        assertThat(deleted).contains(new MemberSessionRepository.SessionSnapshot("sid-reset", "USER", "dev-reset"));
        assertThat(redis.hasKey(KEY)).isFalse();
        assertThat(repository.deleteSession(MEMBER_SN)).isEmpty();
    }
}
