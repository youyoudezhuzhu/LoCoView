-keepattributes *Annotation*, InnerClasses, Signature, Exceptions
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keep,includedescriptorclasses class com.jzh.locoview.**$$serializer { *; }
-keepclassmembers class com.jzh.locoview.** {
    *** Companion;
}
-keepclasseswithmembers class com.jzh.locoview.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-dontoptimize
