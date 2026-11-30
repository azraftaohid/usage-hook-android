# Keep UsageSyncWorker public constructor invoked reflectively by WorkManager.
# Note: kotlinx.serialization 1.13.0 bundles its own R8 consumer rules
# (kotlinx-serialization-r8.pro & kotlinx-serialization-common.pro) for
# @Serializable classes, Companion/INSTANCE, serializer(...), and $$serializer.
-keep class me.azraftaohid.usagehook.sync.UsageSyncWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
