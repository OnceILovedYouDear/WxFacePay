# WxFacePay（独立微信面容支付模块）

> **闭源专有软件（含官方商店原样分发授权） / Proprietary Closed-Source Software**
> 本仓库源码仅作公开阅读与安全审计之用，**非开源许可**。未经版权方事先书面授权，禁止第三方自行编译、重签名、修改或二改分发；已授权经版权方提交发布的官方模块商店原样托管并分发版权方签名的官方 Release APK。详见 [LICENSE](LICENSE) 与 [NOTICE.md](NOTICE.md)。

`WxFacePay`（包名 `com.wxfacepay`，当前版本 **`v1.0.1`**）是一款完全独立的纯 Java 17 + libxposed API 102（`exceptionMode=protective`）微信面部验证支付辅助模块，与 SystemUI 动画模块（如 `Siderealocean`）彻底解耦。

---

## 核心安全重构特性

1. **严格仅作用域微信（`com.tencent.mm`），绝不进入 SystemUI**：
   - `scope.list` 仅包含 `com.tencent.mm`，绝不注入 `com.android.systemui`、绝不触碰任何动效宿主或星流框架；
   - 未启用或未录入密码时保持 **0 Hook** 零侵入，不向微信私有目录写入任何文件，不 Hook 微信主界面菜单。
2. **零硬编码密钥/种子的随机双分片加密库（`SplitKeyVault`）**：
   - 源码中**不存在任何写死加密种子、写死盐值或固定密钥**；
   - 每次录密/改密均由 `SecureRandom` 现场生成全新 256-bit 随机双分片（`shareA XOR shareB`）与 96-bit 随机 IV，通过 `AES/GCM/NoPadding`（128-bit Tag + 版本绑定 AAD）加密，并物理拆分存入两个独立 `RemotePreferences` 分组（`wxfacepay_vault_a` / `wxfacepay_vault_b`）；
   - **微信进程 0 密文常驻内存**：仅监听非敏感配置组 `wxfacepay_prefs`，只有当支付页通过 `BiometricPrompt` 认证成功回调的那一瞬间才临时读取双分片瞬时解密、定位按钮引用并立即 `Arrays.fill` 清零全部 `char[]`/`byte[]`；
   - **防离线清密复活**：采用单调 `configVersion` / `vaultVersion` 与本地脏标记，离线一键清密后重连 LSPosed 会强制覆写清空远端分片，绝不复活旧密文。
3. **强制微信支付页白名单 + 敏感操作页永久黑名单（`WeChatPayGuard`）**：
   - 在触发 `BiometricPrompt` 前及认证成功填入前**两次强制调用** `WeChatPayGuard.canTriggerOnActivity()`；
   - 默认强开精准微信支付收银台/转账/红包/小程序支付/零钱提现/零钱通白名单（含微信 8.x Kinda 跨平台收银台容器 `UIPageFragmentActivity` + 页面上下文双重校核）；
   - 修改/设置/重置/忘记密码、绑卡/解绑、实名核验、安全设置页在**任何模式下永久硬拦截**；
   - 结合 `TenpaySecureEditText.EditState.PASSWORD`、`getInputLength() == 0`、单窗防重入令牌与 1.2 秒冷却节流，杜绝误触发与重复弹窗。
4. **防误付确认模式（默认开启）**：
   - 默认 `setConfirmationRequired(true)`：扫脸通过后需用户核对金额并点击系统「确认」按钮才以 `55~110ms` 拟人化间隔代填密码；
   - 若追求极速体验，可在设置页经二次风险确认弹窗手动切为免确认极速模式；两种模式均可与独立 SystemUI 动效模块（`Siderealocean v1.1.0`）无缝协作。
5. **严格 0 权限与最小暴露面**：
   - **0 条 Manifest 权限**（绝不申请 `INTERNET` 或任何敏感权限，进程永不联网）；
   - `exceptionMode=protective` + 全量异常捕获；Release 包 R8 扁平化混淆、置空 `SourceFile`、`android.util.Log = 0`、`XposedModule.log = 0`；支持一键隐藏桌面图标。

---

## 风险披露（使用前必读）

- **微信客户端风控与资金风险**：本模块在 `com.tencent.mm` 进程内 Hook Tenpay 支付键盘（`MyKeyboardWindow.setInputEditText`）并在生物识别通过后模拟点击 6 位数字密码按键。此类客户端注入与自动输入行为存在触发微信安全风控的潜在风险，请仅在本人设备个人自用并自行承担相关风险。
- **2D 人脸防误付风险**：若设备仅支持普通 2D RGB 人脸识别（无 3D 活体深度检测），请务必保持「防误付确认模式」开启；关闭该选项切换为免确认极速模式后，可能因误看屏幕或照片攻击触发自动扣款。
- **兼容性与前置说明**：请停用其他同类微信生物识别支付模块（如 `BioPay`）的微信作用域以防冲突；仅支持 2D 人脸的机型需另行在系统框架启用 2D 人脸放行模块（如 `FaceBiometricFix`）。如遇支付弹窗异常，随时点击「使用密码」或取消即可恢复原手输键盘。

---

## 安装与使用

1. 下载官方正式签名 APK：`WxFacePay-v1.0.1-release.apk`，核对 SHA-256 与签名证书指纹。
2. 在 LSPosed 管理器（API 102 / LSPosed 2.x）中启用 **WxFacePay**，仅勾选 **`微信 (com.tencent.mm)`** 作用域（切勿与旧 `BioPay` 同时勾选微信）。
3. 打开 **WxFacePay** 设置页录入 6 位支付密码，按需保持或调整「防误付确认」与「严格白名单」开关，重启一次微信生效。
4. 如需搭配顶部灵动岛人脸动画，可独立安装并启用 [Siderealocean](https://github.com/OnceILovedYouDear/Siderealocean)（仅勾选 `com.android.systemui` 作用域）。

---

## 官方签名证书信息

- **Subject**：`CN=WxFacePay, O=WxFacePay, C=CN`
- **Algorithm**：4096-bit RSA (`SHA384withRSA`, APK Signature Scheme v2+v3)
- **Certificate SHA-256**：`CB:52:E7:DA:E5:48:1F:C5:61:15:2B:E4:BB:EF:8E:AA:05:13:18:A4:04:FE:6C:B9:E3:5C:F0:53:86:A0:22:C7`
