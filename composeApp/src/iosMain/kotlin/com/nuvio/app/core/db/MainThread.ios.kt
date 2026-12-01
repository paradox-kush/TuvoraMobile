package com.nuvio.app.core.db

import platform.CoreFoundation.CFRunLoopGetCurrent
import platform.CoreFoundation.CFRunLoopGetMain

// The same probe kotlinx.coroutines uses for its own main-thread check on Apple targets (also compiled into tvosCore).
internal actual fun isMainThread(): Boolean = CFRunLoopGetCurrent() == CFRunLoopGetMain()
