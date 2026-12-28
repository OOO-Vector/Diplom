package com.teamai.orchestrator.github;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

@Component
class GitHubSecrets {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final SecretKeySpec encryption;
    private final SecretKeySpec webhook;

    GitHubSecrets(@Value("${teamai.github.state-key:}") String key,
                  @Value("${teamai.github.webhook-secret:}") String webhookSecret) {
        byte[] decoded=key.isBlank()?null:decode(key);
        if (decoded!=null && decoded.length!=32) throw new IllegalArgumentException("Invalid GitHub state key");
        encryption=decoded==null?null:new SecretKeySpec(decoded,"AES");
        webhook=webhookSecret.isBlank()?null:new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8),"HmacSHA256");
    }

    boolean canAuthorize() { return encryption!=null; }
    boolean canVerifyWebhook() { return webhook!=null; }

    static String randomToken() { return GitHubClient.encode(randomBytes(32)); }
    static byte[] digest(String value) { return digest(value.getBytes(StandardCharsets.UTF_8)); }
    static byte[] digest(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    byte[] protect(String verifier,byte[] stateDigest) {
        byte[] nonce=randomBytes(12);
        byte[] result=crypt(Cipher.ENCRYPT_MODE,nonce,stateDigest,verifier.getBytes(StandardCharsets.US_ASCII));
        byte[] combined=Arrays.copyOf(nonce,nonce.length+result.length);
        System.arraycopy(result,0,combined,nonce.length,result.length);
        return combined;
    }

    String unprotect(byte[] ciphertext,byte[] stateDigest) {
        return new String(crypt(Cipher.DECRYPT_MODE,Arrays.copyOf(ciphertext,12),stateDigest,
                Arrays.copyOfRange(ciphertext,12,ciphertext.length)),StandardCharsets.US_ASCII);
    }

    boolean validSignature(byte[] body,String signature) {
        if (signature==null || !signature.matches("sha256=[0-9a-f]{64}")) return false;
        try {
            Mac hmac=Mac.getInstance("HmacSHA256");
            hmac.init(webhook);
            return MessageDigest.isEqual(hmac.doFinal(body),HexFormat.of().parseHex(signature.substring(7)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Webhook signature verification unavailable");
        }
    }

    private byte[] crypt(int mode,byte[] nonce,byte[] stateDigest,byte[] value) {
        try {
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode,encryption,new GCMParameterSpec(128,nonce));
            cipher.updateAAD(stateDigest);
            return cipher.doFinal(value);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("GitHub verifier protection failed");
        }
    }

    private static byte[] randomBytes(int length) {
        byte[] bytes=new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static byte[] decode(String key) {
        try {
            return Base64.getDecoder().decode(key);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid GitHub state key");
        }
    }
}
