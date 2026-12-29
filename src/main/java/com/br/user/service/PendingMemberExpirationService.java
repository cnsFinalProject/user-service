package com.br.user.service;

import com.br.user.repository.MemberRepository;
import com.br.user.repository.MemberRepository.PendingExpirationTarget;
import com.br.user.repository.MemberSessionRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
public class PendingMemberExpirationService {

    private static final Duration PENDING_EXPIRATION = Duration.ofDays(7);

    private final MemberRepository memberRepository;
    private final PendingMemberExpirationPersistenceService persistenceService;
    private final MemberSessionRepository memberSessionRepository;
    private final Clock clock;
    private final int batchSize;
    private final int maxBatchesPerRun;

    public PendingMemberExpirationService(
        MemberRepository memberRepository,
        PendingMemberExpirationPersistenceService persistenceService,
        MemberSessionRepository memberSessionRepository,
        Clock clock,
        @Value("${user.pending-expiration.batch-size:100}") int batchSize,
        @Value("${user.pending-expiration.max-batches-per-run:20}") int maxBatchesPerRun
    ) {
        this.memberRepository = memberRepository;
        this.persistenceService = persistenceService;
        this.memberSessionRepository = memberSessionRepository;
        this.clock = clock;
        this.batchSize = batchSize;
        this.maxBatchesPerRun = maxBatchesPerRun;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public int expirePendingMembers() {
        Instant now = clock.instant();
        Instant cutoff = now.minus(PENDING_EXPIRATION);
        Instant lastCrtDt = null;
        Long lastSn = null;
        int expired = 0;
        int failed = 0;
        int sessionFailures = 0;

        for (int batch = 0; batch < maxBatchesPerRun; batch++) {
            List<PendingExpirationTarget> targets = memberRepository.findPendingExpirationTargets(
                cutoff, lastCrtDt, lastSn, Limit.of(batchSize)
            );
            for (PendingExpirationTarget target : targets) {
                Long memberSn = target.getSn();
                try {
                    if (!persistenceService.expireOne(memberSn, cutoff, now)) {
                        continue;
                    }
                } catch (RuntimeException ex) {
                    failed++;
                    log.warn("가입 만료 처리 실패 memberSn={}", memberSn);
                    continue;
                }

                // 회원별 커밋이 끝난 뒤에만 세션을 정리한다.
                expired++;
                try {
                    memberSessionRepository.deleteSession(memberSn);
                } catch (DataAccessException ex) {
                    sessionFailures++;
                    log.warn("가입 만료 세션 정리 실패 memberSn={}", memberSn);
                }
            }
            if (targets.size() < batchSize) {
                break;
            }
            // 실패한 회원도 이번 실행에서는 건너뛰고 다음 스케줄에서 다시 처리한다.
            PendingExpirationTarget last = targets.getLast();
            lastCrtDt = last.getCrtDt();
            lastSn = last.getSn();
        }

        (expired > 0 ? log.atInfo() : log.atDebug())
            .log("가입 만료 배치 완료 만료={} 만료실패={} 세션정리실패={}", expired, failed, sessionFailures);
        return expired;
    }
}
