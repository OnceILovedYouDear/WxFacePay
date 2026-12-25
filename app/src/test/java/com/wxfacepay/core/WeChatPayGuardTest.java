package com.wxfacepay.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * WeChatPayGuard 强制支付页白名单、高危页永久黑名单、单窗防重入与冷却单测。
 */
public class WeChatPayGuardTest {

    @Test
    public void strictWhitelistAllowsRealPayActivitiesAndRejectsUnknownPages() {
        String[] allowed = {
                "com.tencent.mm.plugin.wallet.pay.ui.WalletPayUI",
                "com.tencent.mm.plugin.wallet.pay.ui.WalletPayCustomUI",
                "com.tencent.mm.plugin.remittance.ui.RemittanceUI",
                "com.tencent.mm.plugin.remittance.ui.RemittanceBusiUI",
                "com.tencent.mm.plugin.wallet_core.ui.WalletCheckPwdUI",
                "com.tencent.mm.plugin.wallet_core.ui.WalletCheckPwdNewUI",
                "com.tencent.mm.plugin.lite.ui.WxaLiteAppPayTransparentLiteUI",
                "com.tencent.mm.plugin.luckymoney.ui.LuckyMoneyPrepareUI",
                "com.tencent.mm.plugin.wallet.balance.ui.WalletBalanceFetchPwdInputUI",
                "com.tencent.mm.plugin.wallet.balance.ui.lqt.WalletLqtCheckPwdInputDialogUI"
        };
        for (String cls : allowed) {
            assertTrue("Expected whitelist allow: " + cls,
                    WeChatPayGuard.canTriggerOnActivity(cls, true));
        }

        // 严格白名单模式必须拒绝未知/非支付页（如聊天页、设置页、小程序普通页）
        assertFalse(WeChatPayGuard.canTriggerOnActivity("com.tencent.mm.ui.LauncherUI", true));
        assertFalse(WeChatPayGuard.canTriggerOnActivity("com.tencent.mm.plugin.appbrand.ui.AppBrandUI", true));
        assertFalse(WeChatPayGuard.canTriggerOnActivity("com.tencent.mm.ui.RandomInputUI", true));
        assertFalse(WeChatPayGuard.canTriggerOnActivity("", true));
        assertFalse(WeChatPayGuard.canTriggerOnActivity(null, true));
    }

    @Test
    public void sensitiveSetupModifyBindActivitiesAreAlwaysBlockedInBothModes() {
        String[] blocked = {
                "com.tencent.mm.plugin.wallet_core.ui.WalletSetPasswordUI",
                "com.tencent.mm.plugin.wallet_core.ui.WalletPwdConfirmUI",
                "com.tencent.mm.plugin.wallet.pwd.ui.WalletResetPwdUI",
                "com.tencent.mm.plugin.wallet.pwd.ui.WalletModifyPwdUI",
                "com.tencent.mm.plugin.wallet.pwd.ui.WalletForgetPwdUI",
                "com.tencent.mm.plugin.wallet.bind.ui.WalletBindCardUI",
                "com.tencent.mm.plugin.wallet_core.ui.WalletBankcardIdUI",
                "com.tencent.mm.plugin.wallet_core.id_verify.RealNameVerifyUI",
                "com.tencent.mm.plugin.wallet.pwd.ui.WalletSecuritySettingUI"
        };
        for (String cls : blocked) {
            assertFalse("Strict mode must block " + cls, WeChatPayGuard.canTriggerOnActivity(cls, true));
            assertFalse("Relaxed mode must ALSO block " + cls, WeChatPayGuard.canTriggerOnActivity(cls, false));
        }
    }

    @Test
    public void windowTokenDedupCooldownAndHumanDelaysWork() {
        WeChatPayGuard guard = new WeChatPayGuard();
        assertTrue(guard.tryAcquireWindowToken(1001, 5000L));
        assertFalse("Same window must not retrigger", guard.tryAcquireWindowToken(1001, 9000L));
        assertFalse("Cooldown must block rapid trigger on another window",
                guard.tryAcquireWindowToken(1002, 5500L));
        assertTrue("After cooldown, new window succeeds",
                guard.tryAcquireWindowToken(1002, 6500L));

        guard.releaseWindowToken(1001);
        assertFalse(guard.isWindowConsumed(1001));
        assertTrue(guard.tryAcquireWindowToken(1001, 8000L));

        int[] delays = WeChatPayGuard.generateHumanKeyDelays(6);
        assertEquals(6, delays.length);
        for (int d : delays) {
            assertTrue(d >= WxPayConstants.HUMAN_KEY_DELAY_MIN_MS
                    && d <= WxPayConstants.HUMAN_KEY_DELAY_MAX_MS);
        }
    }
}
