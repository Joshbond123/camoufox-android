# GeckoView
-keep class org.mozilla.geckoview.** { *; }
-dontwarn org.mozilla.geckoview.**

# WireGuard / Proton tunnel library
-keep class com.wireguard.** { *; }
-keep class com.proton.gopenpgp.wgAndroid.** { *; }
-dontwarn com.wireguard.**

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# Kotlin
-dontwarn kotlin.**

# GeckoView DebugConfig (engine startup YAML) parses prefs with SnakeYAML;
# the class name must survive R8 renaming (Mozilla bug 2089508).
-keepnames class org.yaml.snakeyaml.**
-dontwarn org.yaml.snakeyaml.**

# BouncyCastle: Ed25519 fallback + OpenPGP verification of the Proton SRP
# modulus. The provider and packet classes are instantiated reflectively.
-keep class org.bouncycastle.jce.provider.BouncyCastleProvider { *; }
-keep class org.bouncycastle.openpgp.** { *; }
-keep class org.bouncycastle.bcpg.** { *; }
-dontwarn org.bouncycastle.**
-keepattributes Signature, InnerClasses, EnclosingMethod, RuntimeVisibleAnnotations

# bcrypt (SRP password hashing)
-keep class org.mindrot.jbcrypt.BCrypt { *; }

# JNI entry points used by the WireGuard Go library.
-keepclasseswithmembernames class * {
    native <methods>;
}

# Embedded Tor service (guardianproject/tor-android classes-only jar).
# The service is instantiated by name from the manifest; keep the control
# classes it talks to over the local binder.
-keep class org.torproject.jni.** { *; }
-keep class net.freehaven.tor.control.** { *; }
-dontwarn org.torproject.**
-dontwarn net.freehaven.**

# Cloudflare WARP anonymous enrolment (okhttp + org.json, all platform/kept).
-keep class com.camoufox.browser.vpn.warp.** { *; }
