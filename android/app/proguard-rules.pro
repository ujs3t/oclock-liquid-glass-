-keepclassmembers class com.oclock.liquidglass.NativeGlass {
    native <methods>;
}
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
-keep class org.tensorflow.lite.** { *; }
-dontwarn org.tensorflow.lite.**
