package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.entity.CredentialType;
import com.br.user.entity.Member;
import com.br.user.entity.MemberCredential;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class KakaoLinkPersistenceService {

    private final MemberRepository members;
    private final MemberCredentialRepository credentials;

    @Transactional(readOnly = true)
    public void checkLinkable(long memberSn) {
        requireActive(members.findById(memberSn));
        if (credentials.existsByMbrSnAndCertTypeCd(memberSn, CredentialType.KAKAO)) {
            throw new BusinessException(UserErrorCode.KAKAO_ALREADY_LINKED);
        }
    }

    @Transactional
    public void saveLink(long memberSn, String kakaoUserId) {
        requireActive(members.findByIdForUpdate(memberSn));
        credentials.saveAndFlush(MemberCredential.builder()
            .mbrSn(memberSn)
            .certTypeCd(CredentialType.KAKAO)
            .offrMbrNo(kakaoUserId)
            .build());
    }

    @Transactional(readOnly = true)
    public boolean hasConflict(long memberSn, String kakaoUserId) {
        return credentials.existsByMbrSnAndCertTypeCd(memberSn, CredentialType.KAKAO)
            || credentials.findByCertTypeCdAndOffrMbrNo(CredentialType.KAKAO, kakaoUserId).isPresent();
    }

    private static void requireActive(Optional<Member> result) {
        Member member = result.orElseThrow(() -> new BusinessException(UserErrorCode.MEMBER_NOT_FOUND));
        switch (member.getSttsCd()) {
            case ACTIVE -> { }
            case WITHDRAWN -> throw new BusinessException(UserErrorCode.ACCOUNT_WITHDRAWN);
            case SUSPENDED -> throw new BusinessException(UserErrorCode.ACCOUNT_SUSPENDED);
            default -> throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
    }
}
