package com.speedtester.app

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** From Android 17 an app may only contact the router, or anything else on the Wi-Fi, once allowed. */
internal object LocalNetworkAccess {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
    private const val FIRST_SDK = 37

    fun exists(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= FIRST_SDK

    fun allowed(context: Context): Boolean =
        !exists() || context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    const val BLOCKED = "Android blocks local network access for SpeedTester, so the router could not be asked. " +
        "Allow it in Settings, Permissions."
}
