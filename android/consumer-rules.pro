# Consumer R8/ProGuard rules for zmedia_player.
#
# These rules are merged into EVERY app that depends on this package, so each
# one must be something R8 cannot work out by itself AND that only this package
# can know. They must never say "keep everything" (a blanket keep, or
# -keepnames class * { *; }, switches obfuscation off for the whole app), and
# they must not set app-wide options (-optimizations, -allowaccessmodification,
# -dontpreverify, -printmapping, -assumenosideeffects ...): those belong to the
# app. See docs/QUICK_START.md "Android release builds" for the full audit.
#
# What is deliberately NOT here, and why:
#  - The four BroadcastReceivers (NotificationActionReceiver,
#    NotificationDismissReceiver, NotificationCustomActionReceiver,
#    PipActionReceiver) are declared in this module's AndroidManifest.xml.
#    AAPT2 turns every manifest component into a keep rule on its own
#    (`-keep class ...Receiver { <init>(); }` in the app's aapt_rules.txt).
#  - The PlayerView layout (res/layout/zmedia_player_view.xml) is inflated by
#    class name; AAPT2 generates the keep rule for layout classes too.
#  - Media3 loads optional extension renderers/extractors and the DASH/HLS
#    factories by reflection. media3-exoplayer, -extractor and -ui ship rules
#    for exactly those (this module also builds HlsMediaSource/DashMediaSource
#    directly, so they are plain references).
#  - Cast: play-services-cast-framework ships its own rules, and the
#    ExpandedControllerActivity named in CastOptionsProvider is a Cast SDK
#    component declared in the Cast AAR's manifest.
#  - OkHttp, Kotlin coroutines, androidx.security-crypto/Tink and the Flutter
#    embedding ship their own rules. The method channel dispatches on strings
#    (`when (call.method)`), not on class or method names. There is no JNI.

# Cast framework loads the OptionsProvider with Class.forName(<string>) and a
# no-arg constructor. The string is the value of the app's manifest
#   <meta-data android:name="com.google.android.gms.cast.framework.OPTIONS_PROVIDER_CLASS_NAME"
#              android:value="com.zionmedianetwork.zmedia_player.CastOptionsProvider"/>
# (android/MANIFEST_REQUIREMENTS.md). AAPT2 does not turn meta-data values into
# keep rules, and the Cast AAR's own rule only keeps the public methods of
# OptionsProvider implementations, not their constructor.
-keep class com.zionmedianetwork.zmedia_player.CastOptionsProvider {
    <init>();
}

# Readable stack traces: the plugin forwards stackTraceToString() to Dart
# (onNativeError) and the host reports crashes with the app's mapping file.
-keepattributes SourceFile,LineNumberTable
