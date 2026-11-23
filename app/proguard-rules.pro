# Native JNI bridge (native/walkengine/walk_jni.c exports Java_com_davidlang_walkformat_Engine_*).
# Keep the class name, singleton initializer (System.loadLibrary), and every native method name/signature.
-keep class com.davidlang.walkformat.Engine {
    public static ** INSTANCE;
    native <methods>;
}

# Keep source file names and line numbers so Play Console deobfuscates stack traces cleanly.
-keepattributes SourceFile,LineNumberTable
