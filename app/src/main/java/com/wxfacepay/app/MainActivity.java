package com.wxfacepay.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import com.wxfacepay.BuildConfig;
import com.wxfacepay.R;
import com.wxfacepay.core.SplitKeyVault;
import com.wxfacepay.core.WxPayConfig;

import java.util.Arrays;
import java.util.List;

import io.github.libxposed.service.IXposedScopeCallback;

/**
 * WxFacePay v1.0.0 独立微信纯面部支付设置页。
 * 零第三方 UI 依赖、待机 0% GPU、严格 0 权限无联网、仅作用域 com.tencent.mm。
 */
public final class MainActivity extends Activity {

    private static final int BG_PAGE = 0xFFF3F8F6;
    private static final int BG_CARD = 0xFFFFFFFF;
    private static final int BORDER_CARD = 0xFFDCE7E3;
    private static final int TEXT_PRIMARY = 0xFF0F172A;
    private static final int TEXT_SECONDARY = 0xFF475569;
    private static final int TEXT_MUTED = 0xFF64748B;
    private static final int PRIMARY = 0xFF047857;
    private static final int OK = 0xFF15803D;
    private static final int OK_SOFT = 0xFFDCFCE7;
    private static final int WARN = 0xFFD97706;
    private static final int WARN_SOFT = 0xFFFEF3C7;
    private static final int DANGER = 0xFFDC2626;
    private static final int DANGER_SOFT = 0xFFFEE2E2;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable serviceListener = () -> ui.post(this::refreshAll);

    private WxPayConfig currentConfig = WxPayConfig.defaults();
    private boolean bindingUi = false;

    private TextView statusBadge;
    private TextView statusDetail;
    private TextView syncDetail;
    private TextView requestScopeBtn;

    private TextView vaultBadge;
    private TextView vaultDetail;
    private Switch enabledSwitch;
    private TextView setPinBtn;
    private TextView clearPinBtn;

    private Switch confirmSwitch;
    private Switch strictWhitelistSwitch;
    private Switch hideLauncherIconSwitch;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        currentConfig = ConfigStore.loadForApp(this);
        setContentView(buildContentView());
        configureWindow();
        bindConfigToUi();
        refreshStatus();
        XposedServiceHolder.addListener(serviceListener);
        ui.postDelayed(this::refreshAll, 600L);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshAll();
    }

    @Override
    protected void onDestroy() {
        XposedServiceHolder.removeListener(serviceListener);
        super.onDestroy();
    }

    private void configureWindow() {
        Window w = getWindow();
        if (w == null) return;
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setStatusBarColor(BG_PAGE);
        w.setNavigationBarColor(BG_PAGE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            View decor = w.getDecorView();
            if (decor != null) {
                decor.post(() -> {
                    try {
                        WindowInsetsController ctrl = w.getInsetsController();
                        if (ctrl != null) {
                            int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                            ctrl.setSystemBarsAppearance(mask, mask);
                        }
                    } catch (Throwable ignored) {
                    }
                });
            }
        }
    }

    private View buildContentView() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG_PAGE);
        scroll.setFillViewport(true);
        scroll.setFitsSystemWindows(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(20), dp(16), dp(28));
        scroll.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 顶栏
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(4), dp(4), dp(4), dp(14));

        ImageView brandIcon = new ImageView(this);
        brandIcon.setImageResource(R.drawable.ic_brand);
        brandIcon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        brandIcon.setContentDescription("WxFacePay");
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(48), dp(48));
        iconLp.rightMargin = dp(12);
        header.addView(brandIcon, iconLp);

        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText("WxFacePay");
        title.setTextColor(TEXT_PRIMARY);
        title.setTextSize(22f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleBox.addView(title);

        TextView sub = new TextView(this);
        sub.setText("独立微信面容支付 · 分片随机密钥 · 仅微信作用域 · 0 权限无联网");
        sub.setTextColor(TEXT_MUTED);
        sub.setTextSize(12f);
        sub.setPadding(0, dp(3), 0, 0);
        titleBox.addView(sub);

        header.addView(titleBox, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(header);

        root.addView(buildStatusCard());
        addSpacer(root, 12);

        root.addView(buildVaultCard());
        addSpacer(root, 12);

        root.addView(buildSecurityCard());
        addSpacer(root, 12);

        root.addView(buildNoticeCard());
        addSpacer(root, 14);

        TextView footer = new TextView(this);
        footer.setText("WxFacePay v" + BuildConfig.VERSION_NAME
                + " · API 102 (protective) · 仅作用域 com.tencent.mm · 0 权限无联网");
        footer.setTextColor(TEXT_MUTED);
        footer.setTextSize(11.5f);
        footer.setGravity(Gravity.CENTER);
        root.addView(footer);

        return scroll;
    }

    private View buildStatusCard() {
        LinearLayout card = makeCard();

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = makeSectionTitle("模块运行状态");
        topRow.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        statusBadge = new TextView(this);
        statusBadge.setTextSize(12f);
        statusBadge.setTypeface(Typeface.DEFAULT_BOLD);
        statusBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        topRow.addView(statusBadge);
        card.addView(topRow);

        statusDetail = new TextView(this);
        statusDetail.setTextColor(TEXT_SECONDARY);
        statusDetail.setTextSize(13f);
        statusDetail.setPadding(0, dp(8), 0, 0);
        card.addView(statusDetail);

        syncDetail = new TextView(this);
        syncDetail.setTextColor(TEXT_MUTED);
        syncDetail.setTextSize(12f);
        syncDetail.setPadding(0, dp(4), 0, 0);
        card.addView(syncDetail);

        requestScopeBtn = makeActionPill("申请 com.tencent.mm（微信）作用域", PRIMARY, Color.WHITE);
        requestScopeBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams lpBtn = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpBtn.topMargin = dp(10);
        requestScopeBtn.setOnClickListener(v -> triggerRequestWeChatScope());
        card.addView(requestScopeBtn, lpBtn);

        return card;
    }

    private View buildVaultCard() {
        LinearLayout card = makeCard();

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = makeSectionTitle("分片随机密钥与支付凭据");
        topRow.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        vaultBadge = new TextView(this);
        vaultBadge.setTextSize(11.5f);
        vaultBadge.setTypeface(Typeface.DEFAULT_BOLD);
        vaultBadge.setPadding(dp(9), dp(3), dp(9), dp(3));
        topRow.addView(vaultBadge);
        card.addView(topRow);

        enabledSwitch = new Switch(this);
        card.addView(makeSwitchRow("启用微信纯面部支付",
                "未启用或未录入密码时保持 0 Hook；仅认证成功瞬间按需解密，绝不常驻进程内存",
                enabledSwitch));

        vaultDetail = new TextView(this);
        vaultDetail.setTextColor(TEXT_SECONDARY);
        vaultDetail.setTextSize(12f);
        vaultDetail.setPadding(0, dp(4), 0, dp(10));
        card.addView(vaultDetail);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        setPinBtn = makeActionPill("录入 6 位支付密码", PRIMARY, Color.WHITE);
        setPinBtn.setOnClickListener(v -> showSetPinDialog());

        clearPinBtn = makeActionPill("一键彻底清除", DANGER_SOFT, DANGER);
        clearPinBtn.setOnClickListener(v -> confirmClearPin());

        LinearLayout.LayoutParams lpL = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpL.rightMargin = dp(6);
        LinearLayout.LayoutParams lpR = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpR.leftMargin = dp(6);
        btnRow.addView(setPinBtn, lpL);
        btnRow.addView(clearPinBtn, lpR);
        card.addView(btnRow);

        enabledSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (bindingUi) return;
            if (checked && !currentConfig.vaultConfigured) {
                bindingUi = true;
                enabledSwitch.setChecked(false);
                bindingUi = false;
                showSetPinDialog();
                return;
            }
            updateConfigOnly(currentConfig.withEnabled(checked));
        });

        return card;
    }

    private View buildSecurityCard() {
        LinearLayout card = makeCard();
        card.addView(makeSectionTitle("防误付保护与白名单策略"));

        confirmSwitch = new Switch(this);
        card.addView(makeSwitchRow("开启防误付确认（默认开·强烈推荐）",
                "扫脸通过后需手动点一次系统「确认」才代填密码；关闭后为免确认极速秒付（2D 人脸易误付）",
                confirmSwitch));

        card.addView(makeDivider());
        strictWhitelistSwitch = new Switch(this);
        card.addView(makeSwitchRow("强制微信支付页白名单（默认开·推荐）",
                "仅在已知支付收银台/转账/红包/小程序支付页触发；修改/重置/绑卡/实名页永久硬拦截",
                strictWhitelistSwitch));

        card.addView(makeDivider());
        hideLauncherIconSwitch = new Switch(this);
        card.addView(makeSwitchRow("隐藏桌面图标",
                "隐藏后仍可在 LSPosed 管理器模块列表中点击「WxFacePay」打开本设置页",
                hideLauncherIconSwitch));

        confirmSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (bindingUi) return;
            if (!checked) {
                confirmDisableAntiMispay();
            } else {
                updateConfigOnly(currentConfig.withRequireConfirmation(true));
            }
        });
        strictWhitelistSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (!bindingUi) updateConfigOnly(currentConfig.withStrictWhitelist(checked));
        });
        hideLauncherIconSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (!bindingUi) setLauncherIconHidden(checked);
        });

        return card;
    }

    private View buildNoticeCard() {
        LinearLayout card = makeCard();
        card.addView(makeSectionTitle("安全架构、风控披露与协同说明"));

        TextView notice = new TextView(this);
        notice.setText(
                "1. 独立解耦与零 SystemUI 接触：本模块仅作用域 com.tencent.mm，绝不注入 SystemUI，"
                        + "可与 Siderealocean（纯 SystemUI 动效模块）独立搭配、互不耦合。\n"
                        + "2. 零硬编码密钥与防复活清密：每次录密现场生成全新 256-bit 随机双分片 AES-256-GCM 密钥"
                        + "并物理拆分存储，微信进程平时 0 密文常驻，仅通过验证瞬间瞬时解密并立即清零内存；"
                        + "离线点击清除后重连将主动覆写远端分片，绝不复活旧密文。\n"
                        + "3. 风险与风控披露：本模块在微信进程内 Hook Tenpay 支付键盘并模拟点击输入密码，"
                        + "存在第三方客户端风控与账号安全风险；若关闭防误付确认，弱 2D 人脸极易发生误看屏幕扣款，"
                        + "请审慎评估后仅在本人设备个人自用。\n"
                        + "4. 冲突与前置提醒：启用前请关闭旧 BioPay 的微信作用域防撞车；若手机仅配备 2D 人脸，"
                        + "需另行配合系统侧 2D 人脸放行模块（如 FaceBiometricFix）。");
        notice.setTextColor(0xFF78350F);
        notice.setTextSize(11.5f);
        notice.setLineSpacing(dp(2), 1.08f);
        notice.setPadding(dp(10), dp(10), dp(10), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(WARN_SOFT);
        bg.setCornerRadius(dp(10));
        notice.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        card.addView(notice, lp);

        return card;
    }

    // ───────────────────── 密码录入、清除与防误付确认弹窗 ─────────────────────

    private void showSetPinDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(14), dp(20), dp(6));

        TextView tip = new TextView(this);
        tip.setText("请输入微信 6 位数字支付密码（每次生成全新 256-bit 真随机双分片密钥，本地保存不联网）：");
        tip.setTextColor(TEXT_SECONDARY);
        tip.setTextSize(13f);
        box.addView(tip);

        EditText input1 = makePinEditText("6 位数字支付密码");
        EditText input2 = makePinEditText("再次确认 6 位支付密码");
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp1.topMargin = dp(10);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp2.topMargin = dp(8);
        box.addView(input1, lp1);
        box.addView(input2, lp2);

        TextView errText = new TextView(this);
        errText.setTextColor(DANGER);
        errText.setTextSize(12f);
        errText.setPadding(0, dp(6), 0, 0);
        errText.setVisibility(View.GONE);
        box.addView(errText);

        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(currentConfig.vaultConfigured ? "更换微信支付密码" : "录入微信支付密码")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("分片加密保存", null)
                .create();

        dlg.setOnShowListener(d -> {
            View pos = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
            pos.setOnClickListener(v -> {
                char[] p1 = extractChars(input1);
                char[] p2 = extractChars(input2);
                try {
                    if (!SplitKeyVault.isValidSixDigitPin(p1)) {
                        errText.setText("请输入恰好 6 位纯数字密码");
                        errText.setVisibility(View.VISIBLE);
                        return;
                    }
                    if (!Arrays.equals(p1, p2)) {
                        errText.setText("两次输入的密码不一致，请重新核对");
                        errText.setVisibility(View.VISIBLE);
                        return;
                    }
                    ConfigStore.SyncResult res = ConfigStore.savePinForApp(this, p1, currentConfig);
                    input1.setText("");
                    input2.setText("");
                    currentConfig = ConfigStore.loadForApp(this);
                    bindConfigToUi();
                    updateSyncHint(res, "已生成全新随机双分片加密保存");
                    dlg.dismiss();
                } catch (Throwable t) {
                    errText.setText("加密保存失败：" + t.getMessage());
                    errText.setVisibility(View.VISIBLE);
                } finally {
                    SplitKeyVault.wipe(p1);
                    SplitKeyVault.wipe(p2);
                }
            });
        });
        dlg.show();
    }

    private void confirmClearPin() {
        if (!currentConfig.vaultConfigured) return;
        new AlertDialog.Builder(this)
                .setTitle("一键彻底清除支付密码？")
                .setMessage("清除后将立即关闭微信面容支付，并覆写清空本地与远端两个随机密钥分片组；即使当前离线，重连后也会强制同步清空绝不复活。")
                .setNegativeButton("取消", null)
                .setPositiveButton("立即彻底清除", (d, w) -> {
                    ConfigStore.SyncResult res = ConfigStore.clearPinForApp(this, currentConfig);
                    currentConfig = ConfigStore.loadForApp(this);
                    bindConfigToUi();
                    updateSyncHint(res, "已彻底覆写清空双分片密文");
                })
                .show();
    }

    private void confirmDisableAntiMispay() {
        bindingUi = true;
        confirmSwitch.setChecked(true);
        bindingUi = false;

        new AlertDialog.Builder(this)
                .setTitle("确认关闭防误付确认？")
                .setMessage("关闭后将切换为「免确认极速模式」（setConfirmationRequired=false）：\n\n"
                        + "本机 2D 人脸无 3D 活体防伪，关闭确认后只要看向屏幕通过识别即会自动代填 6 位密码完成付款，"
                        + "存在极高的误看屏幕扣款风险！请仅在完全知悉并自担风险的前提下开启。")
                .setNegativeButton("保持开启防误付", null)
                .setPositiveButton("已知晓风险，切为免确认", (d, w) ->
                        updateConfigOnly(currentConfig.withRequireConfirmation(false)))
                .show();
    }

    private EditText makePinEditText(String hint) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        et.setTransformationMethod(PasswordTransformationMethod.getInstance());
        et.setFilters(new InputFilter[]{new InputFilter.LengthFilter(SplitKeyVault.PIN_LENGTH)});
        et.setTextSize(16f);
        return et;
    }

    private static char[] extractChars(EditText et) {
        int len = et.length();
        char[] out = new char[len];
        if (len > 0 && et.getText() != null) {
            et.getText().getChars(0, len, out, 0);
        }
        return out;
    }

    // ───────────────────── 状态同步与界面绑定 ─────────────────────

    private void refreshAll() {
        currentConfig = ConfigStore.loadForApp(this);
        bindConfigToUi();
        refreshStatus();
    }

    private void refreshStatus() {
        boolean connected = XposedServiceHolder.available();
        boolean wxInScope = connected && XposedServiceHolder.isWeChatInScope();

        if (connected && wxInScope) {
            setBadge(statusBadge, "已激活", OK, OK_SOFT);
            statusDetail.setText("框架：" + XposedServiceHolder.getFrameworkSummary()
                    + "\n作用域：com.tencent.mm 已授权（不触碰 SystemUI）");
            syncDetail.setText("配置同步：libxposed API 102 三组隔离 RemotePreferences 实时生效");
            requestScopeBtn.setVisibility(View.GONE);
        } else if (connected) {
            setBadge(statusBadge, "待勾选微信作用域", WARN, WARN_SOFT);
            statusDetail.setText("框架：" + XposedServiceHolder.getFrameworkSummary()
                    + "\n尚未勾选 com.tencent.mm（微信）作用域");
            syncDetail.setText("请点击下方按钮或在 LSPosed 管理器中仅勾选「微信」");
            requestScopeBtn.setVisibility(View.VISIBLE);
        } else {
            setBadge(statusBadge, "未激活（本地离线模式）", WARN, WARN_SOFT);
            statusDetail.setText("未收到 LSPosed 服务连接；本地录密/清密会在重连后按版本号优先覆盖远端");
            syncDetail.setText("离线清密绝不会在重连后复活");
            requestScopeBtn.setVisibility(View.GONE);
        }
    }

    private void bindConfigToUi() {
        bindingUi = true;
        try {
            boolean hasVault = currentConfig.vaultConfigured && currentConfig.vaultVersion > 0L;
            enabledSwitch.setChecked(currentConfig.enabled && hasVault);
            confirmSwitch.setChecked(currentConfig.requireConfirmation);
            strictWhitelistSwitch.setChecked(currentConfig.strictWhitelist);
            hideLauncherIconSwitch.setChecked(isLauncherIconHidden());

            if (hasVault) {
                setBadge(vaultBadge, "已分片加密 v" + currentConfig.vaultVersion, OK, OK_SOFT);
                vaultDetail.setText("状态：已采用全新 256-bit 随机双分片 AES-256-GCM 加密保存；"
                        + "微信进程平时 0 密文常驻，仅验证通过瞬间瞬时解密并立即清零。");
                setPinBtn.setText("更换支付密码");
                clearPinBtn.setEnabled(true);
                clearPinBtn.setAlpha(1f);
            } else {
                setBadge(vaultBadge, "未录入密码", WARN, WARN_SOFT);
                vaultDetail.setText("状态：未录入。微信进程在未启用或无密码时严格保持 0 Hook 零侵入。");
                setPinBtn.setText("录入 6 位支付密码");
                clearPinBtn.setEnabled(false);
                clearPinBtn.setAlpha(0.45f);
            }
        } finally {
            bindingUi = false;
        }
    }

    private void updateConfigOnly(WxPayConfig next) {
        ConfigStore.SyncResult res = ConfigStore.saveConfigForApp(this, next);
        currentConfig = ConfigStore.loadForApp(this);
        bindConfigToUi();
        updateSyncHint(res, "配置已保存");
    }

    private void updateSyncHint(ConfigStore.SyncResult res, String action) {
        if (res.remoteSynced) {
            syncDetail.setText(action + "，并已实时同步至 LSPosed RemotePreferences");
        } else if (res.localSaved) {
            syncDetail.setText(action + "（离线待同步，LSPosed 连接后优先覆盖远端）");
        }
    }

    private void triggerRequestWeChatScope() {
        try {
            XposedServiceHolder.requestWeChatScope(new IXposedScopeCallback.Stub() {
                @Override
                public void onScopeRequestApproved(List<String> approved) {
                    ui.post(() -> {
                        syncDetail.setText("微信作用域已获批：" + approved);
                        refreshAll();
                    });
                }

                @Override
                public void onScopeRequestFailed(String message) {
                    ui.post(() -> syncDetail.setText("作用域申请未通过：" + message));
                }
            });
        } catch (Throwable t) {
            syncDetail.setText("请在 LSPosed 管理器中手动勾选「微信」作用域");
        }
    }

    private ComponentName launcherAliasComponent() {
        return new ComponentName(this, getPackageName() + ".LauncherAlias");
    }

    private boolean isLauncherIconHidden() {
        try {
            int state = getPackageManager().getComponentEnabledSetting(launcherAliasComponent());
            return state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void setLauncherIconHidden(boolean hidden) {
        try {
            getPackageManager().setComponentEnabledSetting(
                    launcherAliasComponent(),
                    hidden ? PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                            : PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP);
            syncDetail.setText(hidden
                    ? "已隐藏桌面图标（可随时从 LSPosed 模块列表点击打开本页）"
                    : "已恢复桌面图标显示");
        } catch (Throwable t) {
            syncDetail.setText("切换桌面图标失败：" + t.getMessage());
            bindingUi = true;
            hideLauncherIconSwitch.setChecked(isLauncherIconHidden());
            bindingUi = false;
        }
    }

    // ───────────────────── 轻量纯代码 UI 构建器 ─────────────────────

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(BG_CARD);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), BORDER_CARD);
        card.setBackground(bg);
        return card;
    }

    private TextView makeSectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(TEXT_PRIMARY);
        tv.setTextSize(15.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private View makeSwitchRow(String title, String subtitle, Switch sw) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(6));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(TEXT_PRIMARY);
        t.setTextSize(14f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        texts.addView(t);

        TextView s = new TextView(this);
        s.setText(subtitle);
        s.setTextColor(TEXT_MUTED);
        s.setTextSize(12f);
        s.setPadding(0, dp(2), dp(10), 0);
        texts.addView(s);

        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(sw);
        return row;
    }

    private TextView makeActionPill(String text, int bgColor, int textColor) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(11));
        tv.setBackground(bg);
        return tv;
    }

    private void setBadge(TextView tv, String text, int fg, int bg) {
        tv.setText(text);
        tv.setTextColor(fg);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(dp(99));
        tv.setBackground(d);
    }

    private View makeDivider() {
        View v = new View(this);
        v.setBackgroundColor(0xFFE2E8F0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        lp.topMargin = dp(8);
        lp.bottomMargin = dp(4);
        v.setLayoutParams(lp);
        return v;
    }

    private void addSpacer(LinearLayout parent, int heightDp) {
        View v = new View(this);
        parent.addView(v, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp)));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
