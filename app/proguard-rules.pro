# LSPosed / libxposed API 102 入口（最小保留）
-keep class com.wxfacepay.xposed.WxFacePayModule {
    public <init>();
    public void onModuleLoaded(io.github.libxposed.api.XposedModuleInterface$ModuleLoadedParam);
    public void onPackageLoaded(io.github.libxposed.api.XposedModuleInterface$PackageLoadedParam);
    public boolean onHotReloading(io.github.libxposed.api.XposedModuleInterface$HotReloadingParam);
}

# libxposed service 接口
-keep class io.github.libxposed.service.** { *; }
-dontwarn io.github.libxposed.service.**
-dontwarn io.github.libxposed.api.**

# Android Manifest 组件最小保留
-keep class com.wxfacepay.app.MainActivity {
    public <init>();
}
-keep class com.wxfacepay.app.XposedProvider {
    public <init>();
}

# 精简调试元信息与全量扁平化混淆
-renamesourcefileattribute ""
-allowaccessmodification
-repackageclasses 'a'

# Release 包彻底静默 android.util.Log 输出
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
    public static boolean isLoggable(...);
}
