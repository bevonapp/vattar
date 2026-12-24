# Keep kotlinx.serialization serializers & Vattar core models
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.AnnotationsKt
-keep,includedescriptorclasses class app.bevon.vattar.core.**$$serializer { *; }
-keepclassmembers class app.bevon.vattar.core.** {
    *** Companion;
}
-keepclasseswithmembers class app.bevon.vattar.core.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Ktor CIO & coroutines
-dontwarn io.ktor.**
-dontwarn org.slf4j.**
-keep class io.ktor.** { *; }
