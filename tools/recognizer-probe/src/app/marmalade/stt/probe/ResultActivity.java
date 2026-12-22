package app.marmalade.stt.probe;

import android.app.Activity;
import android.os.Bundle;
import android.os.SystemClock;
import android.speech.RecognizerIntent;
import android.util.Log;
import android.widget.TextView;

/** The {@code sheetPending} scenario's result screen (#289): logs what the speak-now sheet sent and shows it. */
public class ResultActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String results = String.valueOf(getIntent().getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS));
        long ms = SystemClock.elapsedRealtime() - getIntent().getLongExtra("t0", 0);
        Log.i(ProbeActivity.TAG, ms + "ms pending result results=" + results);
        TextView view = new TextView(this);
        view.setText(results);
        setContentView(view);
    }
}
