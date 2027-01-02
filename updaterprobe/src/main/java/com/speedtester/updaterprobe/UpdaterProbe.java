package com.speedtester.updaterprobe;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Bundle;
import android.util.Log;

/** Test-only separate APK: no updater classes, native library or network access. */
public final class UpdaterProbe extends Instrumentation {
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    private void check(boolean ok, String reason) { if (!ok) throw new AssertionError(reason); }
    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            Context target = getTargetContext();
            check("com.speedtester.app".equals(target.getPackageName()), "target package");
            check(!target.getApplicationInfo().sourceDir.equals(getContext().getApplicationInfo().sourceDir), "separate APKs");
            check((target.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0, "actual minified release");
            ClassLoader loader = target.getClassLoader();
            try {
                Class.forName("dev.n2k02.updater.NativeMetadataScanner", false, loader);
                throw new AssertionError("obsolete native metadata scanner present");
            } catch (ClassNotFoundException expected) { /* managed-only updater */ }
            result.putString("stream", "\nMANUAL_UPDATER_ASSERTIONS_PASSED\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable failure) {
            result.putString("stream", Log.getStackTraceString(failure));
            finish(Activity.RESULT_CANCELED, result);
        }
    }
}
