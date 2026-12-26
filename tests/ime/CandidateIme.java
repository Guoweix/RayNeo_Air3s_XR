package com.xrdesk.test.ime;

import android.inputmethodservice.InputMethodService;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.TextView;

/** AVD-only hardware keyboard fixture. No dictionary or network required. */
public final class CandidateIme extends InputMethodService {
    private TextView row;

    @Override public View onCreateCandidatesView() {
        row = new TextView(this);
        row.setGravity(Gravity.CENTER);
        row.setTextSize(21);
        row.setPadding(0, 24, 0, 24);
        row.setTextColor(0xffffffff);
        row.setBackgroundColor(0xff153651);
        return row;
    }

    @Override public boolean onKeyDown(int code, KeyEvent event) {
        if (code == KeyEvent.KEYCODE_N || code == KeyEvent.KEYCODE_I) {
            setCandidatesViewShown(true);
            row.setText(code == KeyEvent.KEYCODE_N ? "n     1 那     2 能     3 呢" : "ni     1 你     2 尼     3 呢");
            return true;
        }
        if (code == KeyEvent.KEYCODE_1 && row != null && row.isShown()) {
            getCurrentInputConnection().commitText("你", 1);
            setCandidatesViewShown(false);
            return true;
        }
        return super.onKeyDown(code, event);
    }
}
