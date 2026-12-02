package com.nuvio.app.core.db

import platform.Foundation.NSThread

// Foundation's own main-thread check; iosMain is also compiled into tvosCore, so Apple TV gets the same actual.
internal actual fun isMainThread(): Boolean = NSThread.isMainThread
