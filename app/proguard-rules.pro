# ProGuard rules for WeChatGroupSender
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keep,includedescriptorclasses class com.wequn.sender.data.model.**$$serializer { *; }
-keepclassmembers class com.wequn.sender.data.model.** {
    *** Companion;
}
-keepclasseswithmembers class com.wequn.sender.data.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
