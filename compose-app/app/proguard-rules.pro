# kotlinx.serialization: keep generated serializers for @Serializable classes.
-keepclassmembers class **$$serializer { *; }
-keepclasseswithmembers class * { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class org.opensource.turnback.**$$serializer { *; }
