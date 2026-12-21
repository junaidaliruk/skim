# Keep line numbers and source file info for readable crash reports
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Keep runtime annotations and generics used by Kotlin Coroutines, Room, and Firebase SDKs
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Keep Android service entry points referenced from AndroidManifest.xml
-keep public class com.example.MainActivity { *; }
-keep public class com.example.accessibility.SkimAccessibilityService { *; }
-keep public class com.example.agent.AgentWorkService { *; }
-keep public class com.example.overlay.PipOverlayService { *; }
-keep public class com.example.quick.SkimTileService { *; }
-keep public class com.example.voice.VoiceListenService { *; }

# Keep model profile classes & serializers
-keep class com.example.ai.AiModelProfile { *; }
-keep class com.example.ai.AiProviderKind { *; }
-keep class com.example.ai.AiProfileSerializer { *; }

# Keep Room generated database & entities
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-dontwarn androidx.room.paging.**

# Keep DataStore Preferences
-keepclassmembers class * extends androidx.datastore.preferences.protobuf.GeneratedMessageLite {
    <fields>;
}

# Keep Firebase AI Logic, App Check, and reCAPTCHA reflection entry points
-keep class com.google.firebase.ai.** { *; }
-keep class com.google.firebase.appcheck.** { *; }
-keep class com.google.android.recaptcha.** { *; }
-keep class kotlin.Metadata { *; }

# Keep Kotlin Coroutines & Serialization metadata
-dontwarn kotlinx.coroutines.**
-dontwarn io.ktor.**
-dontwarn org.slf4j.**
-dontwarn com.google.errorprone.annotations.**
