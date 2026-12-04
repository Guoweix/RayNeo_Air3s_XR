package com.xrdesk;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** Permanent root of a single XR-owned task. */
public final class WorkspaceHostActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WorkspaceSession.get(this).attachHost(this);
    }

    @Override
    protected void onPostResume() {
        super.onPostResume();
        WorkspaceSession.get(this).resumeHost(this);
    }

    void launchChild(Intent entry) {
        // Launch from this Activity with no NEW_TASK flags so the app can join this task.
        startActivity(entry);
    }
}
