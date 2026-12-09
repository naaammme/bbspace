-keep class com.naaammme.bbspace.infra.hermes.HermesDanmakuBridge {
    native <methods>;
}
-keepclassmembers class * implements com.naaammme.bbspace.infra.hermes.HermesDrawingCacheFiller {
    android.graphics.Bitmap rasterize(java.lang.String, float, int, float, int);
}
