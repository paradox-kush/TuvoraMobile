package com.nuvio.app.core.db

import android.os.Looper

internal actual fun isMainThread(): Boolean = Looper.getMainLooper().isCurrentThread
