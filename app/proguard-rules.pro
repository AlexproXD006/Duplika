# Se reduce el tamaño (sobre todo Compose), pero estas librerías se conservan enteras: usan recursos y reflexión.
-dontobfuscate
-keep class dev.duplika.** { *; }
-keep class com.reandroid.** { *; }
-keep class jadx.** { *; }
-keep class com.android.apksig.** { *; }
-keep class com.google.gson.** { *; }
-dontwarn **
