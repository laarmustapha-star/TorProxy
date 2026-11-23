# Keep all JNI-bound classes
-keep class com.example.proxyclient.engine.NativeProxyEngine { *; }
-keep interface com.example.proxyclient.engine.EngineCallback { *; }
-keep class com.example.proxyclient.engine.EngineConfig { *; }
-keep class com.example.proxyclient.engine.EngineStats { *; }
-keep class com.example.proxyclient.service.ProxyVpnService { *; }

# Prevent obfuscation of JNI method names
-keepclasseswithmembernames class * {
    native <methods>;
}

# Keep Room entities and DAOs
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }

# Release shrinker safety for annotation-only references from Tink / Security Crypto.
-dontwarn javax.annotation.**
