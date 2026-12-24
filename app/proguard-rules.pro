# llama.cpp JNI — native methods + the token-stream callback invoked from C++.
# (The LiteRT-LM keep rule was dropped along with the unused litertlm dependency.)
-keepclasseswithmembernames class com.coding.assistant.ai.LlamaEngine {
    native <methods>;
}
-keepclassmembers class com.coding.assistant.ai.LlamaEngine$TokenSink {
    public void onToken(byte[]);
    public void onReply(byte[], boolean);
    public void onLimit();
}

-keepclasseswithmembernames class com.coding.assistant.media.MediaEngine {
    native <methods>;
}
-keep interface com.coding.assistant.media.MediaEngine$Sink { *; }
-keepclassmembers class * implements com.coding.assistant.media.MediaEngine$Sink {
    public void on*(...);
}

-dontobfuscate
-keepattributes SourceFile,LineNumberTable
-keep class org.eclipse.jgit.** { *; }

# Kotlin serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.coding.assistant.**$$serializer { *; }
-keepclassmembers class com.coding.assistant.** {
    *** Companion;
}
-keepclasseswithmembers class com.coding.assistant.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Shizuku
-keep class rikka.shizuku.** { *; }
-keep class com.coding.assistant.permissions.GrantService { *; }

# OkHttp
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**

# JGit references JDK/desktop APIs that simply do not exist on Android (JMX monitoring,
# GSS/Kerberos auth, ProcessHandle). None of it is reachable from the clone/commit paths
# this app uses; without these rules R8 aborts the release build outright.
-dontwarn java.lang.ProcessHandle
-dontwarn java.lang.management.**
-dontwarn javax.management.**
-dontwarn org.ietf.jgss.**
-dontwarn org.eclipse.jgit.util.Monitoring
-dontwarn org.slf4j.**

# Tink (via androidx.security-crypto) is annotated with ErrorProne annotations that are
# compile-time only and never packaged.
-dontwarn com.google.errorprone.annotations.**
