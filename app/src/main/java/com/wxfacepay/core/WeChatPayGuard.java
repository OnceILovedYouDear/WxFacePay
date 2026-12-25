package com.wxfacepay.core;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 微信支付页强制白名单/黑名单门控、Kinda 容器上下文识别、单窗防重入与拟人化按键间隔器（纯 Java）。
 *
 * v1.0.1 真机微信 8.0.79 适配：
 * - 补齐微信 Kinda 跨平台收银台容器 Activity（UIPageFragmentActivity / UIPageSheetActivity /
 *   UIPageGenericActivity / ModalFragmentActivity，真机转账收银台实证为 UIPageFragmentActivity + payDeskMain）；
 * - 对 Kinda 容器同步校验页面上下文（topShowFragment / Intent / 短标题文案），
 *   精确放行支付收银台并硬拦截容器内打开的修改/设置/重置密码、绑卡与实名页面。
 */
public final class WeChatPayGuard {

    /** 微信原生支付收银台/转账/红包/小程序支付/零钱提现/零钱通 Activity 白名单。 */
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

    /**
     * 微信 8.x Kinda 跨平台支付收银台容器 Activity（真机 8.0.79 实证：payDeskMain 跑在 UIPageFragmentActivity）。
     * 命中此类容器时，须结合 pageContext 黑名单排除容器内非支付的改密/绑卡/实名页面。
     */
    private static final Set<String> KINDA_CONTAINER_SIMPLE_NAMES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "UIPageFragmentActivity",
                    "UIPageSheetActivity",
                    "UIPageGenericActivity",
                    "ModalFragmentActivity"
            ))
    );

    /** 高危非支付密码操作页类名黑名单关键词（大小写不敏感）：任何模式下永久禁止自动填入！ */
    private static final String[] EXCLUDED_ACTIVITY_KEYWORDS_LOWER = {
            "setpassword",
            "setpwd",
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

    /** Kinda 容器内高危页面上下文黑名单（覆盖 Fragment 名、Kinda pageName 与中文标题文案）。 */
    private static final String[] EXCLUDED_CONTEXT_KEYWORDS_LOWER = {
            "setpassword",
            "setpwd",
            "resetpwd",
            "modifypwd",
            "changepwd",
            "changepaypwd",
            "forgetpwd",
            "bindcard",
            "unbindcard",
            "realname",
            "closeaccount",
            "设置支付密码",
            "修改支付密码",
            "重置支付密码",
            "忘记支付密码",
            "找回支付密码",
            "请再次输入以确认",
            "设置新密码",
            "添加银行卡",
            "绑定银行卡",
            "解绑银行卡",
            "实名认证",
            "注销微信支付"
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
        for (String kw : EXCLUDED_ACTIVITY_KEYWORDS_LOWER) {
            if (lower.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isExcludedSensitiveContext(String pageContext) {
        if (pageContext == null || pageContext.isEmpty()) {
            return false;
        }
        String lower = pageContext.toLowerCase(Locale.ROOT);
        for (String kw : EXCLUDED_CONTEXT_KEYWORDS_LOWER) {
            if (lower.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isKindaContainerActivity(String activityClassName) {
        if (activityClassName == null || activityClassName.trim().isEmpty()) {
            return false;
        }
        return KINDA_CONTAINER_SIMPLE_NAMES.contains(extractSimpleName(activityClassName));
    }

    public static boolean isWhitelistedPayActivity(String activityClassName) {
        if (activityClassName == null || activityClassName.trim().isEmpty()) {
            return false;
        }
        if (isExcludedSensitiveActivity(activityClassName)) {
            return false;
        }
        String simple = extractSimpleName(activityClassName);
        return PAY_ACTIVITY_SIMPLE_NAMES.contains(simple)
                || KINDA_CONTAINER_SIMPLE_NAMES.contains(simple);
    }

    public static boolean canTriggerOnActivity(String activityClassName, boolean strictWhitelist) {
        return canTriggerOnActivity(activityClassName, null, strictWhitelist);
    }

    /**
     * 统一支付页门控入口（必须在触发 BiometricPrompt 与执行填入前两次强制调用）：
     * 1. 空类名、命中敏感 Activity 黑名单或命中敏感页面上下文黑名单一律拒绝；
     * 2. strictWhitelist == true（默认）：必须精确命中微信原生支付白名单或 Kinda 收银台容器白名单；
     * 3. strictWhitelist == false：放行其他支付弹窗（仍强制遵守类名+上下文双重黑名单）。
     */
    public static boolean canTriggerOnActivity(String activityClassName,
                                               String pageContext,
                                               boolean strictWhitelist) {
        if (activityClassName == null || activityClassName.trim().isEmpty()) {
            return false;
        }
        if (isExcludedSensitiveActivity(activityClassName)) {
            return false;
        }
        if (isExcludedSensitiveContext(pageContext)) {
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
