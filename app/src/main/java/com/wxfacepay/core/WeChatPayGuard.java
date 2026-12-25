package com.wxfacepay.core;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 微信支付页强制白名单/黑名单门控、单窗防重入、冷却节流与拟人化按键间隔器（纯 Java）。
 *
 * 与原版的核心安全升级：
 * - canTriggerOnActivity() 必须在拉起 BiometricPrompt 前及认证成功填入前两次强制调用；
 * - 任何修改/设置/找回/重置/绑卡/解绑/实名/注销类页面无论开关如何均永久硬拒绝；
 * - strictWhitelist=true（默认开启）时严格要求精确命中已知微信支付收银台白名单 Activity。
 */
public final class WeChatPayGuard {

    /** 微信 8.0.x 实证支付收银台/转账/红包/小程序支付/零钱提现/零钱通支付宿主白名单。 */
    private static final Set<String> PAY_ACTIVITY_SIMPLE_NAMES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    // 通用收银台与密码验证支付
                    "WalletPayUI",
                    "WalletPayCustomUI",
                    "WalletPayDeductUI",
                    "WalletCheckPwdUI",
                    "WalletCheckPwdNewUI",
                    // 小程序 / LiteApp 支付
                    "WxaLiteAppPayTransparentLiteUI",
                    "WalletAppBrandPayUI",
                    // 转账与收付款
                    "RemittanceUI",
                    "RemittanceBusiUI",
                    "RemittanceNewUI",
                    "RemittanceOSUI",
                    "RemittanceF2fDynamicCodeUI",
                    "WalletOfflineCoinPurseUI",
                    "CollectMainUI",
                    // 红包与群收款
                    "LuckyMoneyPrepareUI",
                    "LuckyMoneyNewYearSendUI",
                    "LuckyMoneyBusiPrepareUI",
                    "LaunchAAUI",
                    "PaylistAAUI",
                    // 零钱提现与零钱通
                    "WalletBalanceFetchPwdInputUI",
                    "WalletBalanceFetchUI",
                    "WalletLqtCheckPwdInputDialogUI",
                    "WalletLqtSaveFetchUI"
            ))
    );

    /** 高危非支付密码操作页黑名单关键词（大小写不敏感）：任何模式下永久禁止自动填入！ */
    private static final String[] EXCLUDED_SENSITIVE_KEYWORDS_LOWER = {
            "setpassword",
            "resetpwd",
            "modifypwd",
            "pwdconfirm",
            "changepwd",
            "changepaypwd",
            "createpwd",
            "forgetpwd",
            "bindcard",
            "unbind",
            "bankcard",
            "realname",
            "authen",
            "verifyid",
            "closeaccount",
            "security",
            "gesture",
            "switchaccount"
    };

    private static final int MAX_TRACKED_WINDOWS = 64;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final LinkedHashSet<Integer> triggeredTokens = new LinkedHashSet<>();
    private long lastTriggerAtMs = -WxPayConstants.RETRIGGER_COOLDOWN_MS;

    public static boolean isExcludedSensitiveActivity(String activityClassName) {
        if (activityClassName == null || activityClassName.trim().isEmpty()) {
            return true;
        }
        String lower = activityClassName.trim().toLowerCase(Locale.ROOT);
        for (String kw : EXCLUDED_SENSITIVE_KEYWORDS_LOWER) {
            if (lower.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isWhitelistedPayActivity(String activityClassName) {
        if (activityClassName == null || activityClassName.trim().isEmpty()) {
            return false;
        }
        if (isExcludedSensitiveActivity(activityClassName)) {
            return false;
        }
        String simple = extractSimpleName(activityClassName);
        return PAY_ACTIVITY_SIMPLE_NAMES.contains(simple);
    }

    /**
     * 统一支付页门控入口（必须在触发 BiometricPrompt 与执行填入前强制调用）：
     * 1. 空类名或命中敏感操作黑名单一律拒绝；
     * 2. strictWhitelist == true（默认）：必须精确命中微信支付收银台白名单；
     * 3. strictWhitelist == false：放行白名单以外的微信支付弹窗（仍强制遵守黑名单硬拒绝）。
     */
    public static boolean canTriggerOnActivity(String activityClassName, boolean strictWhitelist) {
        if (activityClassName == null || activityClassName.trim().isEmpty()) {
            return false;
        }
        if (isExcludedSensitiveActivity(activityClassName)) {
            return false;
        }
        if (strictWhitelist) {
            return isWhitelistedPayActivity(activityClassName);
        }
        return true;
    }

    /**
     * 单窗防重入 + 全局最短冷却门控（防同一支付窗重复弹窗或异常连弹）。
     */
    public synchronized boolean tryAcquireWindowToken(int windowIdentityHash, long nowUptimeMs) {
        if (triggeredTokens.contains(windowIdentityHash)) {
            return false;
        }
        if (nowUptimeMs >= 0L && (nowUptimeMs - lastTriggerAtMs) < WxPayConstants.RETRIGGER_COOLDOWN_MS) {
            return false;
        }
        if (triggeredTokens.size() >= MAX_TRACKED_WINDOWS) {
            Integer oldest = triggeredTokens.iterator().next();
            triggeredTokens.remove(oldest);
        }
        triggeredTokens.add(windowIdentityHash);
        if (nowUptimeMs >= 0L) {
            lastTriggerAtMs = nowUptimeMs;
        }
        return true;
    }

    public synchronized void releaseWindowToken(int windowIdentityHash) {
        triggeredTokens.remove(windowIdentityHash);
    }

    public synchronized boolean isWindowConsumed(int windowIdentityHash) {
        return triggeredTokens.contains(windowIdentityHash);
    }

    public synchronized void clearAll() {
        triggeredTokens.clear();
        lastTriggerAtMs = -WxPayConstants.RETRIGGER_COOLDOWN_MS;
    }

    /** 生成 6 位拟人化随机点击间隔（55~110ms）。 */
    public static int[] generateHumanKeyDelays(int count) {
        int n = Math.max(0, count);
        int[] delays = new int[n];
        int span = WxPayConstants.HUMAN_KEY_DELAY_MAX_MS - WxPayConstants.HUMAN_KEY_DELAY_MIN_MS + 1;
        for (int i = 0; i < n; i++) {
            delays[i] = WxPayConstants.HUMAN_KEY_DELAY_MIN_MS + RANDOM.nextInt(span);
        }
        return delays;
    }

    private static String extractSimpleName(String className) {
        String s = className.trim();
        int slash = s.lastIndexOf('/');
        if (slash >= 0) s = s.substring(slash + 1);
        int dot = s.lastIndexOf('.');
        if (dot >= 0) s = s.substring(dot + 1);
        int dollar = s.lastIndexOf('$');
        if (dollar >= 0) s = s.substring(0, dollar);
        return s;
    }
}
