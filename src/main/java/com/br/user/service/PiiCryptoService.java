package com.br.user.service;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * 개인정보(CI, 휴대폰 번호) 암호화(AES-256-GCM) 및 검색용 해시(SHA-256) 유틸리티.
 *
 * <p>보안 원칙:
 * <ul>
 *   <li>dev/prod 등 {@code local}/{@code test} 외 프로필에서는 {@code PII_ENCRYPTION_KEY}(Base64 32바이트) 주입이 필수이며
 *       누락·형식 오류·잘못된 키 길이 시 즉시 기동을 중단(Fail-Fast)한다.</li>
 *   <li>암호화마다 새로운 12바이트 랜덤 IV를 생성해 {@code [version(1B)=0x01][iv(12B)][ciphertext+tag]} 포맷으로 저장한다.</li>
 * </ul>
 */
@Slf4j
@Component
public class PiiCryptoService {

    private static final byte FORMAT_VERSION_V1 = 0x01;
    private static final int AES_256_KEY_BYTES = 32;
    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final String AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final SecretKey secretKey;

    public PiiCryptoService(
        @Value("${PII_ENCRYPTION_KEY:}") String base64Key,
        Environment environment
    ) {
        this.secretKey = resolveSecretKey(base64Key, environment);
    }

    /** 휴대폰 번호에서 하이픈·공백 등을 제거하고 숫자만 추출한다. */
    public String normalizePhone(String rawPhone) {
        if (rawPhone == null) {
            return "";
        }
        return rawPhone.replaceAll("[^0-9]", "");
    }

    /** CI 원문을 SHA-256 64자 소문자 16진수 해시(ci_hash)로 변환한다. */
    public String hashCi(String ci) {
        return sha256Hex(ci.strip());
    }

    /** 정규화한 휴대폰 번호를 SHA-256 64자 소문자 16진수 해시(telno_hash)로 변환한다. */
    public String hashPhone(String rawPhone) {
        return sha256Hex(normalizePhone(rawPhone));
    }

    /**
     * 로그인 실패 제한 Valkey 키 등 외부 노출 방지가 필요한 식별자를 HMAC-SHA256 64자 16진수로 변환한다.
     * PII_ENCRYPTION_KEY 기반 키드 해시를 사용해 원문 아이디 역추적을 차단한다.
     */
    public String hmacSha256Hex(String value) {
        if (value == null) {
            throw new IllegalArgumentException("HMAC 대상 값이 null일 수 없습니다.");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secretKey.getEncoded(), "HmacSHA256"));
            byte[] hashed = mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 계산에 실패했습니다.", e);
        }
    }

    /** 계좌번호에서 하이픈·공백 등을 제거하고 숫자만 추출한다. */
    public String normalizeAccountNumber(String rawAccountNumber) {
        if (rawAccountNumber == null) {
            return "";
        }
        return rawAccountNumber.replaceAll("[^0-9]", "");
    }

    /** 정규화한 계좌번호를 SHA-256 64자 소문자 16진수 해시(bacnt_no_hash)로 변환한다. */
    public String hashAccountNumber(String rawAccountNumber) {
        String normalized = normalizeAccountNumber(rawAccountNumber);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("계좌번호가 비어 있습니다.");
        }
        return sha256Hex(normalized);
    }

    public byte[] encryptMaskedAccountNumber(String maskedAccountNumber) {
        if (maskedAccountNumber == null || maskedAccountNumber.isBlank()) {
            throw new IllegalArgumentException("마스킹된 계좌번호가 비어 있습니다.");
        }
        return encryptUtf8(maskedAccountNumber.strip(), "마스킹된 계좌번호 암호화에 실패했습니다.");
    }

    public String hashFintechUseNum(String fintechUseNum) {
        if (fintechUseNum == null || fintechUseNum.isBlank()) {
            throw new IllegalArgumentException("핀테크이용번호가 비어 있습니다.");
        }
        return sha256Hex(fintechUseNum.strip());
    }

    /** 정규화한 계좌번호를 AES-256-GCM으로 암호화(bacnt_no_enc)한다. */
    public byte[] encryptAccountNumber(String rawAccountNumber) {
        String normalized = normalizeAccountNumber(rawAccountNumber);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("계좌번호가 비어 있습니다.");
        }
        return encryptUtf8(normalized, "계좌번호 암호화에 실패했습니다.");
    }

    /** 정규화한 휴대폰 번호를 AES-256-GCM으로 암호화한다. */
    public byte[] encryptPhone(String rawPhone) {
        return encryptUtf8(normalizePhone(rawPhone), "휴대폰 번호 암호화에 실패했습니다.");
    }

    private byte[] encryptUtf8(String plainText, String errorMessage) {
        byte[] iv = new byte[GCM_IV_BYTES];
        SECURE_RANDOM.nextBytes(iv);

        try {
            Cipher cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] cipherText = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));

            ByteBuffer buffer = ByteBuffer.allocate(1 + iv.length + cipherText.length);
            buffer.put(FORMAT_VERSION_V1);
            buffer.put(iv);
            buffer.put(cipherText);
            return buffer.array();
        } catch (Exception e) {
            throw new IllegalStateException(errorMessage, e);
        }
    }

    /** AES-256-GCM 암호문([0x01][iv(12B)][ciphertext+tag])을 복호화한다. */
    public String decryptPhone(byte[] encrypted) {
        return decryptUtf8(encrypted, "휴대폰 번호 복호화에 실패했습니다.");
    }

    /** AES-256-GCM 계좌번호 암호문을 복호화한다 (API-USR-19 마스킹 표시 전용). */
    public String decryptAccountNumber(byte[] encrypted) {
        return decryptUtf8(encrypted, "계좌번호 복호화에 실패했습니다.");
    }

    private String decryptUtf8(byte[] encrypted, String errorMessage) {
        if (encrypted == null || encrypted.length <= 1 + GCM_IV_BYTES) {
            throw new IllegalArgumentException("암호문 길이가 올바르지 않습니다.");
        }
        if (encrypted[0] != FORMAT_VERSION_V1) {
            throw new IllegalArgumentException("지원하지 않는 암호문 포맷 버전입니다.");
        }
        byte[] iv = new byte[GCM_IV_BYTES];
        System.arraycopy(encrypted, 1, iv, 0, GCM_IV_BYTES);
        int cipherOffset = 1 + GCM_IV_BYTES;
        int cipherLength = encrypted.length - cipherOffset;

        try {
            Cipher cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] plainBytes = cipher.doFinal(encrypted, cipherOffset, cipherLength);
            return new String(plainBytes, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException(errorMessage, e);
        }
    }

    private static SecretKey resolveSecretKey(String base64Key, Environment environment) {
        if (base64Key == null || base64Key.isBlank()) {
            if (!environment.acceptsProfiles(Profiles.of("local", "test"))) {
                throw new IllegalStateException(
                    "PII_ENCRYPTION_KEY가 설정되지 않았습니다. local/test 외 환경에서는 32바이트 Base64 AES 키가 필수입니다."
                );
            }
            log.warn("PII_ENCRYPTION_KEY가 비어 있어 local/test용 임시 AES-256 키를 생성합니다.");
            byte[] ephemeral = new byte[AES_256_KEY_BYTES];
            SECURE_RANDOM.nextBytes(ephemeral);
            return new SecretKeySpec(ephemeral, "AES");
        }

        final byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(base64Key.strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("PII_ENCRYPTION_KEY가 올바른 Base64 형식이 아닙니다.", e);
        }
        if (decoded.length != AES_256_KEY_BYTES) {
            throw new IllegalStateException(
                "PII_ENCRYPTION_KEY는 디코딩 후 정확히 32바이트(AES-256)여야 합니다. 현재=" + decoded.length + "바이트"
            );
        }
        return new SecretKeySpec(decoded, "AES");
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 알고리즘을 사용할 수 없습니다.", e);
        }
    }
}
