package com.wxfacepay.app;

import com.wxfacepay.core.WxPayConfig;
import com.wxfacepay.core.WxPayConstants;

import org.junit.Test;

import java.util.HashMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * ConfigStore 默认安全边界、序列化与「离线清密重连绝不复活」仲裁单测。
 */
public class ConfigStoreTest {

    @Test
    public void defaultsEnforceSafeAntiMispayAndWhitelist() {
        WxPayConfig def = WxPayConfig.defaults();
        assertFalse("Module must default OFF before PIN setup", def.enabled);
        assertTrue("Anti-mispay confirmation must default ON", def.requireConfirmation);
        assertTrue("Strict WeChat pay whitelist must default ON", def.strictWhitelist);
        assertFalse(def.vaultConfigured);
        assertFalse(def.isReadyToHook());
        assertEquals(WxPayConstants.CONFIRM_MODE_TIMEOUT_MS, def.promptTimeoutMs());
        assertEquals(WxPayConstants.INSTANT_MODE_TIMEOUT_MS,
                def.withRequireConfirmation(false).promptTimeoutMs());
    }

    @Test
    public void configMapRoundTripNeverContainsSecretFields() {
        WxPayConfig c = new WxPayConfig(true, false, true, true, 9L, 3L);
        HashMap<String, Object> map = ConfigStore.toConfigMap(c);
        assertFalse(map.containsKey(WxPayConfig.VAULT_KEY_SHARE_A));
        assertFalse(map.containsKey(WxPayConfig.VAULT_KEY_SHARE_B));
        assertFalse(map.containsKey(WxPayConfig.VAULT_KEY_PAYLOAD));

        WxPayConfig restored = ConfigStore.fromConfigMap(map);
        assertTrue(restored.enabled);
        assertFalse(restored.requireConfirmation);
        assertTrue(restored.strictWhitelist);
        assertTrue(restored.vaultConfigured);
        assertEquals(9L, restored.configVersion);
        assertEquals(3L, restored.vaultVersion);
    }

    @Test
    public void offlinePinClearNeverResurrectsOldRemoteVaultOnReconnect() {
        // 远端停留在旧版：已录密 v3、已开启
        WxPayConfig staleRemote = new WxPayConfig(true, true, true, true, 10L, 3L);

        // 用户在离线状态下点击“一键彻底清除密码”：本地 vaultConfigured=false, vaultVersion=4, vaultDirty=true
        WxPayConfig localCleared = new WxPayConfig(false, true, true, false, 11L, 4L);

        ConfigStore.MergeDecision d = ConfigStore.resolveMerge(localCleared, true, true, staleRemote);
        assertFalse("Cleared PIN must stay cleared on reconnect", d.effectiveConfig.vaultConfigured);
        assertFalse("Enabled flag must stay false after clear", d.effectiveConfig.enabled);
        assertEquals(4L, d.effectiveConfig.vaultVersion);
        assertTrue("Must overwrite remote config", d.pushConfigToRemote);
        assertTrue("Must overwrite remote vault shares with empty", d.pushVaultToRemote);
    }

    @Test
    public void cleanLocalAcceptsNewerRemoteConfig() {
        WxPayConfig local = new WxPayConfig(false, true, true, false, 1L, 0L);
        WxPayConfig remote = new WxPayConfig(true, true, true, true, 5L, 2L);

        ConfigStore.MergeDecision d = ConfigStore.resolveMerge(local, false, false, remote);
        assertTrue(d.effectiveConfig.vaultConfigured);
        assertEquals(5L, d.effectiveConfig.configVersion);
        assertFalse(d.pushConfigToRemote);
        assertFalse(d.pushVaultToRemote);
    }
}
