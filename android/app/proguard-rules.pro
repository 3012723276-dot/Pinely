# Release (R8) keep rules. Formal builds are assembleRelease with
# minify + shrinkResources; everything below is code R8 cannot see
# being reached reflectively or from native code. Keep this targeted:
# app UI/business classes still get shrunk and obfuscated.

# --- UniFFI generated Kotlin bindings ---------------------------------
# The generated bindings (dev.yuxinqiao.kumone.core) talk to Rust
# through JNA: library interfaces are materialised by JNA proxies,
# records/enums/callbacks are constructed and read reflectively, and
# field names must match the native layout. Renaming or shrinking any
# of it breaks FFI at runtime, not at compile time, so keep it whole.
-keep class dev.yuxinqiao.kumone.core.** { *; }
-keep interface dev.yuxinqiao.kumone.core.** { *; }

# --- JNA ---------------------------------------------------------------
# UniFFI's stable Kotlin backend uses JNA on Android. JNA loads
# libjnidispatch.so and binds Structure fields, Callback interfaces
# and Library methods by name/reflection.
-dontwarn java.awt.**
-dontwarn com.sun.jna.**
-keep class com.sun.jna.** { *; }
-keep interface com.sun.jna.** { *; }
-keep class * extends com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-keepclassmembers class * extends com.sun.jna.Structure {
    public <fields>;
}
-keepclassmembers class * implements com.sun.jna.Callback {
    public *;
}

# --- QuickJS plugin runtime --------------------------------------------
# quickjs-kt binds its prebuilt .so through JNI; native method names
# and the classes the native side looks up must survive R8.
-keep class com.dokar.quickjs.** { *; }
-keep interface com.dokar.quickjs.** { *; }
-dontwarn com.dokar.quickjs.**

# --- Generic JNI / reflection safety -----------------------------------
-keepclasseswithmembernames class * {
    native <methods>;
}
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepattributes Signature
-keepattributes *Annotation*
-keepattributes EnclosingMethod
-keepattributes InnerClasses
