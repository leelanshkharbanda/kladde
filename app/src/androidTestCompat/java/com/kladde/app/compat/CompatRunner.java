package com.kladde.app.compat;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import android.os.Debug;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

public final class CompatRunner extends Instrumentation {
    private String phase;
    private long start;
    private long baselinePss;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        phase = arguments.getString("kladdeCompatPhase", "roundTrip");
        start();
    }

    @Override
    public void onStart() {
        start = SystemClock.elapsedRealtime();
        baselinePss = Debug.getPss();
        status("started");
        try {
            new CompatFixture(getTargetContext()).runPhase(phase, () -> status("transaction-pending"));
            status("complete");
        } catch (Throwable failure) {
            Bundle result = new Bundle();
            result.putString("stream", Log.getStackTraceString(failure));
            finish(Activity.RESULT_CANCELED, result);
            return;
        }
        finish(Activity.RESULT_OK, new Bundle());
    }

    private void status(String label) {
        Bundle result = new Bundle();
        result.putString("kladdeCompatStatus", label);
        result.putInt("kladdeCompatPid", Process.myPid());
        result.putLong("kladdeCompatElapsedMs", SystemClock.elapsedRealtime() - start);
        result.putLong("kladdeCompatPssKiB", Debug.getPss());
        result.putLong("kladdeCompatBaselinePssKiB", baselinePss);
        sendStatus(2, result);
    }
}
