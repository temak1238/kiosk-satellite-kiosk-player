# Kiosk Satellite creates this class by name.
-keep public class io.github.temak1238.ksvideo.VideoPlugin { public <init>(); public *; }
# Media3 and its dependencies move into this package, so they cannot meet the copies inside Kiosk Satellite.
-repackageclasses io.github.temak1238.ksvideo.shaded
-keepattributes SourceFile,LineNumberTable,RuntimeVisibleAnnotations
# The YouTube page calls these by name.
-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }
# Annotations that only exist at build time.
-dontwarn org.checkerframework.**
-dontwarn javax.annotation.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn com.google.j2objc.annotations.**
-dontwarn kotlin.**
-dontwarn java.lang.SafeVarargs
-dontwarn javax.lang.model.element.Modifier
-dontwarn sun.misc.Unsafe
# Only used to decode still images, which this plugin never does through Media3.
-dontwarn androidx.exifinterface.media.ExifInterface
