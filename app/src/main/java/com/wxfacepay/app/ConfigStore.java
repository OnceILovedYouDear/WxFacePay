package com.wxfacepay.app;

import android.content.Context;
import android.content.SharedPreferences;

import com.wxfacepay.core.SplitKeyVault;
import com.wxfacepay.core.WxPayConfig;
import com.wxfacepay.core.WxPayConstants;

import java.util.HashMap;
import java.util.Map;

/**
 * 三组物理隔离存储与双端防复活同步中心（App ↔ WeChat，绝不触碰 SystemUI）。
 *
 * 防离线清密/改配重连复活机制：
 * - 普通配置（wxfacepay_prefs）与两个密钥分片组（wxfacepay_vault_a / wxfacepay_vault_b）分别追踪
 *   单调递增版本号（configVersion / vaultVersion）及本地脏标记（_cfg_dirty / _vault_dirty）；
 * - 离线点击“一键清除密码”后，本地立即清空两个分片组并递增 vaultVersion、置 _vault_dirty=true；
 * - 下次 LSPosed 重连时，仲裁器判定本地版本号更高或存在脏标记，立即向远端覆写空分片与新版本号，
 *   100% 杜绝已清除的支付密码在重连后从远端复活！
 */
public final class ConfigStore {

    private static final String META_CFG_DIRTY = "_cfg_dirty";
    private static final String META_VAULT_DIRTY = "_vault_dirty";

    public static final class SyncResult {
        public final boolean localSaved;
        public final boolean remoteSynced;

        public SyncResult(boolean localSaved, boolean remoteSynced) {
            this.localSaved = localSaved;
            this.remoteSynced = remoteSynced;
        }
    }

    public static final class MergeDecision {
        public final WxPayConfig effectiveConfig;
        public final boolean pushConfigToRemote;
        public final boolean pushVaultToRemote;

        public MergeDecision(WxPayConfig effectiveConfig,
                             boolean pushConfigToRemote,
                             boolean pushVaultToRemote) {
            this.effectiveConfig = effectiveConfig;
            this.pushConfigToRemote = pushConfigToRemote;
            this.pushVaultToRemote = pushVaultToRemote;
        }
    }

    private ConfigStore() {}

    /**
     * 纯 Java 可测的离线优先仲裁规则：
     * - 任意本地未同步脏标记或本地版本号严格更高 → 以本地为准并强制回推远端（包括空分片清密）；
     * - 仅当本地完全干净且远端版本号 >= 本地版本号时，才从远端恢复配置状态。
     */
    public static MergeDecision resolveMerge(WxPayConfig local,
                                             boolean cfgDirty,
                                             boolean vaultDirty,
                                             WxPayConfig remote) {
        WxPayConfig safeLocal = local == null ? WxPayConfig.defaults() : local;
        if (remote == null) {
            return new MergeDecision(safeLocal, true, vaultDirty || safeLocal.vaultVersion > 0L);
        }

        boolean localVaultWins = vaultDirty || safeLocal.vaultVersion > remote.vaultVersion;
        boolean localCfgWins = cfgDirty || safeLocal.configVersion > remote.configVersion || localVaultWins;

        if (localCfgWins) {
            WxPayConfig merged = localVaultWins
                    ? safeLocal
                    : safeLocal.withVaultState(remote.vaultConfigured, remote.vaultVersion);
            return new MergeDecision(merged, true, localVaultWins);
        }

        return new MergeDecision(remote, false, false);
    }

    /** App 启动/恢复时加载配置并在 LSPosed 可用时执行防复活同步。 */
    public static WxPayConfig loadForApp(Context context) {
        WxPayConfig local = loadLocalConfig(context);
        boolean cfgDirty = isFlagSet(context, META_CFG_DIRTY);
        boolean vaultDirty = isFlagSet(context, META_VAULT_DIRTY);

        if (XposedServiceHolder.available()) {
            Map<String, Object> remoteMap =
                    XposedServiceHolder.readRemotePreferences(WxPayConstants.PREFS_GROUP_CONFIG);
            WxPayConfig remote = (remoteMap != null && !remoteMap.isEmpty())
                    ? fromConfigMap(remoteMap)
                    : null;

            MergeDecision decision = resolveMerge(local, cfgDirty, vaultDirty, remote);
            if (decision.pushVaultToRemote) {
                boolean vaultSynced = pushLocalVaultToRemote(context, decision.effectiveConfig);
                if (vaultSynced) {
                    setFlag(context, META_VAULT_DIRTY, false);
                }
            }
            if (decision.pushConfigToRemote) {
                boolean cfgSynced = XposedServiceHolder.writeRemotePreferences(
                        WxPayConstants.PREFS_GROUP_CONFIG, toConfigMap(decision.effectiveConfig));
                saveLocalConfig(context, decision.effectiveConfig, !cfgSynced);
                return decision.effectiveConfig;
            }
            saveLocalConfig(context, decision.effectiveConfig, false);
            return decision.effectiveConfig;
        }
        return local;
    }

    /** 仅保存非敏感配置开关（不触碰密码分片组）。 */
    public static SyncResult saveConfigForApp(Context context, WxPayConfig next) {
        WxPayConfig base = next == null ? WxPayConfig.defaults() : next;
        WxPayConfig curLocal = loadLocalConfig(context);
        long nextCfgVer = Math.max(base.configVersion, curLocal.configVersion) + 1L;
        WxPayConfig stamped = base.withConfigVersion(nextCfgVer);

        boolean localOk = saveLocalConfig(context, stamped, true);
        boolean remoteOk = false;
        if (XposedServiceHolder.available()) {
            remoteOk = XposedServiceHolder.writeRemotePreferences(
                    WxPayConstants.PREFS_GROUP_CONFIG, toConfigMap(stamped));
            if (remoteOk) {
                saveLocalConfig(context, stamped, false);
            }
        }
        return new SyncResult(localOk, remoteOk);
    }

    /**
     * 录入/更换 6 位支付密码：每次生成全新真随机 256-bit 双分片并分拆存入两个独立分组。
     */
    public static SyncResult savePinForApp(Context context, char[] pin, WxPayConfig current) {
        WxPayConfig base = current == null ? loadLocalConfig(context) : current;
        WxPayConfig curLocal = loadLocalConfig(context);
        long nextVaultVer = Math.max(base.vaultVersion, curLocal.vaultVersion) + 1L;
        long nextCfgVer = Math.max(base.configVersion, curLocal.configVersion) + 1L;

        SplitKeyVault.SplitRecord record = SplitKeyVault.encrypt(pin, nextVaultVer);
        boolean localVaultOk = saveLocalVault(context, record);
        setFlag(context, META_VAULT_DIRTY, true);

        WxPayConfig stamped = base
                .withVaultState(true, nextVaultVer)
                .withEnabled(true)
                .withConfigVersion(nextCfgVer);
        boolean localCfgOk = saveLocalConfig(context, stamped, true);

        boolean remoteOk = false;
        if (XposedServiceHolder.available()) {
            boolean vaOk = XposedServiceHolder.writeRemotePreferences(
                    WxPayConstants.PREFS_GROUP_VAULT_A, toVaultAMap(record));
            boolean vbOk = XposedServiceHolder.writeRemotePreferences(
                    WxPayConstants.PREFS_GROUP_VAULT_B, toVaultBMap(record));
            boolean cfgOk = XposedServiceHolder.writeRemotePreferences(
                    WxPayConstants.PREFS_GROUP_CONFIG, toConfigMap(stamped));
            if (vaOk && vbOk) {
                setFlag(context, META_VAULT_DIRTY, false);
            }
            if (vaOk && vbOk && cfgOk) {
                saveLocalConfig(context, stamped, false);
                remoteOk = true;
            }
        }
        return new SyncResult(localVaultOk && localCfgOk, remoteOk);
    }

    /**
     * 一键彻底清除密码：本地立即覆写清零并递增 vaultVersion 标脏，
     * 即使离线清密，下次 LSPosed 重连时也立即覆写清空远端，绝不复活！
     */
    public static SyncResult clearPinForApp(Context context, WxPayConfig current) {
        WxPayConfig base = current == null ? loadLocalConfig(context) : current;
        WxPayConfig curLocal = loadLocalConfig(context);
        long nextVaultVer = Math.max(base.vaultVersion, curLocal.vaultVersion) + 1L;
        long nextCfgVer = Math.max(base.configVersion, curLocal.configVersion) + 1L;

        SplitKeyVault.SplitRecord emptyRecord = new SplitKeyVault.SplitRecord("", "", "", nextVaultVer);
        boolean localVaultOk = clearLocalVault(context, nextVaultVer);
        setFlag(context, META_VAULT_DIRTY, true);

        WxPayConfig stamped = base
                .withVaultState(false, nextVaultVer)
                .withEnabled(false)
                .withConfigVersion(nextCfgVer);
        boolean localCfgOk = saveLocalConfig(context, stamped, true);

        boolean remoteOk = false;
        if (XposedServiceHolder.available()) {
            boolean vaOk = XposedServiceHolder.writeRemotePreferences(
                    WxPayConstants.PREFS_GROUP_VAULT_A, toVaultAMap(emptyRecord));
            boolean vbOk = XposedServiceHolder.writeRemotePreferences(
                    WxPayConstants.PREFS_GROUP_VAULT_B, toVaultBMap(emptyRecord));
            boolean cfgOk = XposedServiceHolder.writeRemotePreferences(
                    WxPayConstants.PREFS_GROUP_CONFIG, toConfigMap(stamped));
            if (vaOk && vbOk) {
                setFlag(context, META_VAULT_DIRTY, false);
            }
            if (vaOk && vbOk && cfgOk) {
                saveLocalConfig(context, stamped, false);
                remoteOk = true;
            }
        }
        return new SyncResult(localVaultOk && localCfgOk, remoteOk);
    }

    /** 微信进程仅读取非敏感配置组（绝不触碰密钥分片组）。 */
    public static WxPayConfig fromSharedPreferences(SharedPreferences sp) {
        if (sp == null) return WxPayConfig.defaults();
        WxPayConfig def = WxPayConfig.defaults();
        return new WxPayConfig(
                sp.getBoolean(WxPayConfig.KEY_ENABLED, def.enabled),
                sp.getBoolean(WxPayConfig.KEY_REQUIRE_CONFIRMATION, def.requireConfirmation),
                sp.getBoolean(WxPayConfig.KEY_STRICT_WHITELIST, def.strictWhitelist),
                sp.getBoolean(WxPayConfig.KEY_VAULT_CONFIGURED, def.vaultConfigured),
                sp.getLong(WxPayConfig.KEY_CONFIG_VERSION, def.configVersion),
                sp.getLong(WxPayConfig.KEY_VAULT_VERSION, def.vaultVersion)
        );
    }

    public static WxPayConfig fromConfigMap(Map<String, Object> map) {
        if (map == null || map.isEmpty()) return WxPayConfig.defaults();
        WxPayConfig def = WxPayConfig.defaults();
        return new WxPayConfig(
                readBool(map, WxPayConfig.KEY_ENABLED, def.enabled),
                readBool(map, WxPayConfig.KEY_REQUIRE_CONFIRMATION, def.requireConfirmation),
                readBool(map, WxPayConfig.KEY_STRICT_WHITELIST, def.strictWhitelist),
                readBool(map, WxPayConfig.KEY_VAULT_CONFIGURED, def.vaultConfigured),
                readLong(map, WxPayConfig.KEY_CONFIG_VERSION, def.configVersion),
                readLong(map, WxPayConfig.KEY_VAULT_VERSION, def.vaultVersion)
        );
    }

    public static HashMap<String, Object> toConfigMap(WxPayConfig c) {
        WxPayConfig safe = c == null ? WxPayConfig.defaults() : c;
        HashMap<String, Object> m = new HashMap<>();
        m.put(WxPayConfig.KEY_ENABLED, safe.enabled);
        m.put(WxPayConfig.KEY_REQUIRE_CONFIRMATION, safe.requireConfirmation);
        m.put(WxPayConfig.KEY_STRICT_WHITELIST, safe.strictWhitelist);
        m.put(WxPayConfig.KEY_VAULT_CONFIGURED, safe.vaultConfigured);
        m.put(WxPayConfig.KEY_CONFIG_VERSION, safe.configVersion);
        m.put(WxPayConfig.KEY_VAULT_VERSION, safe.vaultVersion);
        return m;
    }

    static HashMap<String, Object> toVaultAMap(SplitKeyVault.SplitRecord r) {
        HashMap<String, Object> m = new HashMap<>();
        m.put(WxPayConfig.VAULT_KEY_SHARE_A, r.shareAB64);
        m.put(WxPayConfig.VAULT_KEY_VERSION, r.vaultVersion);
        return m;
    }

    static HashMap<String, Object> toVaultBMap(SplitKeyVault.SplitRecord r) {
        HashMap<String, Object> m = new HashMap<>();
        m.put(WxPayConfig.VAULT_KEY_SHARE_B, r.shareBB64);
        m.put(WxPayConfig.VAULT_KEY_PAYLOAD, r.payloadB64);
        m.put(WxPayConfig.VAULT_KEY_VERSION, r.vaultVersion);
        return m;
    }

    private static boolean pushLocalVaultToRemote(Context context, WxPayConfig cfg) {
        SplitKeyVault.SplitRecord record = cfg.vaultConfigured
                ? loadLocalVault(context, cfg.vaultVersion)
                : new SplitKeyVault.SplitRecord("", "", "", cfg.vaultVersion);
        boolean va = XposedServiceHolder.writeRemotePreferences(
                WxPayConstants.PREFS_GROUP_VAULT_A, toVaultAMap(record));
        boolean vb = XposedServiceHolder.writeRemotePreferences(
                WxPayConstants.PREFS_GROUP_VAULT_B, toVaultBMap(record));
        return va && vb;
    }

    private static WxPayConfig loadLocalConfig(Context context) {
        try {
            SharedPreferences sp = context.getSharedPreferences(
                    WxPayConstants.PREFS_GROUP_CONFIG, Context.MODE_PRIVATE);
            return fromSharedPreferences(sp);
        } catch (Throwable ignored) {
            return WxPayConfig.defaults();
        }
    }

    private static boolean saveLocalConfig(Context context, WxPayConfig c, boolean cfgDirty) {
        try {
            SharedPreferences sp = context.getSharedPreferences(
                    WxPayConstants.PREFS_GROUP_CONFIG, Context.MODE_PRIVATE);
            sp.edit()
                    .putBoolean(WxPayConfig.KEY_ENABLED, c.enabled)
                    .putBoolean(WxPayConfig.KEY_REQUIRE_CONFIRMATION, c.requireConfirmation)
                    .putBoolean(WxPayConfig.KEY_STRICT_WHITELIST, c.strictWhitelist)
                    .putBoolean(WxPayConfig.KEY_VAULT_CONFIGURED, c.vaultConfigured)
                    .putLong(WxPayConfig.KEY_CONFIG_VERSION, c.configVersion)
                    .putLong(WxPayConfig.KEY_VAULT_VERSION, c.vaultVersion)
                    .putBoolean(META_CFG_DIRTY, cfgDirty)
                    .apply();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean saveLocalVault(Context context, SplitKeyVault.SplitRecord r) {
        try {
            context.getSharedPreferences(WxPayConstants.PREFS_GROUP_VAULT_A, Context.MODE_PRIVATE)
                    .edit()
                    .putString(WxPayConfig.VAULT_KEY_SHARE_A, r.shareAB64)
                    .putLong(WxPayConfig.VAULT_KEY_VERSION, r.vaultVersion)
                    .apply();
            context.getSharedPreferences(WxPayConstants.PREFS_GROUP_VAULT_B, Context.MODE_PRIVATE)
                    .edit()
                    .putString(WxPayConfig.VAULT_KEY_SHARE_B, r.shareBB64)
                    .putString(WxPayConfig.VAULT_KEY_PAYLOAD, r.payloadB64)
                    .putLong(WxPayConfig.VAULT_KEY_VERSION, r.vaultVersion)
                    .apply();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean clearLocalVault(Context context, long newVaultVersion) {
        try {
            context.getSharedPreferences(WxPayConstants.PREFS_GROUP_VAULT_A, Context.MODE_PRIVATE)
                    .edit()
                    .putString(WxPayConfig.VAULT_KEY_SHARE_A, "")
                    .putLong(WxPayConfig.VAULT_KEY_VERSION, newVaultVersion)
                    .apply();
            context.getSharedPreferences(WxPayConstants.PREFS_GROUP_VAULT_B, Context.MODE_PRIVATE)
                    .edit()
                    .putString(WxPayConfig.VAULT_KEY_SHARE_B, "")
                    .putString(WxPayConfig.VAULT_KEY_PAYLOAD, "")
                    .putLong(WxPayConfig.VAULT_KEY_VERSION, newVaultVersion)
                    .apply();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static SplitKeyVault.SplitRecord loadLocalVault(Context context, long expectedVersion) {
        try {
            SharedPreferences spA = context.getSharedPreferences(
                    WxPayConstants.PREFS_GROUP_VAULT_A, Context.MODE_PRIVATE);
            SharedPreferences spB = context.getSharedPreferences(
                    WxPayConstants.PREFS_GROUP_VAULT_B, Context.MODE_PRIVATE);
            String sa = spA.getString(WxPayConfig.VAULT_KEY_SHARE_A, "");
            long va = spA.getLong(WxPayConfig.VAULT_KEY_VERSION, expectedVersion);
            String sb = spB.getString(WxPayConfig.VAULT_KEY_SHARE_B, "");
            String pl = spB.getString(WxPayConfig.VAULT_KEY_PAYLOAD, "");
            long vb = spB.getLong(WxPayConfig.VAULT_KEY_VERSION, expectedVersion);
            if (va != vb) {
                return new SplitKeyVault.SplitRecord("", "", "", expectedVersion);
            }
            return new SplitKeyVault.SplitRecord(sa, sb, pl, va);
        } catch (Throwable ignored) {
            return new SplitKeyVault.SplitRecord("", "", "", expectedVersion);
        }
    }

    private static boolean isFlagSet(Context context, String key) {
        try {
            return context.getSharedPreferences(WxPayConstants.PREFS_GROUP_CONFIG, Context.MODE_PRIVATE)
                    .getBoolean(key, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void setFlag(Context context, String key, boolean val) {
        try {
            context.getSharedPreferences(WxPayConstants.PREFS_GROUP_CONFIG, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(key, val)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    private static boolean readBool(Map<String, Object> m, String key, boolean fallback) {
        Object v = m.get(key);
        return v instanceof Boolean ? (Boolean) v : fallback;
    }

    private static long readLong(Map<String, Object> m, String key, long fallback) {
        Object v = m.get(key);
        return v instanceof Number ? ((Number) v).longValue() : fallback;
    }
}
