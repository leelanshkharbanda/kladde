# Kladde release rules.

# SQLCipher native bridge
-keep class net.zetetic.database.** { *; }
-keep class net.zetetic.database.sqlcipher.** { *; }

# Tink Streaming AEAD & Hybrid encryption (protobuf + reflection-free registry keep)
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-keepclassmembers class * extends com.google.crypto.tink.shaded.protobuf.GeneratedMessageLite {
    <fields>;
}

# BouncyCastle & PGPainless (OpenPGP backup profile)
-dontwarn org.bouncycastle.**
-dontwarn org.pgpainless.**
-dontwarn org.slf4j.impl.StaticLoggerBinder
-dontwarn java.awt.**
-dontwarn javax.naming.**
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.openpgp.** { *; }
-keep class org.pgpainless.** { *; }

# Room / SQLite FTS4
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Fts4 class * { *; }

# Vosk 0.3.75 has no consumer keep rules for JNA's runtime bindings.
-keep class com.sun.jna.* { *; }
-keepclassmembers class * extends com.sun.jna.* { public *; }
