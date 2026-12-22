# Keep Chaquopy Python runtime and JNI bridges intact under R8.
-keep class com.chaquo.python.** { *; }
-dontwarn com.chaquo.python.**

# Keep ANSImuz Android playback service, app, music models, and UI entry points referenced by manifest/tests.
-keep class com.greenbugx.ansimuz.app.AnsimuzApplication { *; }
-keep class com.greenbugx.ansimuz.app.MainActivity { *; }
-keep class com.greenbugx.ansimuz.playback.AnsimuzPlaybackService { *; }
-keep class com.greenbugx.ansimuz.music.** { *; }

# Keep Media3 / ExoPlayer classes accessed by reflection.
-keep class androidx.media3.exoplayer.** { *; }
-keep class androidx.media3.datasource.** { *; }
-keep class androidx.media3.session.** { *; }

# Ignore benign compile-time annotation warnings from transitive dependencies.
-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**
-dontwarn org.slf4j.**
