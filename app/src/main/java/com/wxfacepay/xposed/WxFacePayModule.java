package com.wxfacepay.xposed;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.TextView;

import com.wxfacepay.BuildConfig;
import com.wxfacepay.app.ConfigStore;
import com.wxfacepay.core.SplitKeyVault;
import com.wxfacepay.core.WeChatPayGuard;
import com.wxfacepay.core.WxPayConfig;
import com.wxfacepay.core.WxPayConstants;

import java.io.FileInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * WxFacePay 独立模块入口（libxposed API 102，exceptionMode=protective）。
 *
 * 安全重构核心保障：
 * 1. 作用域严格仅限 com.tencent.mm（绝不注入 SystemUI、不触碰星流、不写微信私有目录）；
 * 2. 微信进程平时 0 密文常驻内存：仅监听非敏感配置组 wxfacepay_prefs，
 *    仅在通过 BiometricPrompt 验证成功回调瞬间临时读取分片 A/B 并解密，使用完立即清零；
 * 3. 强制调用 WeChatPayGuard.canTriggerOnActivity() 校验微信支付页白名单与敏感改密页黑名单；
 * 4. 默认开启防误付确认（setConfirmationRequired(true)），可选切免确认极速，兼容 Siderealocean；
 * 5. 未启用或未录密时保持 0 Hook；全路径防御性异常捕获，失败/取消/超时立刻恢复手输键盘。
 */
public final class WxFacePayModule extends XposedModule {

    private static final String TAG = BuildConfig.DEBUG ? "WxFacePayMod" : "System";

    private final AtomicBoolean hooked = new AtomicBoolean(false);
    private final WeChatPayGuard guard = new WeChatPayGuard();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Executor mainExecutor = mainHandler::post;

    private volatile SharedPreferences configPrefs;
    private volatile WxPayConfig cachedConfig = WxPayConfig.defaults();

    public WxFacePayModule() {
        super();
    }

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        try {
            debugLog(Log.INFO, "WxFacePay loaded api=" + getApiVersion());
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onPackageLoaded(XposedModuleInterface.PackageLoadedParam param) {
        try {
            if (param == null) return;
            if (!WxPayConstants.WECHAT_PACKAGE.equals(param.getPackageName())) {
                return;
            }
            String proc = readProcessName();
            if (proc != null && (proc.endsWith(":push")
                    || proc.endsWith(":sandbox")
                    || proc.endsWith(":exdevice")
                    || proc.endsWith(":nospace")
                    || proc.contains("isolated"))) {
                return;
            }

            SharedPreferences sp = getRemotePreferences(WxPayConstants.PREFS_GROUP_CONFIG);
            if (sp == null) {
                return;
            }
            configPrefs = sp;
            cachedConfig = ConfigStore.fromSharedPreferences(sp);

            final ClassLoader cl = param.getDefaultClassLoader();
            sp.registerOnSharedPreferenceChangeListener((prefs, key) -> {
                try {
                    WxPayConfig updated = ConfigStore.fromSharedPreferences(prefs);
                    cachedConfig = updated;
                    if (updated.isReadyToHook()) {
                        installKeyboardHookIfNeeded(cl);
                    }
                } catch (Throwable ignored) {
                }
            });

            if (!cachedConfig.isReadyToHook()) {
                debugLog(Log.INFO, "WxFacePay inactive -> 0 hooks armed");
                return;
            }

            installKeyboardHookIfNeeded(cl);
        } catch (Throwable t) {
            debugLog(Log.ERROR, "onPackageLoaded err: " + t.getMessage());
        }
    }

    @Override
    public boolean onHotReloading(XposedModuleInterface.HotReloadingParam param) {
        try {
            guard.clearAll();
        } catch (Throwable ignored) {
        }
        return true;
    }

    private void debugLog(int priority, String msg) {
        if (BuildConfig.DEBUG) {
            try {
                log(priority, TAG, msg);
            } catch (Throwable ignored) {
            }
        }
    }

    private void installKeyboardHookIfNeeded(ClassLoader cl) {
        if (cl == null) return;
        if (!hooked.compareAndSet(false, true)) {
            return;
        }
        try {
            Class<?> kbCls = cl.loadClass(WxPayConstants.TENPAY_KEYBOARD_CLASS);
            Method setInput = kbCls.getDeclaredMethod("setInputEditText", EditText.class);
            setInput.setAccessible(true);

            hook(setInput).intercept(chain -> {
                Object ret = chain.proceed();
                try {
                    Object kbObj = chain.getThisObject();
                    Object editObj = chain.getArg(0);
                    if (kbObj instanceof View && editObj instanceof EditText) {
                        onKeyboardBound((View) kbObj, (EditText) editObj);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "setInputEditText hook err: " + t.getMessage());
                }
                return ret;
            });
            debugLog(Log.INFO, "Hooked Tenpay MyKeyboardWindow.setInputEditText");
        } catch (Throwable t) {
            hooked.set(false);
            debugLog(Log.WARN, "Hook Tenpay skipped: " + t.getMessage());
        }
    }

    private void onKeyboardBound(final View keyboard, final EditText editText) {
        WxPayConfig cfg = readFreshConfig();
        if (!cfg.isReadyToHook()) {
            return;
        }
        if (!isTenpayPasswordEditText(editText)) {
            return;
        }

        if (keyboard.isAttachedToWindow()) {
            mainHandler.post(() -> tryTriggerFacePay(keyboard, editText));
        } else {
            keyboard.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                    v.removeOnAttachStateChangeListener(this);
                    mainHandler.post(() -> tryTriggerFacePay(keyboard, editText));
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                    v.removeOnAttachStateChangeListener(this);
                }
            });
        }
    }

    private void tryTriggerFacePay(final View keyboard, final EditText editText) {
        try {
            WxPayConfig cfg = readFreshConfig();
            if (!cfg.isReadyToHook()) {
                return;
            }
            if (!keyboard.isAttachedToWindow()) return;

            Activity activity = resolveHostActivity(keyboard, editText);
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
                return;
            }

            // 强制支付页白名单（含微信 8.x Kinda 收银台容器）与高危改密/绑卡页双重上下文校验！
            String actName = activity.getClass().getName();
            String pageContext = extractPageContext(activity);
            if (!WeChatPayGuard.canTriggerOnActivity(actName, pageContext, cfg.strictWhitelist)) {
                Log.d(TAG, "Blocked non-whitelisted activity: " + actName);
                return;
            }

            if (!hasAllTenpayDigitKeys(keyboard)) {
                return;
            }

            if (getSecureInputLength(editText) != 0) {
                return;
            }

            final int windowToken = System.identityHashCode(keyboard);
            if (!guard.tryAcquireWindowToken(windowToken, SystemClock.uptimeMillis())) {
                return;
            }
            keyboard.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {}

                @Override
                public void onViewDetachedFromWindow(View v) {
                    v.removeOnAttachStateChangeListener(this);
                    guard.releaseWindowToken(windowToken);
                }
            });

            launchFaceBiometricPrompt(activity, keyboard, editText, cfg);
        } catch (Throwable t) {
            Log.w(TAG, "tryTriggerFacePay err: " + t.getMessage());
        }
    }

    @SuppressLint("MissingPermission") // 运行在 com.tencent.mm 进程，复用宿主 USE_BIOMETRIC；模块本身严格 0 权限
    private void launchFaceBiometricPrompt(final Activity activity,
                                           final View keyboard,
                                           final EditText editText,
                                           final WxPayConfig cfg) {
        final CancellationSignal cancelSignal = new CancellationSignal();
        final AtomicBoolean finished = new AtomicBoolean(false);

        final int originalVisibility = keyboard.getVisibility();
        keyboard.setVisibility(View.INVISIBLE);

        final Runnable restoreKeyboard = () -> {
            try {
                if (keyboard.isAttachedToWindow()) {
                    keyboard.setVisibility(originalVisibility == View.GONE ? View.VISIBLE : originalVisibility);
                }
            } catch (Throwable ignored) {
            }
        };

        final Runnable timeoutGuard = () -> {
            if (finished.compareAndSet(false, true)) {
                try {
                    cancelSignal.cancel();
                } catch (Throwable ignored) {
                }
                restoreKeyboard.run();
            }
        };

        final View.OnAttachStateChangeListener detachGuard = new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {}

            @Override
            public void onViewDetachedFromWindow(View v) {
                v.removeOnAttachStateChangeListener(this);
                mainHandler.removeCallbacks(timeoutGuard);
                if (finished.compareAndSet(false, true)) {
                    try {
                        cancelSignal.cancel();
                    } catch (Throwable ignored) {
                    }
                }
            }
        };
        keyboard.addOnAttachStateChangeListener(detachGuard);
        mainHandler.postDelayed(timeoutGuard, cfg.promptTimeoutMs());

        try {
            BiometricPrompt.Builder builder = new BiometricPrompt.Builder(activity)
                    .setTitle(WxPayConstants.PROMPT_TITLE)
                    .setConfirmationRequired(cfg.requireConfirmation)
                    .setNegativeButton(WxPayConstants.PROMPT_NEGATIVE_TEXT, mainExecutor,
                            (dialog, which) -> {
                                mainHandler.removeCallbacks(timeoutGuard);
                                keyboard.removeOnAttachStateChangeListener(detachGuard);
                                if (finished.compareAndSet(false, true)) {
                                    restoreKeyboard.run();
                                }
                            });

            if (cfg.requireConfirmation) {
                builder.setSubtitle(WxPayConstants.PROMPT_SUBTITLE_CONFIRM);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK);
            }

            BiometricPrompt prompt = builder.build();
            prompt.authenticate(cancelSignal, mainExecutor, new BiometricPrompt.AuthenticationCallback() {
                @Override
                public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                    mainHandler.removeCallbacks(timeoutGuard);
                    keyboard.removeOnAttachStateChangeListener(detachGuard);
                    if (!finished.compareAndSet(false, true)) return;
                    decryptOnDemandAndFill(activity, keyboard, editText, restoreKeyboard);
                }

                @Override
                public void onAuthenticationError(int errorCode, CharSequence errString) {
                    mainHandler.removeCallbacks(timeoutGuard);
                    keyboard.removeOnAttachStateChangeListener(detachGuard);
                    if (!finished.compareAndSet(false, true)) return;
                    restoreKeyboard.run();
                }

                @Override
                public void onAuthenticationFailed() {
                    // 等待系统提示重试或用户点“使用密码”/超时回退
                }
            });
        } catch (Throwable t) {
            mainHandler.removeCallbacks(timeoutGuard);
            keyboard.removeOnAttachStateChangeListener(detachGuard);
            if (finished.compareAndSet(false, true)) {
                restoreKeyboard.run();
            }
        }
    }

    /**
     * 仅在生物识别验证成功回调的瞬间，按需临时读取分片 A/B 解密为 char[6]，
     * 定位按键后立刻 Arrays.fill 清零，绝不在进程内存中常驻密文或密钥。
     */
    private void decryptOnDemandAndFill(final Activity activity,
                                        final View keyboard,
                                        final EditText editText,
                                        final Runnable restoreKeyboard) {
        char[] pin = null;
        try {
            WxPayConfig freshCfg = readFreshConfig();
            if (!freshCfg.isReadyToHook()) {
                restoreKeyboard.run();
                return;
            }
            if (activity.isFinishing() || activity.isDestroyed()
                    || !keyboard.isAttachedToWindow()
                    || getSecureInputLength(editText) != 0) {
                restoreKeyboard.run();
                return;
            }
            // 二次强检支付页白名单与上下文黑名单
            if (!WeChatPayGuard.canTriggerOnActivity(
                    activity.getClass().getName(), extractPageContext(activity), freshCfg.strictWhitelist)) {
                restoreKeyboard.run();
                return;
            }

            SharedPreferences spA = getRemotePreferences(WxPayConstants.PREFS_GROUP_VAULT_A);
            SharedPreferences spB = getRemotePreferences(WxPayConstants.PREFS_GROUP_VAULT_B);
            if (spA == null || spB == null) {
                restoreKeyboard.run();
                return;
            }
            String shareA = spA.getString(WxPayConfig.VAULT_KEY_SHARE_A, "");
            long verA = spA.getLong(WxPayConfig.VAULT_KEY_VERSION, 0L);
            String shareB = spB.getString(WxPayConfig.VAULT_KEY_SHARE_B, "");
            String payload = spB.getString(WxPayConfig.VAULT_KEY_PAYLOAD, "");
            long verB = spB.getLong(WxPayConfig.VAULT_KEY_VERSION, 0L);

            if (verA != freshCfg.vaultVersion || verB != freshCfg.vaultVersion) {
                restoreKeyboard.run();
                return;
            }

            pin = SplitKeyVault.decrypt(shareA, verA, shareB, payload, verB);
            if (pin == null || pin.length != SplitKeyVault.PIN_LENGTH) {
                restoreKeyboard.run();
                return;
            }

            final View[] keyViews = new View[SplitKeyVault.PIN_LENGTH];
            for (int i = 0; i < SplitKeyVault.PIN_LENGTH; i++) {
                View kv = findDigitKeyView(keyboard, pin[i]);
                if (kv == null) {
                    restoreKeyboard.run();
                    return;
                }
                keyViews[i] = kv;
            }

            // 立刻清零明文密码后再异步执行拟人化点击
            SplitKeyVault.wipe(pin);
            pin = null;

            final int[] delays = WeChatPayGuard.generateHumanKeyDelays(SplitKeyVault.PIN_LENGTH);
            dispatchNextKeyStep(activity, keyboard, keyViews, delays, 0, restoreKeyboard);
        } catch (Throwable t) {
            Log.w(TAG, "decryptOnDemandAndFill err: " + t.getMessage());
            restoreKeyboard.run();
        } finally {
            SplitKeyVault.wipe(pin);
        }
    }

    private void dispatchNextKeyStep(final Activity activity,
                                     final View keyboard,
                                     final View[] keyViews,
                                     final int[] delays,
                                     final int index,
                                     final Runnable restoreKeyboard) {
        if (index >= keyViews.length) {
            for (int i = 0; i < keyViews.length; i++) {
                keyViews[i] = null;
            }
            mainHandler.postDelayed(restoreKeyboard, 900L);
            return;
        }
        mainHandler.postDelayed(() -> {
            if (activity.isFinishing() || activity.isDestroyed() || !keyboard.isAttachedToWindow()) {
                for (int i = 0; i < keyViews.length; i++) {
                    keyViews[i] = null;
                }
                return;
            }
            try {
                View key = keyViews[index];
                keyViews[index] = null;
                if (key != null) {
                    key.performClick();
                }
                dispatchNextKeyStep(activity, keyboard, keyViews, delays, index + 1, restoreKeyboard);
            } catch (Throwable ignored) {
                for (int i = 0; i < keyViews.length; i++) {
                    keyViews[i] = null;
                }
                restoreKeyboard.run();
            }
        }, delays[index]);
    }

    // ───────────────────── 微信 8.0.79 Tenpay 精确反射辅助 ─────────────────────

    private static boolean isTenpayPasswordEditText(EditText editText) {
        if (editText == null) return false;
        if (!isInstanceOfClassName(editText.getClass(), WxPayConstants.TENPAY_SECURE_EDIT_CLASS)) {
            return false;
        }
        try {
            Method getEditState = editText.getClass().getMethod("getEditState");
            Object state = getEditState.invoke(editText);
            return state instanceof Enum && "PASSWORD".equals(((Enum<?>) state).name());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isInstanceOfClassName(Class<?> cls, String targetName) {
        Class<?> cur = cls;
        int guard = 0;
        while (cur != null && guard++ < 8) {
            if (targetName.equals(cur.getName())) return true;
            cur = cur.getSuperclass();
        }
        return false;
    }

    private static Activity resolveHostActivity(View keyboard, EditText editText) {
        Activity act = findActivity(keyboard != null ? keyboard.getContext() : null);
        if (act != null) return act;
        act = findActivity(editText != null ? editText.getContext() : null);
        if (act != null) return act;
        // 兜底：反射微信 8.0.79 MyKeyboardWindow 私有字段 mUIContext
        if (keyboard != null) {
            try {
                Field f = keyboard.getClass().getDeclaredField("mUIContext");
                f.setAccessible(true);
                Object ctxObj = f.get(keyboard);
                if (ctxObj instanceof Context) {
                    return findActivity((Context) ctxObj);
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /**
     * 提取宿主 Activity（尤其是微信 Kinda UIPageFragmentActivity）的轻量页面上下文，
     * 供 WeChatPayGuard 拦截容器内的修改/设置/重置密码、绑卡与实名页面。
     */
    private static String extractPageContext(Activity activity) {
        if (activity == null) return "";
        StringBuilder sb = new StringBuilder(160);
        try {
            // 1. Kinda UIPageFragmentActivity.topShowFragment()
            try {
                Method topFragM = activity.getClass().getMethod("topShowFragment");
                Object frag = topFragM.invoke(activity);
                if (frag != null) {
                    sb.append(frag.getClass().getName()).append(' ');
                    try {
                        Method getArgs = frag.getClass().getMethod("getArguments");
                        Object args = getArgs.invoke(frag);
                        if (args instanceof Bundle) {
                            appendBundleShortStrings((Bundle) args, sb);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }

            // 2. Intent extras 中常见页面名标识
            Intent intent = activity.getIntent();
            if (intent != null && intent.getExtras() != null) {
                appendBundleShortStrings(intent.getExtras(), sb);
            }

            // 3. 轻量采样窗口前 80 个节点中的短标题文案（不读密码框本身）
            Window win = activity.getWindow();
            View decor = win != null ? win.getDecorView() : null;
            if (decor != null) {
                collectShortTitleTexts(decor, sb, new int[]{0});
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    private static void appendBundleShortStrings(Bundle bundle, StringBuilder sb) {
        try {
            int count = 0;
            for (String key : bundle.keySet()) {
                if (++count > 16 || sb.length() > 512) break;
                Object val = bundle.get(key);
                if (val instanceof String) {
                    String s = (String) val;
                    if (!s.isEmpty() && s.length() <= 64) {
                        sb.append(key).append('=').append(s).append(' ');
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void collectShortTitleTexts(View view, StringBuilder sb, int[] visited) {
        if (view == null || visited[0] >= 80 || sb.length() > 640) return;
        visited[0]++;
        if (view.getVisibility() != View.VISIBLE) return;
        if (view instanceof TextView && !(view instanceof EditText)) {
            CharSequence cs = ((TextView) view).getText();
            if (cs != null && cs.length() >= 2 && cs.length() <= 24) {
                sb.append(cs).append(' ');
            }
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            int n = vg.getChildCount();
            for (int i = 0; i < n && visited[0] < 80 && sb.length() <= 640; i++) {
                collectShortTitleTexts(vg.getChildAt(i), sb, visited);
            }
        }
    }

    private static int getSecureInputLength(EditText editText) {
        if (editText == null) return -1;
        try {
            Method getLen = editText.getClass().getMethod("getInputLength");
            Object v = getLen.invoke(editText);
            if (v instanceof Integer) {
                return (Integer) v;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static boolean hasAllTenpayDigitKeys(View keyboard) {
        for (char d = '0'; d <= '9'; d++) {
            if (findDigitKeyView(keyboard, d) == null) {
                return false;
            }
        }
        return true;
    }

    private static View findDigitKeyView(View keyboard, char digit) {
        if (keyboard == null || digit < '0' || digit > '9') return null;
        String keyIdName = "tenpay_keyboard_" + digit;

        try {
            Method m = keyboard.getClass().getMethod("getViewWithId", View.class, String.class);
            Object v = m.invoke(keyboard, keyboard, keyIdName);
            if (v instanceof View) return (View) v;
        } catch (Throwable ignored) {
        }
        try {
            Field f = keyboard.getClass().getDeclaredField("mKey" + digit);
            f.setAccessible(true);
            Object v = f.get(keyboard);
            if (v instanceof View) return (View) v;
        } catch (Throwable ignored) {
        }
        try {
            Method getId = keyboard.getClass().getMethod("getId", String.class);
            Object idObj = getId.invoke(keyboard, keyIdName);
            if (idObj instanceof Integer && (Integer) idObj != 0) {
                return keyboard.findViewById((Integer) idObj);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Activity findActivity(Context ctx) {
        Context cur = ctx;
        int guardDepth = 0;
        while (cur instanceof ContextWrapper && guardDepth++ < 8) {
            if (cur instanceof Activity) return (Activity) cur;
            cur = ((ContextWrapper) cur).getBaseContext();
        }
        return cur instanceof Activity ? (Activity) cur : null;
    }

    private static String readProcessName() {
        try (FileInputStream in = new FileInputStream("/proc/self/cmdline")) {
            byte[] buf = new byte[128];
            int n = in.read(buf);
            if (n <= 0) return null;
            int end = 0;
            while (end < n && buf[end] != 0) end++;
            return new String(buf, 0, end, StandardCharsets.UTF_8).trim();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private WxPayConfig readFreshConfig() {
        SharedPreferences sp = configPrefs;
        if (sp != null) {
            try {
                WxPayConfig fresh = ConfigStore.fromSharedPreferences(sp);
                cachedConfig = fresh;
                return fresh;
            } catch (Throwable ignored) {
            }
        }
        return cachedConfig;
    }
}
