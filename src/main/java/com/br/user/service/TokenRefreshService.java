package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.TokenPair;
import com.br.user.dto.TokenRefreshRequest;
import com.br.user.dto.TokenRefreshResponse;
import com.br.user.entity.Member;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.service.JwtTokenIssuer.VerifiedRefreshToken;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/** API-USR-12 토큰 재발급. */
@Service
@RequiredArgsConstructor
public class TokenRefreshService {

    private static final Duration ACCESS_TTL = Duration.ofMinutes(15);
    private static final Duration USER_REFRESH_TTL = Duration.ofDays(14);
    private static final Duration PENDING_EXPIRATION = Duration.ofDays(7);

    private final JwtTokenIssuer jwtTokenIssuer;
    private final MemberRepository memberRepository;
    private final MemberSessionRepository memberSessionRepository;
    private final Clock clock;

    public TokenRefreshResponse refresh(TokenRefreshRequest request) {
        String refreshToken = request.refreshToken();
        VerifiedRefreshToken verified = jwtTokenIssuer.verifyRefreshToken(refreshToken);
        Member member = memberRepository.findById(verified.memberSn())
            .orElseThrow(() -> new BusinessException(CommonErrorCode.UNAUTHENTICATED));
        TokenPair tokens = issueTokens(member, verified, clock.instant());
        String oldHash = jwtTokenIssuer.hashRefreshToken(refreshToken);
        String newHash = jwtTokenIssuer.hashRefreshToken(tokens.refreshToken());

        Instant commitNow = clock.instant();
        if (!verified.expiresAt().isAfter(commitNow)) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
        Instant jwtRefreshExpiresAt = tokens.refreshTokenExpiresAt().truncatedTo(ChronoUnit.SECONDS);
        if (!jwtRefreshExpiresAt.isAfter(commitNow)) {
            if ("ONBOARDING".equals(verified.tokenScope())) {
                throw new BusinessException(UserErrorCode.SIGNUP_EXPIRED);
            }
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }

        long result;
        try {
            result = memberSessionRepository.rotateRefreshTokenCas(
                verified.memberSn(), verified.sessionId(), oldHash, verified.tokenScope(),
                newHash, tokens.refreshTokenExpiresAt()
            );
        } catch (DataAccessException e) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (result == 1L) {
            return new TokenRefreshResponse(tokens);
        }
        if (result == -2L) {
            throw new BusinessException(CommonErrorCode.SESSION_REPLACED);
        }
        throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
    }

    private TokenPair issueTokens(Member member, VerifiedRefreshToken verified, Instant now) {
        return switch (member.getSttsCd()) {
            case WITHDRAWN -> throw new BusinessException(UserErrorCode.ACCOUNT_WITHDRAWN);
            case SUSPENDED -> throw new BusinessException(UserErrorCode.ACCOUNT_SUSPENDED);
            case EXPIRED -> throw new BusinessException(UserErrorCode.SIGNUP_EXPIRED);
            case ACTIVE -> {
                requireScope(verified, "USER");
                yield jwtTokenIssuer.issueUserTokens(
                    verified.memberSn(), verified.sessionId(), now, ACCESS_TTL, USER_REFRESH_TTL
                );
            }
            case PENDING -> {
                requireScope(verified, "ONBOARDING");
                Instant expiresAt = member.getCrtDt().plus(PENDING_EXPIRATION);
                if (expiresAt.isBefore(now.plusSeconds(1))) {
                    throw new BusinessException(UserErrorCode.SIGNUP_EXPIRED);
                }
                Instant accessExpiresAt = now.plus(ACCESS_TTL);
                if (accessExpiresAt.isAfter(expiresAt)) {
                    accessExpiresAt = expiresAt;
                }
                yield jwtTokenIssuer.issueOnboardingTokens(
                    verified.memberSn(), verified.sessionId(), now, accessExpiresAt, expiresAt
                );
            }
        };
    }

    private static void requireScope(VerifiedRefreshToken verified, String scope) {
        if (!scope.equals(verified.tokenScope())) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
    }
}
