package com.br.user.service;

import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class PendingMemberExpirationScheduler {

    private final PendingMemberExpirationService expirationService;

    @Scheduled(fixedDelayString = "${user.pending-expiration.fixed-delay-ms:300000}")
    @SchedulerLock(name = "user-pending-member-expiration", lockAtMostFor = "PT10M", lockAtLeastFor = "PT5S")
    public void expirePendingMembers() {
        expirationService.expirePendingMembers();
    }
}
