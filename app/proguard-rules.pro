# Preserve JNI native methods and callback interfaces used by llama.cpp bridge
-keepclasseswithmembernames class * {
    native <methods>;
}
-keep interface com.nexusai.server.ai.TokenStreamCallback {
    public boolean onToken(java.lang.String);
}
-keep class com.nexusai.server.ai.LlamaNativeBridge { *; }
