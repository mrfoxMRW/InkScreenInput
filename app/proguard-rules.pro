# 保留 ZXing 相关类，避免 release 混淆后扫码失效
-keep class com.journeyapps.** { *; }
-keep class com.google.zxing.** { *; }
-dontwarn com.google.zxing.**
