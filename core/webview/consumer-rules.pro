# Preserve @JavascriptInterface methods and annotation metadata under R8 minification
-keepattributes JavascriptInterface,AnnotationDefault,RuntimeVisibleAnnotations
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class ai.id.vasperalabs.litebox.core.webview.bridge.** { *; }
-keepclassmembers class ai.id.vasperalabs.litebox.core.webview.bridge.** { *; }
