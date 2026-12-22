package gg.hydralauncher.mobile.core.saves

import android.content.Context

/** The functions of `rust/src/jni_bridge.rs`, which finds them by these names. Failures are [RuntimeException]s. */
internal object SaveEngine {
    init {
        System.loadLibrary("hydra_saves")
    }

    /** Comes first, once per process: both folders have to exist. */
    @JvmStatic
    external fun open(context: Context, data: String, cache: String)

    /** Takes a [SyncRequest] and gives a [SyncReply], both as JSON. Blocks until the sync is over. */
    @JvmStatic
    external fun sync(request: String): String
}
