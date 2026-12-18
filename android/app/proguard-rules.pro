# ProGuard / R8 rules for Muse Multi
-keep class com.museai.container.** { *; }

# Keep AndroidX WebKit multi-profile interfaces & boundary classes
-keep class androidx.webkit.** { *; }
-dontwarn androidx.webkit.**

# Keep WebView JS/ChromeClient callbacks and @JavascriptInterface bridge invoked by framework
-keepattributes JavascriptInterface,RuntimeVisibleAnnotations
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class * extends android.webkit.WebChromeClient {
    public *;
}
-keepclassmembers class * extends android.webkit.WebViewClient {
    public *;
}

# SSH tunnel (mwiede JSch) memakai reflection internal; jangan di-shrink.
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**
