package com.wxfacepay.core;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 零硬编码密钥/种子的分片式本地加密库（纯 Java，零 Android 依赖）。
 *
 * 安全设计（根治全局写死种子与内存常驻风险）：
 * 1. 源码中不存在任何固定密码种子、固定加密密钥或固定盐值；
 * 2. 每次录入/修改 6 位支付密码，均由 SecureRandom 现场生成两份独立的 256-bit 真随机分片
 *    shareA 与 shareB（合成 AES-256 密钥 key = shareA XOR shareB）以及 96-bit 随机 GCM IV；
 * 3. shareA 与 (shareB + IV + 密文) 物理拆分存入两个独立的 RemotePreferences 分组，
 *    且通过 GCM AAD 强绑定单调递增的 vaultVersion（防篡改、防分片版本错配与降级回放）；
 * 4. 微信进程平时完全不缓存任何分片或密文，仅在支付白名单页通过 BiometricPrompt 认证的
 *    瞬间临时读取、解密为 char[6]，定位按键后立即 Arrays.fill 归零全部中间数组。
 */
public final class SplitKeyVault {

    public static final int PIN_LENGTH = 6;
    public static final int KEY_BYTES = 32; // 256-bit
    public static final int IV_BYTES = 12;  // 96-bit GCM nonce
    private static final int GCM_TAG_BITS = 128;
    private static final String CIPHER_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final byte[] AAD_DOMAIN = "wxfacepay.split.v1:".getBytes(StandardCharsets.UTF_8);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    public static final class SplitRecord {
        public final String shareAB64;
        public final String shareBB64;
        public final String payloadB64;
        public final long vaultVersion;

        public SplitRecord(String shareAB64, String shareBB64, String payloadB64, long vaultVersion) {
            this.shareAB64 = shareAB64 == null ? "" : shareAB64;
            this.shareBB64 = shareBB64 == null ? "" : shareBB64;
            this.payloadB64 = payloadB64 == null ? "" : payloadB64;
            this.vaultVersion = Math.max(0L, vaultVersion);
        }

        public boolean isComplete() {
            return vaultVersion > 0L
                    && !shareAB64.isEmpty()
                    && !shareBB64.isEmpty()
                    && !payloadB64.isEmpty();
        }
    }

    private SplitKeyVault() {}

    public static boolean isValidSixDigitPin(char[] pin) {
        if (pin == null || pin.length != PIN_LENGTH) return false;
        for (char c : pin) {
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    /**
     * 使用全新真随机 256-bit 分片密钥与 96-bit 随机 IV 对 6 位支付密码进行 AES-256-GCM 认证加密。
     */
    public static SplitRecord encrypt(char[] pin, long vaultVersion) {
        if (!isValidSixDigitPin(pin)) {
            throw new IllegalArgumentException("PIN must be exactly 6 ASCII digits");
        }
        if (vaultVersion <= 0L) {
            throw new IllegalArgumentException("vaultVersion must be positive");
        }

        byte[] shareA = new byte[KEY_BYTES];
        byte[] shareB = new byte[KEY_BYTES];
        byte[] aesKey = new byte[KEY_BYTES];
        byte[] iv = new byte[IV_BYTES];
        byte[] plain = new byte[PIN_LENGTH];
        byte[] payload = null;
        try {
            SECURE_RANDOM.nextBytes(shareA);
            SECURE_RANDOM.nextBytes(shareB);
            SECURE_RANDOM.nextBytes(iv);
            for (int i = 0; i < KEY_BYTES; i++) {
                aesKey[i] = (byte) (shareA[i] ^ shareB[i]);
            }
            for (int i = 0; i < PIN_LENGTH; i++) {
                plain[i] = (byte) pin[i];
            }

            Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(aesKey, "AES"),
                    new GCMParameterSpec(GCM_TAG_BITS, iv));
            cipher.updateAAD(buildAad(vaultVersion));
            byte[] ct = cipher.doFinal(plain);

            payload = new byte[IV_BYTES + ct.length];
            System.arraycopy(iv, 0, payload, 0, IV_BYTES);
            System.arraycopy(ct, 0, payload, IV_BYTES, ct.length);
            Arrays.fill(ct, (byte) 0);

            Base64.Encoder enc = Base64.getEncoder();
            return new SplitRecord(
                    enc.encodeToString(shareA),
                    enc.encodeToString(shareB),
                    enc.encodeToString(payload),
                    vaultVersion
            );
        } catch (Exception e) {
            throw new IllegalStateException("SplitKeyVault encrypt failed", e);
        } finally {
            wipe(shareA);
            wipe(shareB);
            wipe(aesKey);
            wipe(iv);
            wipe(plain);
            wipe(payload);
        }
    }

    /**
     * 校验双分片版本号一致后瞬时合成密钥并解密为 char[6]；任何异常、版本错配或篡改返回 null。
     * 调用方必须在使用完毕后立刻调用 wipe(pin)。
     */
    public static char[] decrypt(String shareAB64,
                                 long verA,
                                 String shareBB64,
                                 String payloadB64,
                                 long verB) {
        if (verA <= 0L || verA != verB) return null;
        if (shareAB64 == null || shareAB64.isEmpty()
                || shareBB64 == null || shareBB64.isEmpty()
                || payloadB64 == null || payloadB64.isEmpty()) {
            return null;
        }

        byte[] shareA = null;
        byte[] shareB = null;
        byte[] aesKey = null;
        byte[] payload = null;
        byte[] iv = null;
        byte[] ct = null;
        byte[] plain = null;
        try {
            Base64.Decoder dec = Base64.getDecoder();
            shareA = dec.decode(shareAB64);
            shareB = dec.decode(shareBB64);
            payload = dec.decode(payloadB64);

            if (shareA.length != KEY_BYTES || shareB.length != KEY_BYTES) {
                return null;
            }
            if (payload.length < IV_BYTES + PIN_LENGTH + (GCM_TAG_BITS / 8)) {
                return null;
            }

            aesKey = new byte[KEY_BYTES];
            for (int i = 0; i < KEY_BYTES; i++) {
                aesKey[i] = (byte) (shareA[i] ^ shareB[i]);
            }

            iv = Arrays.copyOfRange(payload, 0, IV_BYTES);
            ct = Arrays.copyOfRange(payload, IV_BYTES, payload.length);

            Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(aesKey, "AES"),
                    new GCMParameterSpec(GCM_TAG_BITS, iv));
            cipher.updateAAD(buildAad(verA));
            plain = cipher.doFinal(ct);

            if (plain.length != PIN_LENGTH) {
                return null;
            }
            char[] out = new char[PIN_LENGTH];
            for (int i = 0; i < PIN_LENGTH; i++) {
                out[i] = (char) (plain[i] & 0xFF);
            }
            if (!isValidSixDigitPin(out)) {
                wipe(out);
                return null;
            }
            return out;
        } catch (Throwable ignored) {
            return null;
        } finally {
            wipe(shareA);
            wipe(shareB);
            wipe(aesKey);
            wipe(payload);
            wipe(iv);
            wipe(ct);
            wipe(plain);
        }
    }

    public static void wipe(char[] data) {
        if (data != null) {
            Arrays.fill(data, '\0');
        }
    }

    public static void wipe(byte[] data) {
        if (data != null) {
            Arrays.fill(data, (byte) 0);
        }
    }

    private static byte[] buildAad(long vaultVersion) {
        ByteBuffer buf = ByteBuffer.allocate(AAD_DOMAIN.length + Long.BYTES);
        buf.put(AAD_DOMAIN);
        buf.putLong(vaultVersion);
        return buf.array();
    }
}
