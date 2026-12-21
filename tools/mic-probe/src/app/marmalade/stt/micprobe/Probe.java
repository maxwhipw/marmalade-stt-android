package app.marmalade.stt.micprobe;

import android.app.Activity;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import android.widget.TextView;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Opens the mic in a matrix of configurations (#162) and logs, per cell, one
 * tab-separated line under the tag {@code MicProbe}: how the record opened,
 * where Android routed it, which effects attached, whether the client was
 * silenced, the read return codes, and the levels (peak, RMS, DC, exact-zero
 * counts). Levels only: samples are summed and dropped as they are read;
 * nothing is kept, written or sent. MediaRecorder cells encode into a pipe
 * that is drained and discarded, and read only getMaxAmplitude().
 *
 * <pre>
 * adb shell am start -n app.marmalade.stt.micprobe/.Probe [--es set full|quick|app] [--ei ms 2000]
 * </pre>
 *
 * The line "DONE" ends a run. Columns are in {@link #HEADER}.
 */
public class Probe extends Activity {
    static final String TAG = "MicProbe";
    static final int NS = 1, AGC = 2, AEC = 4;

    static final String HEADER = "cell\tapi\tsource\trate\tch\tfx\tinit\tfx_state\tstart\trouted\t"
        + "silenced\tdev_fmt\tcfg_fx\treads\tneg_reads\tlast_err\tzero_reads\tall_zero_reads\tsamples\t"
        + "zero_frac\tlongest_zero_ms\tpeak_dbfs\trms_dbfs\ttail_rms_dbfs\tdc";

    private TextView text;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        text = new TextView(this);
        text.setText("Mic probe running");
        setContentView(text);
        String set = getIntent().getStringExtra("set");
        int ms = getIntent().getIntExtra("ms", 2000);
        String which = set == null ? "full" : set;
        new Thread(() -> run(which, ms), "MicProbe").start();
    }

    static final class Cell {
        final String api; // AR (constructor), ARB (Builder), ARC (Builder + setContext), MR (MediaRecorder)
        final int source, rate, ch, fx;

        Cell(String api, int source, int rate, int ch, int fx) {
            this.api = api;
            this.source = source;
            this.rate = rate;
            this.ch = ch;
            this.fx = fx;
        }
    }

    static final int VR = MediaRecorder.AudioSource.VOICE_RECOGNITION;
    static final int MIC = MediaRecorder.AudioSource.MIC;

    static List<Cell> cells(String set) {
        List<Cell> c = new ArrayList<>();
        if (set.equals("app")) {
            // Marmalade's own chains: 1.2.2 (NS + AGC) and main (NS + AGC + AEC), and the plain path.
            c.add(new Cell("AR", VR, 16000, 1, NS | AGC));
            c.add(new Cell("AR", VR, 16000, 1, NS | AGC | AEC));
            c.add(new Cell("AR", VR, 16000, 1, 0));
            return c;
        }
        int[] sources = {
            MediaRecorder.AudioSource.DEFAULT, MIC, MediaRecorder.AudioSource.CAMCORDER, VR,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.UNPROCESSED,
        };
        // Every source x rate x channel count, no effects.
        for (int s : sources) for (int rate : new int[] {16000, 48000}) for (int ch : new int[] {1, 2}) {
            if (set.equals("quick") && (ch == 2 || s == MediaRecorder.AudioSource.DEFAULT)) continue;
            c.add(new Cell("AR", s, rate, ch, 0));
        }
        // Each effect alone and the app's chains, on the configurations that matter.
        int[][] bases = set.equals("quick")
            ? new int[][] {{VR, 16000, 1}}
            : new int[][] {{VR, 16000, 1}, {VR, 48000, 1}, {VR, 16000, 2}, {MIC, 16000, 1}};
        for (int[] b : bases) for (int fx : new int[] {NS, AGC, AEC, NS | AGC, NS | AGC | AEC}) {
            c.add(new Cell("AR", b[0], b[1], b[2], fx));
        }
        // Attribution: the Builder with and without setContext (the RecognitionService path, #90).
        c.add(new Cell("ARB", VR, 16000, 1, NS | AGC));
        c.add(new Cell("ARC", VR, 16000, 1, NS | AGC));
        c.add(new Cell("ARC", VR, 16000, 1, NS | AGC | AEC));
        // MediaRecorder, as Open Camera records (no effects, 48 kHz).
        if (!set.equals("quick")) {
            c.add(new Cell("MR", VR, 48000, 1, 0));
            c.add(new Cell("MR", VR, 48000, 2, 0));
            c.add(new Cell("MR", MIC, 48000, 2, 0));
        }
        return c;
    }

    void run(String set, int ms) {
        try {
            environment();
            Log.i(TAG, HEADER);
            List<Cell> all = cells(set);
            for (int i = 0; i < all.size(); i++) {
                Cell c = all.get(i);
                final String progress = "cell " + (i + 1) + "/" + all.size();
                runOnUiThread(() -> text.setText(progress));
                String line;
                try {
                    line = c.api.equals("MR") ? mediaRecorder(c, ms) : audioRecord(c, ms);
                } catch (Throwable t) {
                    line = describe(c) + "\texception " + t.getClass().getSimpleName() + ": " + t.getMessage();
                }
                Log.i(TAG, i + "\t" + line);
                Thread.sleep(300); // let the input close before the next open
            }
        } catch (Throwable t) {
            Log.e(TAG, "probe failed", t);
        }
        Log.i(TAG, "DONE");
        runOnUiThread(this::finish);
    }

    void environment() {
        Log.i(TAG, "env\t" + Build.MANUFACTURER + "\t" + Build.MODEL + "\t" + Build.DEVICE + "\tsdk=" + Build.VERSION.SDK_INT
            + "\t" + Build.DISPLAY + "\thw=" + Build.HARDWARE);
        Log.i(TAG, "available\tns=" + NoiseSuppressor.isAvailable() + "\tagc=" + AutomaticGainControl.isAvailable()
            + "\taec=" + AcousticEchoCanceler.isAvailable());
        for (AudioEffect.Descriptor d : AudioEffect.queryEffects()) {
            String kind = d.type.equals(AudioEffect.EFFECT_TYPE_NS) ? "NS"
                : d.type.equals(AudioEffect.EFFECT_TYPE_AGC) ? "AGC"
                : d.type.equals(AudioEffect.EFFECT_TYPE_AEC) ? "AEC" : null;
            if (kind != null) Log.i(TAG, "effect\t" + kind + "\t" + d.name + "\t" + d.implementor + "\t" + d.uuid);
        }
        AudioManager am = getSystemService(AudioManager.class);
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            Log.i(TAG, "input\tid=" + d.getId() + "\ttype=" + d.getType() + "\t" + d.getProductName() + "\taddr=" + d.getAddress());
        }
        Log.i(TAG, "mic_mute=" + am.isMicrophoneMute() + "\tmode=" + am.getMode()
            + "\tactive_recordings=" + am.getActiveRecordingConfigurations().size());
    }

    static String describe(Cell c) {
        return c.api + "\t" + c.source + "\t" + c.rate + "\t" + c.ch + "\t" + fxName(c.fx);
    }

    static String fxName(int fx) {
        if (fx == 0) return "none";
        StringBuilder b = new StringBuilder();
        if ((fx & NS) != 0) b.append("NS+");
        if ((fx & AGC) != 0) b.append("AGC+");
        if ((fx & AEC) != 0) b.append("AEC+");
        return b.substring(0, b.length() - 1);
    }

    String audioRecord(Cell c, int ms) throws Exception {
        int mask = c.ch == 2 ? AudioFormat.CHANNEL_IN_STEREO : AudioFormat.CHANNEL_IN_MONO;
        int enc = AudioFormat.ENCODING_PCM_16BIT;
        int hop = c.rate / 10 * c.ch; // 100 ms, as the app reads
        int bytes = Math.max(AudioRecord.getMinBufferSize(c.rate, mask, enc) * 2, hop * 2 * 4);
        AudioRecord r;
        if (c.api.equals("AR")) {
            r = new AudioRecord(c.source, c.rate, mask, enc, bytes);
        } else {
            AudioRecord.Builder b = new AudioRecord.Builder()
                .setAudioSource(c.source)
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(c.rate).setChannelMask(mask).setEncoding(enc).build())
                .setBufferSizeInBytes(bytes);
            if (c.api.equals("ARC")) {
                if (Build.VERSION.SDK_INT < 31) return describe(c) + "\tskipped (setContext needs API 31)";
                b.setContext(createAttributionContext("micprobe"));
            }
            r = b.build();
        }
        if (r.getState() != AudioRecord.STATE_INITIALIZED) {
            r.release();
            return describe(c) + "\tinit_failed";
        }
        int session = r.getAudioSessionId();
        List<AudioEffect> effects = new ArrayList<>();
        StringBuilder fxState = new StringBuilder();
        if ((c.fx & NS) != 0) attach(fxState, effects, "ns", NoiseSuppressor.isAvailable() ? NoiseSuppressor.create(session) : null);
        if ((c.fx & AGC) != 0) attach(fxState, effects, "agc", AutomaticGainControl.isAvailable() ? AutomaticGainControl.create(session) : null);
        if ((c.fx & AEC) != 0) attach(fxState, effects, "aec", AcousticEchoCanceler.isAvailable() ? AcousticEchoCanceler.create(session) : null);
        if (fxState.length() == 0) fxState.append("-");

        Levels lv = new Levels(c.rate, c.ch);
        String start;
        String routed = "?", silenced = "?", devFmt = "?", cfgFx = "?";
        try {
            r.startRecording();
            start = r.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING ? "recording" : "not_recording";
            short[] buf = new short[hop];
            long end = System.nanoTime() + ms * 1_000_000L;
            boolean queried = false;
            while (System.nanoTime() < end) {
                int n = r.read(buf, 0, buf.length);
                lv.read(buf, n);
                if (!queried && lv.samples >= c.rate * c.ch / 2) { // after 0.5 s
                    queried = true;
                    AudioDeviceInfo d = r.getRoutedDevice();
                    routed = d == null ? "null" : "id=" + d.getId() + ",type=" + d.getType();
                    if (Build.VERSION.SDK_INT >= 29) {
                        AudioRecordingConfiguration cfg = r.getActiveRecordingConfiguration();
                        if (cfg == null) {
                            silenced = "no_config";
                        } else {
                            silenced = String.valueOf(cfg.isClientSilenced());
                            AudioFormat f = cfg.getFormat();
                            devFmt = f.getSampleRate() + "/" + f.getChannelCount() + "ch";
                            if (Build.VERSION.SDK_INT >= 30) cfgFx = names(cfg.getClientEffects()) + "|" + names(cfg.getEffects());
                        }
                    }
                }
                if (n < 0) Thread.sleep(10);
            }
            r.stop();
        } finally {
            for (AudioEffect e : effects) e.release();
            r.release();
        }
        return describe(c) + "\tok\t" + fxState + "\t" + start + "\t" + routed + "\t" + silenced + "\t" + devFmt + "\t" + cfgFx + "\t" + lv;
    }

    static void attach(StringBuilder state, List<AudioEffect> effects, String name, AudioEffect e) {
        if (state.length() > 0) state.append(',');
        if (e == null) {
            state.append(name).append("=unavailable");
            return;
        }
        effects.add(e);
        int code = e.setEnabled(true);
        state.append(name).append(code == AudioEffect.SUCCESS && e.getEnabled() ? "=on" : "=enable_failed(" + code + ")");
        state.append('[').append(e.getDescriptor().implementor.replace('\t', ' ')).append(']');
    }

    static String names(List<AudioEffect.Descriptor> ds) {
        if (ds == null || ds.isEmpty()) return "-";
        StringBuilder b = new StringBuilder();
        for (AudioEffect.Descriptor d : ds) b.append(b.length() == 0 ? "" : ",").append(d.name);
        return b.toString();
    }

    String mediaRecorder(Cell c, int ms) throws Exception {
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        // Drain and discard the encoded stream: nothing is kept.
        Thread drain = new Thread(() -> {
            try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pipe[0])) {
                byte[] b = new byte[8192];
                while (in.read(b) >= 0) { /* discard */ }
            } catch (IOException ignored) {
            }
        }, "MicProbeDrain");
        drain.start();
        MediaRecorder m = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
        String routed = "?", silenced = "?";
        int polls = 0, zeroPolls = 0, peak = 0;
        try {
            m.setAudioSource(c.source);
            m.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS);
            m.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            m.setAudioSamplingRate(c.rate);
            m.setAudioChannels(c.ch);
            m.setAudioEncodingBitRate(64000);
            m.setOutputFile(pipe[1].getFileDescriptor());
            m.prepare();
            m.start();
            m.getMaxAmplitude(); // the first call returns 0
            long end = System.nanoTime() + ms * 1_000_000L;
            while (System.nanoTime() < end) {
                Thread.sleep(100);
                int a = m.getMaxAmplitude();
                polls++;
                if (a == 0) zeroPolls++;
                peak = Math.max(peak, a);
                if (polls == 5) {
                    AudioDeviceInfo d = m.getRoutedDevice();
                    routed = d == null ? "null" : "id=" + d.getId() + ",type=" + d.getType();
                    if (Build.VERSION.SDK_INT >= 29) {
                        AudioRecordingConfiguration cfg = m.getActiveRecordingConfiguration();
                        silenced = cfg == null ? "no_config" : String.valueOf(cfg.isClientSilenced());
                    }
                }
            }
            m.stop();
        } finally {
            m.release();
            pipe[1].close();
            drain.join(2000);
        }
        double peakDb = peak == 0 ? -100 : 20 * Math.log10(peak / 32768.0);
        return describe(c) + "\tok\t-\tmr\t" + routed + "\t" + silenced + "\t?\t?\tpolls=" + polls + "\tzero_polls=" + zeroPolls
            + "\t\t\t\t\t\t\t" + String.format(Locale.ROOT, "%.1f", peakDb);
    }

    /** Running level statistics over what was read; the samples themselves are not kept. */
    static final class Levels {
        final int rate, ch;
        long reads, negReads, zeroReads, allZeroReads, samples, zeros, run, longestRun;
        int lastErr;
        int peak;
        double sumSq, sum, tailSumSq;
        long tailSamples;

        Levels(int rate, int ch) {
            this.rate = rate;
            this.ch = ch;
        }

        void read(short[] buf, int n) {
            reads++;
            if (n < 0) {
                negReads++;
                lastErr = n;
                return;
            }
            if (n == 0) {
                zeroReads++;
                return;
            }
            boolean allZero = true;
            boolean tail = samples >= rate * ch / 2; // past the first 0.5 s
            for (int i = 0; i < n; i++) {
                int s = buf[i];
                if (s == 0) {
                    zeros++;
                    run++;
                    if (run > longestRun) longestRun = run;
                } else {
                    allZero = false;
                    run = 0;
                }
                int a = Math.abs(s);
                if (a > peak) peak = a;
                sumSq += (double) s * s;
                sum += s;
                if (tail) tailSumSq += (double) s * s;
            }
            if (tail) tailSamples += n;
            if (allZero) allZeroReads++;
            samples += n;
        }

        static double db(double rms) {
            return rms <= 0 ? -100 : Math.max(-100, 20 * Math.log10(rms / 32768.0));
        }

        @Override
        public String toString() {
            double rms = samples == 0 ? 0 : Math.sqrt(sumSq / samples);
            double tailRms = tailSamples == 0 ? 0 : Math.sqrt(tailSumSq / tailSamples);
            return String.format(Locale.ROOT, "%d\t%d\t%d\t%d\t%d\t%d\t%.4f\t%d\t%.1f\t%.1f\t%.1f\t%.1f",
                reads, negReads, lastErr, zeroReads, allZeroReads, samples,
                samples == 0 ? 0.0 : (double) zeros / samples, longestRun * 1000 / ((long) rate * ch),
                peak == 0 ? -100.0 : 20 * Math.log10(peak / 32768.0), db(rms), db(tailRms),
                samples == 0 ? 0.0 : sum / samples);
        }
    }
}
