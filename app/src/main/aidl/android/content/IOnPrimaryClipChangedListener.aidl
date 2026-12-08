/*
 * Android's own interface (hidden from apps), declared here so ClipBridge can
 * listen for clipboard changes when it runs as adb's shell. The framework's
 * copy is the one used at run time; this one only lets it compile.
 */
package android.content;

oneway interface IOnPrimaryClipChangedListener {
    void dispatchPrimaryClipChanged();
}
