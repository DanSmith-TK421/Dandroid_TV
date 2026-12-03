# Dandroid TV Launcher R8 / ProGuard rules
-keep class com.dandroid.tv.ui.MainActivity { *; }
-keep class com.dandroid.tv.ui.LunaFallbackActivity { *; }
-keep class com.dandroid.tv.ui.CameraViewerActivity { *; }
-keep class com.dandroid.tv.camera.CameraPipService { *; }
-keep class com.dandroid.tv.camera.BabyWatchService { *; }
-keep class com.dandroid.tv.camera.DoorbellWatchService { *; }
-keep class com.dandroid.tv.ui.WallpaperOverlayView {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
}
-keep class com.dandroid.tv.ui.SettingsOverlayView {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
}
-keep class com.dandroid.tv.ui.QuickSidebarView {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
}
-keep class com.dandroid.tv.ui.SmartHomeOverlayView {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
}
