# The provider is named in the manifest; R8 keeps manifest classes by itself.

# ClipBridge is started by the computer with app_process, not from the manifest:
# keep its entry point, and the clipboard listener it hands to Android.
-keep class org.kiteos.phone.companion.ClipBridge { public static void main(java.lang.String[]); }
-keep class android.content.IOnPrimaryClipChangedListener { *; }
-keep class android.content.IOnPrimaryClipChangedListener$* { *; }

# ScreenBridge too (managed sleep): its entry point, and the display listener
# whose methods Android calls.
-keep class org.kiteos.phone.companion.ScreenBridge { public static void main(java.lang.String[]); }
-keep class org.kiteos.phone.companion.ScreenBridge$* { *; }
