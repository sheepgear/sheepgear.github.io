# SHEEPGEAR Android R8 / ProGuard Hardening Rules
-optimizationpasses 5
-allowaccessmodification
-repackageclasses 'sg.o'

# 保留 Activity 入口与 WebView JS 原生桥接方法（严禁重命名 @JavascriptInterface 方法）
-keep public class io.github.sheepgear.MainActivity {
    public <init>();
}
-keepclassmembers class io.github.sheepgear.MainActivity$SheepNativeBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface,*Annotation*

# 移除 Release 包中的调试日志输出
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
