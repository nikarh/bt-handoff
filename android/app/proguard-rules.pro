# The root helper is started by name, outside the app, by
# `CLASSPATH=<apk> app_process /system/bin dev.nikarh.bthandoff.root.Helper <state file>` (bt/RootControl.kt):
# R8 sees no caller, so its class name and its static main must stay.
-keep class dev.nikarh.bthandoff.root.Helper {
    public static void main(java.lang.String[]);
}
