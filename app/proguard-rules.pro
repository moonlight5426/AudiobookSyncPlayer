# sherpa-onnx resolves Kotlin configuration/result fields and native entry points by name.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Keep Room's model and generated database entry points. Other generated code can shrink.
-keep @androidx.room.Entity class com.listensync.audiobook.data.db.** { *; }
-keep class com.listensync.audiobook.data.db.LibraryDatabase_Impl { <init>(); }

# Media3 ships consumer rules for its optional renderers. Preserve session-facing entry points.
-keep class com.listensync.audiobook.player.AudiobookPlaybackService { public <init>(); }
-keep class androidx.media3.session.MediaButtonReceiver { public <init>(); }

# Public parsing and selector entry points used by the built-in and custom comment sources.
-keepclassmembers class org.jsoup.Jsoup { public static *; }
-keepclassmembers class org.jsoup.nodes.Element { public *** select*(...); }
