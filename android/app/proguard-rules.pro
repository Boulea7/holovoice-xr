# HoloVoice XR ProGuard / R8 rules for PICO Spatial Compose 6.3.4 & Kotlin Serialization

-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# Preserve PICO Spatial SDK entry points and reflection bridges
-keep class com.pico.spatial.** { *; }
-dontwarn com.pico.spatial.**

# Preserve HoloVoice XR Spatial Application & Activity entry points
-keep class dev.holovoice.xr.platform.** { *; }
-keep class dev.holovoice.xr.HoloVoiceSpatialAppKt { *; }

# Preserve kotlinx.serialization models
-keep,includedescriptorclasses class dev.holovoice.xr.model.**$$serializer { *; }
-keepclassmembers class dev.holovoice.xr.model.** {
    *** Companion;
}
-keepclasseswithmembers class dev.holovoice.xr.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
