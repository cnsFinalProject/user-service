package com.br.user.service;

import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 로그인(API-USR-11 · API-USR-14)의 DB 쓰기 경계를 전담하는 내부 서비스.
 * Valkey 락·세션 교체와 DB 트랜잭션 커넥션 점유를 분리한다.
 */
@Service
@RequiredArgsConstructor
public class LoginPersistenceService {

    private final MemberRepository memberRepository;
    private final MemberCredentialRepository memberCredentialRepository;

    /**
     * 7일 기한이 지난 PENDING 회원을 조건부로 EXPIRED로 전환하고 로그인 수단 행을 삭제한다.
     * 동시 가입 완료(ACTIVE)로 이미 전환된 경우 0을 반환해 호출자가 최신 상태를 재확인하도록 한다.
     */
    @Transactional
    public boolean expirePendingMember(Long memberSn, Instant pendingCutoff, Instant now) {
        int updated = memberRepository.expirePendingIfEligible(memberSn, pendingCutoff, now);
        if (updated == 0) {
            return false;
        }
        memberCredentialRepository.deleteByMbrSn(memberSn);
        memberCredentialRepository.flush();
        return true;
    }

    /**
     * 로그인 성공 시 해당 인증 수단 행(LOCAL 또는 KAKAO)의 최종 로그인 시각을 기록한다.
     */
    @Transactional
    public void recordLastLogin(Long credentialSn, Instant now) {
        memberCredentialRepository.updateLastLoginAt(credentialSn, now);
    }
}
