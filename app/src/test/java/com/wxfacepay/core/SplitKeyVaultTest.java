package com.wxfacepay.core;

import org.junit.Test;

import java.util.Base64;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * SplitKeyVault 无硬编码密钥分片加密库单元测试：
 * 覆盖 6 位数字校验、全随机分片不重复、版本绑定 AAD 防降级/篡改、以及内存擦除。
 */
public class SplitKeyVaultTest {

    @Test
    public void encryptDecryptRoundTripAndFreshRandomnessPerEncryption() {
        char[] pin = "135790".toCharArray();
        SplitKeyVault.SplitRecord r1 = SplitKeyVault.encrypt(pin, 1L);
        SplitKeyVault.SplitRecord r2 = SplitKeyVault.encrypt(pin, 1L);

        assertTrue(r1.isComplete());
        assertTrue(r2.isComplete());
        assertNotEquals("Each encryption must generate a fresh shareA", r1.shareAB64, r2.shareAB64);
        assertNotEquals("Each encryption must generate a fresh shareB", r1.shareBB64, r2.shareBB64);
        assertNotEquals("Each encryption must generate a fresh IV/ciphertext", r1.payloadB64, r2.payloadB64);

        char[] dec1 = SplitKeyVault.decrypt(r1.shareAB64, r1.vaultVersion, r1.shareBB64, r1.payloadB64, r1.vaultVersion);
        char[] dec2 = SplitKeyVault.decrypt(r2.shareAB64, r2.vaultVersion, r2.shareBB64, r2.payloadB64, r2.vaultVersion);
        assertArrayEquals(pin, dec1);
        assertArrayEquals(pin, dec2);

        SplitKeyVault.wipe(dec1);
        for (char c : dec1) {
            assertTrue(c == '\0');
        }
    }

    @Test
    public void rejectsVersionMismatchTamperedShareOrTamperedPayload() {
        SplitKeyVault.SplitRecord r = SplitKeyVault.encrypt("246810".toCharArray(), 7L);

        // 版本号不匹配或被降级篡改 → 必须失败
        assertNull(SplitKeyVault.decrypt(r.shareAB64, 7L, r.shareBB64, r.payloadB64, 8L));
        assertNull(SplitKeyVault.decrypt(r.shareAB64, 6L, r.shareBB64, r.payloadB64, 6L));
        assertNull(SplitKeyVault.decrypt(r.shareAB64, 0L, r.shareBB64, r.payloadB64, 0L));

        // 篡改 shareA 任意字节 → GCM 认证失败
        byte[] badShareA = Base64.getDecoder().decode(r.shareAB64);
        badShareA[0] ^= 0x01;
        assertNull(SplitKeyVault.decrypt(
                Base64.getEncoder().encodeToString(badShareA), 7L,
                r.shareBB64, r.payloadB64, 7L));

        // 篡改 payload 任意字节 → GCM 认证失败
        byte[] badPayload = Base64.getDecoder().decode(r.payloadB64);
        badPayload[badPayload.length - 1] ^= 0x01;
        assertNull(SplitKeyVault.decrypt(
                r.shareAB64, 7L, r.shareBB64,
                Base64.getEncoder().encodeToString(badPayload), 7L));

        // 缺失任意分片 → 必须失败
        assertNull(SplitKeyVault.decrypt("", 7L, r.shareBB64, r.payloadB64, 7L));
        assertNull(SplitKeyVault.decrypt(r.shareAB64, 7L, "", r.payloadB64, 7L));
        assertNull(SplitKeyVault.decrypt(r.shareAB64, 7L, r.shareBB64, "", 7L));
    }

    @Test
    public void validatesSixDigitPinStrictly() {
        assertTrue(SplitKeyVault.isValidSixDigitPin("000000".toCharArray()));
        assertTrue(SplitKeyVault.isValidSixDigitPin("987654".toCharArray()));
        assertFalse(SplitKeyVault.isValidSixDigitPin(null));
        assertFalse(SplitKeyVault.isValidSixDigitPin("12345".toCharArray()));
        assertFalse(SplitKeyVault.isValidSixDigitPin("1234567".toCharArray()));
        assertFalse(SplitKeyVault.isValidSixDigitPin("12345a".toCharArray()));
    }
}
