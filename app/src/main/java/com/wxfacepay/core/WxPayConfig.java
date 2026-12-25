package com.wxfacepay.core;

/**
 * WxFacePay 非敏感运行配置（纯 Java，不可变）。
 *
 * 严格隔离原则：本对象绝不包含任何密码、密文或密钥分片，仅持有运行开关与单调版本号。
 */
public final class WxPayConfig {

    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_REQUIRE_CONFIRMATION = "require_confirmation";
    public static final String KEY_STRICT_WHITELIST = "strict_whitelist";
    public static final String KEY_VAULT_CONFIGURED = "vault_configured";
    public static final String KEY_CONFIG_VERSION = "config_version";
    public static final String KEY_VAULT_VERSION = "vault_version";

    // 分片凭据库键名（仅在 wxfacepay_vault_a / wxfacepay_vault_b 中使用，绝不进普通配置组）
    public static final String VAULT_KEY_SHARE_A = "sa";
    public static final String VAULT_KEY_SHARE_B = "sb";
    public static final String VAULT_KEY_PAYLOAD = "pl";
    public static final String VAULT_KEY_VERSION = "vv";

    public final boolean enabled;
    /** 默认 true：2D 人脸识别通过后需点击系统“确认”按钮才填入密码，防止误看屏幕自动扣款。 */
    public final boolean requireConfirmation;
    /** 默认 true：严格校验宿主 Activity 命中微信支付收银台白名单，防止误触发非支付密码框。 */
    public final boolean strictWhitelist;
    /** 仅表示是否已录入分片密文，不含任何密钥或密文数据。 */
    public final boolean vaultConfigured;
    public final long configVersion;
    public final long vaultVersion;

    public WxPayConfig(boolean enabled,
                       boolean requireConfirmation,
                       boolean strictWhitelist,
                       boolean vaultConfigured,
                       long configVersion,
                       long vaultVersion) {
        this.enabled = enabled;
        this.requireConfirmation = requireConfirmation;
        this.strictWhitelist = strictWhitelist;
        this.vaultConfigured = vaultConfigured;
        this.configVersion = Math.max(0L, configVersion);
        this.vaultVersion = Math.max(0L, vaultVersion);
    }

    public static WxPayConfig defaults() {
        return new WxPayConfig(
                false, // 未录密前默认关闭，录密后由用户开启
                true,  // 默认开启防误付确认
                true,  // 默认强制微信支付页白名单
                false,
                0L,
                0L
        );
    }

    public boolean isReadyToHook() {
        return enabled && vaultConfigured && vaultVersion > 0L;
    }

    public long promptTimeoutMs() {
        return requireConfirmation
                ? WxPayConstants.CONFIRM_MODE_TIMEOUT_MS
                : WxPayConstants.INSTANT_MODE_TIMEOUT_MS;
    }

    public WxPayConfig withEnabled(boolean v) {
        return new WxPayConfig(v, requireConfirmation, strictWhitelist,
                vaultConfigured, configVersion, vaultVersion);
    }

    public WxPayConfig withRequireConfirmation(boolean v) {
        return new WxPayConfig(enabled, v, strictWhitelist,
                vaultConfigured, configVersion, vaultVersion);
    }

    public WxPayConfig withStrictWhitelist(boolean v) {
        return new WxPayConfig(enabled, requireConfirmation, v,
                vaultConfigured, configVersion, vaultVersion);
    }

    public WxPayConfig withVaultState(boolean configured, long newVaultVersion) {
        return new WxPayConfig(enabled, requireConfirmation, strictWhitelist,
                configured, configVersion, newVaultVersion);
    }

    public WxPayConfig withConfigVersion(long v) {
        return new WxPayConfig(enabled, requireConfirmation, strictWhitelist,
                vaultConfigured, v, vaultVersion);
    }

    @Override
    public String toString() {
        return "WxPayConfig{enabled=" + enabled
                + ", confirm=" + requireConfirmation
                + ", strictWL=" + strictWhitelist
                + ", hasVault=" + vaultConfigured
                + ", cfgVer=" + configVersion
                + ", vaultVer=" + vaultVersion + "}";
    }
}
