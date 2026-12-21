# R8 rules for the Wear OS companion. Everything the Manifest or the system instantiates by name
# is kept; the rest (Compose, Play Services Wearable, Tiles) ships its own consumer rules.

# Activities, services, receivers named in AndroidManifest.xml
-keep class dev.zanderp.opencfmoto.wear.WearMainActivity { *; }
-keep class dev.zanderp.opencfmoto.wear.FindBikeActivity { *; }
-keep class dev.zanderp.opencfmoto.wear.TripMapActivity { *; }
-keep class dev.zanderp.opencfmoto.wear.CrashActivity { *; }
-keep class dev.zanderp.opencfmoto.wear.WearUpdateActivity { *; }
-keep class dev.zanderp.opencfmoto.wear.InstallResultReceiver { *; }
-keep class dev.zanderp.opencfmoto.wear.HeartRateService { *; }

# Data Layer listener, tile and complication services (bound by the system / Google Play services)
-keep class * extends com.google.android.gms.wearable.WearableListenerService { *; }
-keep class * extends androidx.wear.tiles.TileService { *; }
-keep class * extends androidx.wear.protolayout.ProtoLayoutService { *; }
-keep class * extends androidx.wear.watchface.complications.datasource.ComplicationDataSourceService { *; }
-keep class * extends android.app.Service
-keep class * extends android.content.BroadcastReceiver
-keep class * extends android.app.Activity

# Keep everything else in our own package named as-is (small module; makes stack traces readable
# and protects anything reached by name, e.g. FindBikeActivity::class.java.name in the tile).
-keepnames class dev.zanderp.opencfmoto.wear.**

# Data Layer messages are plain strings/JSON (org.json is part of Android): nothing to keep there.
-keepattributes SourceFile,LineNumberTable
-keepattributes *Annotation*
