# Keep UsageSyncWorker public constructor invoked reflectively by WorkManager.
-keep class me.azraftaohid.usagehook.sync.UsageSyncWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Keep kotlinx.serialization @Serializable models, companions, and generated $$serializer classes
# scoped strictly to me.azraftaohid.usagehook.** so R8 preserves serialized JSON fields and codecs.
-keepattributes *Annotation*, InnerClasses
-keep @kotlinx.serialization.Serializable class me.azraftaohid.usagehook.** {
    *;
}
-keepclassmembers class me.azraftaohid.usagehook.** {
    *** Companion;
}
-keepclasseswithmembers class me.azraftaohid.usagehook.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class me.azraftaohid.usagehook.**$$serializer {
    *;
}
