package com.br.user.repository;

import com.br.user.entity.Member;
import com.br.user.entity.MemberStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MemberRepository extends JpaRepository<Member, Long> {

    Optional<Member> findByCiHash(String ciHash);

    Optional<Member> findByTelnoHash(String telnoHash);

    /**
     * INT-USR-07 관리자 가입 회원 수 집계 (ACTIVE · SUSPENDED 대상).
     */
    long countBySttsCdIn(Collection<MemberStatus> statuses);

    interface PendingExpirationTarget {
        Long getSn();
        Instant getCrtDt();
    }

    // 처리 중 대상이 줄어들어도 누락되지 않도록 정렬 순서와 같은 두 열로 다음 청크를 찾는다.
    @Query("""
        select m.sn as sn, m.crtDt as crtDt
          from Member m
         where m.sttsCd = com.br.user.entity.MemberStatus.PENDING
           and m.crtDt <= :cutoff
           and (:lastCrtDt is null or m.crtDt > :lastCrtDt
                or (m.crtDt = :lastCrtDt and m.sn > :lastSn))
         order by m.crtDt asc, m.sn asc
        """)
    List<PendingExpirationTarget> findPendingExpirationTargets(
        @Param("cutoff") Instant cutoff,
        @Param("lastCrtDt") Instant lastCrtDt,
        @Param("lastSn") Long lastSn,
        Limit limit
    );

    /**
     * 7일 기한이 지난 PENDING 회원을 조건부로 EXPIRED로 전환하고 CI·휴대폰 해시 점유를 해제한다.
     * 동시 활성화(ACTIVE)와의 경쟁을 막기 위해 stts_cd = 'PENDING' AND crt_dt <= :cutoff 조건을 강제한다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        update Member m
           set m.sttsCd = com.br.user.entity.MemberStatus.EXPIRED,
               m.ciHash = null,
               m.telnoHash = null,
               m.mdfcnDt = :now
         where m.sn = :sn
           and m.sttsCd = com.br.user.entity.MemberStatus.PENDING
           and m.crtDt <= :cutoff
        """)
    int expirePendingIfEligible(
        @Param("sn") Long sn,
        @Param("cutoff") Instant cutoff,
        @Param("now") Instant now
    );

    /**
     * API-USR-08 가입 완료: 유효한 PENDING 회원(7일 이내)을 조건부로 ACTIVE 전환하고 PIN 해시를 저장한다.
     * 동일 회원의 동시 완료·만료와의 경쟁을 막기 위해 stts_cd = 'PENDING' AND crt_dt > :cutoff 조건을 강제한다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        update Member m
           set m.sttsCd = com.br.user.entity.MemberStatus.ACTIVE,
               m.pinHash = :pinHash,
               m.pinFailCnt = 0,
               m.pinLckDt = null,
               m.lastMdfrId = :modifierId,
               m.mdfcnDt = :now
         where m.sn = :sn
           and m.sttsCd = com.br.user.entity.MemberStatus.PENDING
           and m.crtDt > :cutoff
        """)
    int activatePendingMember(
        @Param("sn") Long sn,
        @Param("pinHash") String pinHash,
        @Param("cutoff") Instant cutoff,
        @Param("now") Instant now,
        @Param("modifierId") String modifierId
    );

    /**
     * PIN 인증 실패 카운트·잠금 기록을 직렬화하기 위한 짧은 비관적 쓰기 락 조회.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Member m where m.sn = :sn")
    Optional<Member> findByIdForUpdate(@Param("sn") Long sn);

    /**
     * PIN 인증 성공 시 실패 횟수를 0으로 초기화한다 (PIN 해시가 검증 시점과 같고 미잠금인 ACTIVE 회원만).
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        update Member m
           set m.pinFailCnt = 0,
               m.mdfcnDt = :now
         where m.sn = :sn
           and m.sttsCd = com.br.user.entity.MemberStatus.ACTIVE
           and m.pinHash = :expectedPinHash
           and m.pinLckDt is null
           and m.pinFailCnt < 5
        """)
    int resetPinFailCountIfMatches(
        @Param("sn") Long sn,
        @Param("expectedPinHash") String expectedPinHash,
        @Param("now") Instant now
    );

    /**
     * PIN 인증 실패 시 실패 횟수를 기록하고 5회 도달 시 잠금 시각을 함께 설정한다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        update Member m
           set m.pinFailCnt = :nextFailCnt,
               m.pinLckDt = :lockDt,
               m.mdfcnDt = :now
         where m.sn = :sn
           and m.sttsCd = com.br.user.entity.MemberStatus.ACTIVE
           and m.pinHash = :expectedPinHash
           and m.pinLckDt is null
           and m.pinFailCnt = :expectedFailCnt
        """)
    int recordPinFailureIfMatches(
        @Param("sn") Long sn,
        @Param("expectedPinHash") String expectedPinHash,
        @Param("expectedFailCnt") int expectedFailCnt,
        @Param("nextFailCnt") int nextFailCnt,
        @Param("lockDt") Instant lockDt,
        @Param("now") Instant now
    );

    /**
     * API-USR-23 PIN 변경: 미잠금 ACTIVE 회원의 기존 PIN 해시가 일치할 때만 새 PIN 해시로 조건부 교체한다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        update Member m
           set m.pinHash = :newPinHash,
               m.pinFailCnt = 0,
               m.pinLckDt = null,
               m.lastMdfrId = :modifierId,
               m.mdfcnDt = :now
         where m.sn = :sn
           and m.sttsCd = com.br.user.entity.MemberStatus.ACTIVE
           and m.pinHash = :expectedPinHash
           and m.pinLckDt is null
           and m.pinFailCnt < 5
        """)
    int updatePinHashIfMatches(
        @Param("sn") Long sn,
        @Param("expectedPinHash") String expectedPinHash,
        @Param("newPinHash") String newPinHash,
        @Param("modifierId") String modifierId,
        @Param("now") Instant now
    );

    /**
     * API-USR-22 회원 탈퇴: ACTIVE 회원을 조건부로 WITHDRAWN 전환하고 탈퇴 시각 기록 및 PIN 정보를 초기화한다.
     * ck_mbr_whdwl CHECK 제약((stts_cd = 'WITHDRAWN') = (whdwl_dt IS NOT NULL))을 충족한다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        update Member m
           set m.sttsCd = com.br.user.entity.MemberStatus.WITHDRAWN,
               m.whdwlDt = :now,
               m.pinHash = null,
               m.pinFailCnt = 0,
               m.pinLckDt = null,
               m.lastMdfrId = :modifierId,
               m.mdfcnDt = :now
         where m.sn = :sn
           and m.sttsCd = com.br.user.entity.MemberStatus.ACTIVE
        """)
    int withdrawActiveMember(
        @Param("sn") Long sn,
        @Param("modifierId") String modifierId,
        @Param("now") Instant now
    );
}
