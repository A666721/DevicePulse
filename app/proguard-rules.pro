# Device Pulse keeps the optional Shizuku enhancement and AIDL UserService boundary intact
# under R8 full mode. Shizuku loads the UserService class and AIDL/Binder stubs by name.
-keepattributes SourceFile,LineNumberTable,Annotation,Signature,InnerClasses,EnclosingMethod

# Shizuku API / provider (Maven group dev.rikka.shizuku, runtime packages below)
-keep class dev.rikka.shizuku.** { *; }
-keep interface dev.rikka.shizuku.** { *; }
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-keep class rikka.sui.** { *; }
-dontwarn dev.rikka.shizuku.**
-dontwarn rikka.shizuku.**
-dontwarn moe.shizuku.**
-dontwarn rikka.sui.**

# AIDL generated interface, Stub, Proxy and nested Binder classes
-keep class com.devpulse.monitor.IPrivilegedReader { *; }
-keep class com.devpulse.monitor.IPrivilegedReader$* { *; }
-keep interface com.devpulse.monitor.IPrivilegedReader { *; }

# Shizuku UserService implementation instantiated reflectively in its own process
-keep class com.devpulse.monitor.PrivilegedReaderService { *; }
-keep class com.devpulse.monitor.data.PrivilegedProbe { *; }