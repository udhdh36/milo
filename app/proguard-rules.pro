-keep class com.nexusai.app.core.NativePhysicsEngine { *; }
-keepclassmembers class com.nexusai.app.core.NativePhysicsEngine {
    native <methods>;
}
-keep class com.nexusai.app.runtime.MiloTailscaleBridge { *; }
-keepclassmembers class com.nexusai.app.runtime.MiloTailscaleBridge {
    native <methods>;
}
-keep class com.nexusai.app.runtime.** { *; }
-keep class com.jcraft.jsch.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn org.ietf.jgss.**
-dontwarn javax.security.auth.kerberos.**
-dontwarn com.sun.jna.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.newsclub.net.unix.**
-dontwarn org.slf4j.**
