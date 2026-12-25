package com.wxfacepay.core;

/**
 * WxFacePay 独立模块核心常量（纯 Java，零 Android 依赖）。
 * 作用域严格仅限 com.tencent.mm，绝不涉及 SystemUI 或任何第三方动画框架。
 */
public final class WxPayConstants {

    private WxPayConstants() {}

    public static final String WECHAT_PACKAGE = "com.tencent.mm";
    public static final String TENPAY_KEYBOARD_CLASS = "com.tenpay.android.wechat.MyKeyboardWindow";
    public static final String TENPAY_SECURE_EDIT_CLASS = "com.tenpay.android.wechat.TenpaySecureEditText";

    // 三组物理隔离存储：普通配置不含任何密文，密钥分片与密文物理分拆且仅验证成功瞬间按需读取
    public static final String PREFS_GROUP_CONFIG = "wxfacepay_prefs";
    public static final String PREFS_GROUP_VAULT_A = "wxfacepay_vault_a";
    public static final String PREFS_GROUP_VAULT_B = "wxfacepay_vault_b";

    // BiometricPrompt 中性系统验证文案
    public static final String PROMPT_TITLE = "面容验证";
    public static final String PROMPT_SUBTITLE_CONFIRM = "核对金额后点击确认完成支付";
    public static final String PROMPT_NEGATIVE_TEXT = "使用密码";

    // 超时保护：防误付确认模式给足核对金额时间（15s），免确认极速模式 7s 自动回退手输
    public static final long CONFIRM_MODE_TIMEOUT_MS = 15_000L;
    public static final long INSTANT_MODE_TIMEOUT_MS = 7_000L;

    // 微信 Tenpay 键盘拟人化逐位点击间隔范围（ms）
    public static final int HUMAN_KEY_DELAY_MIN_MS = 55;
    public static final int HUMAN_KEY_DELAY_MAX_MS = 110;
    public static final long RETRIGGER_COOLDOWN_MS = 1_200L;
}
