package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.TokenPair;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * gateway-service(SecurityConfig · AuthHeaderFilter) 규격에 맞춘 RS256 JWT 발급기.
 * 필수 클레임: iss(baroborrow-user), sub(주체 ID), typ(SIGNUP | ONBOARDING | USER), iat, exp.
 */
@Component
public class JwtTokenIssuer {

    public static final String ISSUER = "baroborrow-user";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final RSAPrivateKey jwtSigningPrivateKey;
    private final RSAPublicKey jwtVerificationPublicKey;
    private final Clock clock;

    public JwtTokenIssuer(RSAPrivateKey jwtSigningPrivateKey, Clock clock) {
        if (!(jwtSigningPrivateKey instanceof RSAPrivateCrtKey crtKey)) {
            throw new IllegalStateException("JWT 검증용 공개키를 생성하려면 RSAPrivateCrtKey가 필요합니다.");
        }
        try {
            var publicKeySpec = new RSAPublicKeySpec(crtKey.getModulus(), crtKey.getPublicExponent());
            this.jwtVerificationPublicKey = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(publicKeySpec);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("JWT 검증용 RSA 공개키 생성에 실패했습니다.", e);
        }
        this.jwtSigningPrivateKey = jwtSigningPrivateKey;
        this.clock = clock;
    }

    /**
     * API-USR-02 가입 요청 전용 TokenPair(typ=SIGNUP)를 발급한다.
     * gateway의 AuthHeaderFilter는 typ=SIGNUP 토큰의 sub를 X-Signup-Id 헤더로 변환해 넘긴다.
     */
    public TokenPair issueSignupTokens(String signupId, Duration ttl) {
        Instant now = Instant.now(clock);
        Instant expiresAt = now.plus(ttl);

        JWTClaimsSet claims = new JWTClaimsSet.Builder()
            .issuer(ISSUER)
            .subject(signupId)
            .claim("typ", "SIGNUP")
            .issueTime(Date.from(now))
            .expirationTime(Date.from(expiresAt))
            .build();

        String accessToken = sign(claims);
        String refreshToken = generateOpaqueRefreshToken();
        return new TokenPair(accessToken, expiresAt, refreshToken, expiresAt);
    }

    /**
     * API-USR-05 가입 대기(PENDING) 회원 전용 TokenPair(typ=ONBOARDING, sid 포함)를 절대 만료 시각 기준으로 발급한다.
     * gateway-service의 SessionCheck는 ONBOARDING 토큰의 sub(memberSn)와 sid를 Valkey session:{memberSn}과 대조한다.
     */
    public TokenPair issueOnboardingTokens(
        Long memberSn,
        String sessionId,
        Instant issuedAt,
        Instant accessExpiresAt,
        Instant refreshExpiresAt
    ) {
        if (issuedAt == null || accessExpiresAt == null || refreshExpiresAt == null
            || !accessExpiresAt.isAfter(issuedAt) || !refreshExpiresAt.isAfter(issuedAt)) {
            throw new IllegalArgumentException("ONBOARDING 토큰 만료 시각은 발급 시각 이후여야 합니다.");
        }

        JWTClaimsSet claims = new JWTClaimsSet.Builder()
            .issuer(ISSUER)
            .subject(String.valueOf(memberSn))
            .claim("typ", "ONBOARDING")
            .claim("sid", sessionId)
            .issueTime(Date.from(issuedAt))
            .expirationTime(Date.from(accessExpiresAt))
            .build();

        String accessToken = sign(claims);
        String refreshToken = issueRefreshToken(memberSn, sessionId, "ONBOARDING", issuedAt, refreshExpiresAt);
        return new TokenPair(accessToken, accessExpiresAt, refreshToken, refreshExpiresAt);
    }

    /**
     * API-USR-08 가입 완료 및 정식 로그인용 일반 회원 TokenPair(typ=USER, sid 포함)를 발급한다.
     */
    public TokenPair issueUserTokens(
        Long memberSn,
        String sessionId,
        Instant issuedAt,
        Duration accessTtl,
        Duration refreshTtl
    ) {
        if (issuedAt == null || accessTtl == null || refreshTtl == null
            || accessTtl.isZero() || accessTtl.isNegative()
            || refreshTtl.isZero() || refreshTtl.isNegative()) {
            throw new IllegalArgumentException("USER 토큰 유효 기한은 0보다 커야 합니다.");
        }
        Instant accessExpiresAt = issuedAt.plus(accessTtl);
        Instant refreshExpiresAt = issuedAt.plus(refreshTtl);

        JWTClaimsSet claims = new JWTClaimsSet.Builder()
            .issuer(ISSUER)
            .subject(String.valueOf(memberSn))
            .claim("typ", "USER")
            .claim("sid", sessionId)
            .issueTime(Date.from(issuedAt))
            .expirationTime(Date.from(accessExpiresAt))
            .build();

        String accessToken = sign(claims);
        String refreshToken = issueRefreshToken(memberSn, sessionId, "USER", issuedAt, refreshExpiresAt);
        return new TokenPair(accessToken, accessExpiresAt, refreshToken, refreshExpiresAt);
    }

    private String issueRefreshToken(
        Long memberSn, String sessionId, String tokenScope, Instant issuedAt, Instant expiresAt
    ) {
        return sign(new JWTClaimsSet.Builder()
            .issuer(ISSUER)
            .subject(String.valueOf(memberSn))
            .claim("sid", sessionId)
            .claim("typ", "REFRESH")
            .claim("tokenScope", tokenScope)
            .jwtID(UUID.randomUUID().toString())
            .issueTime(Date.from(issuedAt))
            .expirationTime(Date.from(expiresAt))
            .build());
    }

    public VerifiedRefreshToken verifyRefreshToken(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
        try {
            SignedJWT jwt = SignedJWT.parse(refreshToken);
            if (!JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm())
                || !jwt.verify(new RSASSAVerifier(jwtVerificationPublicKey))) {
                throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
            }

            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            long memberSn = Long.parseLong(claims.getSubject());
            String sessionId = claims.getStringClaim("sid");
            String tokenScope = claims.getStringClaim("tokenScope");
            String tokenId = claims.getJWTID();
            Date expiration = claims.getExpirationTime();
            if (expiration == null) {
                throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
            }
            Instant expiresAt = expiration.toInstant();
            if (!ISSUER.equals(claims.getIssuer()) || !"REFRESH".equals(claims.getStringClaim("typ"))
                || memberSn <= 0 || sessionId == null || sessionId.isBlank()
                || (!"USER".equals(tokenScope) && !"ONBOARDING".equals(tokenScope))
                || tokenId == null || tokenId.isBlank()
                || !expiresAt.isAfter(clock.instant())) {
                throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
            }
            return new VerifiedRefreshToken(memberSn, sessionId, tokenScope, expiresAt);
        } catch (ParseException | JOSEException | IllegalArgumentException e) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
    }

    public record VerifiedRefreshToken(long memberSn, String sessionId, String tokenScope, Instant expiresAt) {
    }

    /** Refresh Token을 Valkey에 안전하게 보관하기 위한 SHA-256 16진수 해시. */
    public String hashRefreshToken(String refreshToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(refreshToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 알고리즘을 사용할 수 없습니다.", e);
        }
    }

    private String sign(JWTClaimsSet claims) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
            jwt.sign(new RSASSASigner(jwtSigningPrivateKey));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException("JWT 서명에 실패했습니다.", e);
        }
    }

    private static String generateOpaqueRefreshToken() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
