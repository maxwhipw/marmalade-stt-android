package app.marmalade.stt.probe;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.TextView;

/**
 * The probe's `sheet` scenario (#139): an activity with a translucent theme
 * that draws opaquely, started over the speak-now sheet. The sheet is then
 * paused, not stopped, and must not keep listening behind it. Finishes
 * itself after the `ms` extra.
 */
public class CoverActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView view = new TextView(this);
        view.setText("Cover (#139)");
        view.setBackgroundColor(Color.DKGRAY);
        setContentView(view);
        Log.i(ProbeActivity.TAG, "cover up");
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            Log.i(ProbeActivity.TAG, "cover gone");
            finish();
        }, getIntent().getIntExtra("ms", 10_000));
    }
}
