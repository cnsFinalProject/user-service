package com.br.user.service;

import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PendingMemberExpirationPersistenceService {

    private final LoginPersistenceService loginPersistenceService;

    // 로그인과 같은 조건부 갱신·인증수단 삭제를 회원 한 명의 짧은 트랜잭션(5초 제한)으로 묶는다.
    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 5)
    public boolean expireOne(Long memberSn, Instant cutoff, Instant now) {
        return loginPersistenceService.expirePendingMember(memberSn, cutoff, now);
    }
}
