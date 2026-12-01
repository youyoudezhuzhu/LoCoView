# kotlinx.serialization：@Serializable 类的序列化器由编译器插件生成，
# R8 全模式下会删除"只在反射/伴生对象里被引用"的成员，必须显式保留。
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

# 规避 R8 优化在部分 ART 上导致的 Web 门户 native 崩溃；仍保留裁剪/压缩。
-dontoptimize
