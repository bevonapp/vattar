# Keep kotlinx.serialization serializers & Vattar core models
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.AnnotationsKt
-keep,includedescriptorclasses class app.bevon.vattar.core.**$$serializer { *; }
-keep,includedescriptorclasses class app.bevon.vattar.data.**$$serializer { *; }
-keepclassmembers class app.bevon.vattar.core.** {
    *** Companion;
}
-keepclassmembers class app.bevon.vattar.data.** {
    *** Companion;
}
-keepclasseswithmembers class app.bevon.vattar.core.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class app.bevon.vattar.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Ktor OkHttp & coroutines
-dontwarn io.ktor.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.slf4j.**
-keep class io.ktor.** { *; }
-keep class app.bevon.vattar.ui.VattarViewModel { *; }
-keep class app.bevon.vattar.core.billing.EnergyPricingMode { *; }
