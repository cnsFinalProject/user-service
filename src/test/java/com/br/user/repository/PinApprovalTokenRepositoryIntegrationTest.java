package com.br.user.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.br.user.dto.PinApprovalPurpose;
import com.br.user.repository.PinApprovalTokenRepository.ConsumeResult;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
@DisplayName("INT-USR-03 실제 Valkey 8.1 PIN 승인 토큰 원자 소비·멱등성·경합 검증")
class PinApprovalTokenRepositoryIntegrationTest {

    private static final long MEMBER_SN = 77L;
    private static final Duration TOKEN_TTL = Duration.ofMinutes(3);
    private static final Duration IDEM_TTL = Duration.ofMinutes(10);

    @Container
    private static final GenericContainer<?> VALKEY =
        new GenericContainer<>(DockerImageName.parse("valkey/valkey:8.1")).withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;
    private static StringRedisTemplate redis;
    private static PinApprovalTokenRepository repository;

    private Instant now;

    @BeforeAll
    static void 연결한다() {
        connectionFactory = new LettuceConnectionFactory(VALKEY.getHost(), VALKEY.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        redis = new StringRedisTemplate(connectionFactory);
        repository = new PinApprovalTokenRepository(redis);
    }

    @AfterAll
    static void 종료한다() {
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @BeforeEach
    void 초기화한다() {
        redis.getConnectionFactory().getConnection().serverCommands().flushDb();
        now = Instant.now();
    }

    @Test
    void 동일_operationId_재시도는_최초_3분_TTL이_지난_뒤에도_성공을_그대로_반환하고_다른_작업은_차단한다() {
        String gen = repository.currentGeneration(MEMBER_SN);
        String token = repository.issueIfGenerationMatches(
            MEMBER_SN, PinApprovalPurpose.DISBURSE, Long.MAX_VALUE, gen, now, TOKEN_TTL
        ).orElseThrow();

        // 1차 소비 성공 (Long.MAX_VALUE 문자열 비교 정밀도 검증 포함)
        ConsumeResult first = repository.consume(
            MEMBER_SN, token, PinApprovalPurpose.DISBURSE, Long.MAX_VALUE, "op-disburse-1", now.plusSeconds(10), IDEM_TTL
        );
        assertThat(first).isEqualTo(new ConsumeResult(true, null));

        // 최초 3분 TTL이 지난 시점(4분 뒤)에도 동일 operationId 재시도는 최초 성공 결과 보존
        ConsumeResult retryAfterExpiry = repository.consume(
            MEMBER_SN, token, PinApprovalPurpose.DISBURSE, Long.MAX_VALUE, "op-disburse-1", now.plus(Duration.ofMinutes(4)), IDEM_TTL
        );
        assertThat(retryAfterExpiry).isEqualTo(new ConsumeResult(true, null));

        // 동일 토큰 + 다른 operationId → ALREADY_USED
        ConsumeResult otherOp = repository.consume(
            MEMBER_SN, token, PinApprovalPurpose.DISBURSE, Long.MAX_VALUE, "op-disburse-2", now.plusSeconds(20), IDEM_TTL
        );
        assertThat(otherOp).isEqualTo(new ConsumeResult(false, "ALREADY_USED"));

        // 동일 operationId + 다른 토큰 → OPERATION_CONFLICT
        String anotherToken = repository.issueIfGenerationMatches(
            MEMBER_SN, PinApprovalPurpose.DISBURSE, Long.MAX_VALUE, gen, now, TOKEN_TTL
        ).orElseThrow();
        ConsumeResult conflict = repository.consume(
            MEMBER_SN, anotherToken, PinApprovalPurpose.DISBURSE, Long.MAX_VALUE, "op-disburse-1", now.plusSeconds(25), IDEM_TTL
        );
        assertThat(conflict).isEqualTo(new ConsumeResult(false, "OPERATION_CONFLICT"));
    }

    @Test
    void 바인딩_불일치는_토큰을_소비하지_않고_올바른_바인딩으로_정상_소비할_수_있다() {
        String gen = repository.currentGeneration(MEMBER_SN);
        String token = repository.issueIfGenerationMatches(
            MEMBER_SN, PinApprovalPurpose.REPAY, 2002L, gen, now, TOKEN_TTL
        ).orElseThrow();

        ConsumeResult mismatch = repository.consume(
            MEMBER_SN, token, PinApprovalPurpose.REPAY, 9999L, "op-repay-wrong", now.plusSeconds(5), IDEM_TTL
        );
        assertThat(mismatch).isEqualTo(new ConsumeResult(false, "BINDING_MISMATCH"));

        // 정확히 만료 시각(expiresAt)에는 만료 거절
        ConsumeResult atExpiry = repository.consume(
            MEMBER_SN, token, PinApprovalPurpose.REPAY, 2002L, "op-repay-exp", now.plus(TOKEN_TTL), IDEM_TTL
        );
        assertThat(atExpiry).isEqualTo(new ConsumeResult(false, "TOKEN_EXPIRED"));

        ConsumeResult valid = repository.consume(
            MEMBER_SN, token, PinApprovalPurpose.REPAY, 2002L, "op-repay-ok", now.plusSeconds(10), IDEM_TTL
        );
        assertThat(valid).isEqualTo(new ConsumeResult(true, null));
    }

    @Test
    void 회원_승인_세대_증가시_미사용_토큰과_이전_세대_발급은_모두_차단되고_완료된_작업_멱등_응답은_유지된다() {
        String gen = repository.currentGeneration(MEMBER_SN);
        String consumedToken = repository.issueIfGenerationMatches(
            MEMBER_SN, PinApprovalPurpose.DISBURSE, 100L, gen, now, TOKEN_TTL
        ).orElseThrow();
        String unusedToken = repository.issueIfGenerationMatches(
            MEMBER_SN, PinApprovalPurpose.DISBURSE, 101L, gen, now, TOKEN_TTL
        ).orElseThrow();

        assertThat(repository.consume(
            MEMBER_SN, consumedToken, PinApprovalPurpose.DISBURSE, 100L, "op-done", now.plusSeconds(5), IDEM_TTL
        ).valid()).isTrue();

        // PIN 변경·재설정 시 일괄 무효화
        repository.revokeAllForMember(MEMBER_SN);

        // 이전 세대(gen)로 뒤늦게 발급 시도하면 차단
        assertThat(repository.issueIfGenerationMatches(
            MEMBER_SN, PinApprovalPurpose.DISBURSE, 102L, gen, now, TOKEN_TTL
        )).isEmpty();

        assertThat(repository.consume(
            MEMBER_SN, unusedToken, PinApprovalPurpose.DISBURSE, 101L, "op-new", now.plusSeconds(10), IDEM_TTL
        )).isEqualTo(new ConsumeResult(false, "TOKEN_REVOKED"));

        assertThat(repository.consume(
            MEMBER_SN, consumedToken, PinApprovalPurpose.DISBURSE, 100L, "op-done", now.plusSeconds(15), IDEM_TTL
        )).isEqualTo(new ConsumeResult(true, null));
    }

    @Test
    void 동시_소비_경합에서_서로_다른_작업_5건_중_정확히_1건만_승인된다() throws Exception {
        String gen = repository.currentGeneration(MEMBER_SN);
        String token = repository.issueIfGenerationMatches(
            MEMBER_SN, PinApprovalPurpose.DISBURSE, 500L, gen, now, TOKEN_TTL
        ).orElseThrow();
        int threads = 5;
        CyclicBarrier barrier = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Callable<ConsumeResult>> tasks = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                String opId = "op-race-" + i;
                tasks.add(() -> {
                    barrier.await();
                    return repository.consume(
                        MEMBER_SN, token, PinApprovalPurpose.DISBURSE, 500L, opId, now.plusSeconds(5), IDEM_TTL
                    );
                });
            }
            List<Future<ConsumeResult>> futures = pool.invokeAll(tasks);
            List<ConsumeResult> results = new ArrayList<>();
            for (Future<ConsumeResult> f : futures) {
                results.add(f.get());
            }

            long validCount = results.stream().filter(ConsumeResult::valid).count();
            long alreadyUsedCount = results.stream().filter(r -> !r.valid() && "ALREADY_USED".equals(r.reason())).count();
            assertThat(validCount).isEqualTo(1);
            assertThat(alreadyUsedCount).isEqualTo(threads - 1);
        } finally {
            pool.shutdownNow();
        }
    }
}
