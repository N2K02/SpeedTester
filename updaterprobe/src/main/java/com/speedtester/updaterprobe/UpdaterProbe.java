package com.speedtester.updaterprobe;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Bundle;
import android.util.Log;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.lang.reflect.Method;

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
            Class<?> scanner = Class.forName("dev.n2k02.updater.NativeMetadataScanner", true, loader);
            check(scanner.getClassLoader() == loader, "target updater classloader");
            Method scan = scanner.getDeclaredMethod("nativeScan", String.class, int.class, ByteBuffer.class);
            scan.setAccessible(true);
            ByteBuffer offsets = ByteBuffer.allocateDirect(800).order(ByteOrder.LITTLE_ENDIAN);
            String feed = "[{}, {\"prerelease\":true}]";
            check((Integer) scan.invoke(null, feed, 1, offsets) == 2, "native array");
            check(offsets.getInt(0) == 1 && offsets.getInt(4) == 3 && offsets.getInt(8) == 5
                && offsets.getInt(12) == feed.length()-1, "native exact offsets");
            check((Integer) scan.invoke(null, "{\"stable\":true}", 0, offsets) == 0, "native object");
            check((Integer) scan.invoke(null, "[{},]", 1, offsets) < 0, "malformed rejected");
            result.putString("stream", "\nNATIVE_UPDATER_ASSERTIONS_PASSED\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable failure) {
            result.putString("stream", Log.getStackTraceString(failure));
            finish(Activity.RESULT_CANCELED, result);
        }
    }
}
