# Releases keep quiet: nothing about servers or titles ends up in the system log.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}
# Each library brings its own rules. Native subtitle and audio code looks its classes up by name.
-keep class io.github.peerless2012.ass.** { *; }
-keep class androidx.media3.decoder.ffmpeg.** { *; }
# The ASS library reaches these private fields by name.
-keepclassmembers class androidx.media3.extractor.mkv.MatroskaExtractor { <fields>; }
