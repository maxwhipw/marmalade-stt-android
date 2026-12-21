package app.marmalade.stt.focusplayer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;

/**
 * Plays a looping two-tone chord on the media stream, holding AUDIOFOCUS_GAIN
 * like a music app: it pauses on any focus loss and plays again on a gain,
 * logging each under the tag FocusPlayer (README.md).
 *
 *   am start-foreground-service -n app.marmalade.stt.focusplayer/.PlayerService
 *   am start-foreground-service -n app.marmalade.stt.focusplayer/.PlayerService --es cmd stop
 *
 * Two variants for #224's worst cases:
 *   --ez focus false   plays without asking for focus, like a game
 *   --es cmd pause     pauses as a user would but keeps its focus (as Media3
 *                      players do); a later gain still plays again, the
 *                      naive handling that would start paused media
 */
public class PlayerService extends Service {
    private static final String TAG = "FocusPlayer";
    private static final int RATE = 16000;

    private final long started = SystemClock.elapsedRealtime();
    private AudioManager audio;
    private AudioTrack track;
    private AudioFocusRequest request;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(
                new NotificationChannel("play", "Playing", NotificationManager.IMPORTANCE_LOW));
        Notification notification = new Notification.Builder(this, "play")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Focus player")
                .build();
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        String cmd = intent == null ? null : intent.getStringExtra("cmd");
        if ("stop".equals(cmd)) {
            stopPlaying();
            stopSelf();
        } else if ("pause".equals(cmd)) {
            if (track != null) {
                track.pause();
                log("paused by the user, focus kept");
            }
        } else if (track == null) {
            play(intent == null || intent.getBooleanExtra("focus", true));
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        stopPlaying();
        super.onDestroy();
    }

    private void play(boolean takeFocus) {
        audio = getSystemService(AudioManager.class);
        AudioAttributes attributes = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build();
        short[] pcm = new short[RATE * 2];
        for (int i = 0; i < pcm.length; i++) {
            double t = (double) i / RATE;
            pcm[i] = (short) (3000 * (Math.sin(2 * Math.PI * 440 * t) + Math.sin(2 * Math.PI * 660 * t)));
        }
        track = new AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.length * 2)
                .build();
        track.write(pcm, 0, pcm.length);
        track.setLoopPoints(0, pcm.length, -1);
        if (!takeFocus) {
            track.play();
            log("playing without focus; isMusicActive=" + audio.isMusicActive());
            return;
        }
        request = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener(this::onFocusChange)
                .build();
        int result = audio.requestAudioFocus(request);
        log("requestAudioFocus GAIN -> " + result);
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            track.play();
            log("playing; isMusicActive=" + audio.isMusicActive());
        }
    }

    private void onFocusChange(int change) {
        log("focus change " + change + " (" + name(change) + ")");
        if (track == null) return;
        if (change > 0) {
            track.play();
            log("playing");
        } else {
            track.pause();
            log("paused");
        }
    }

    private void stopPlaying() {
        if (track != null) {
            track.stop();
            track.release();
            track = null;
            log("stopped");
        }
        if (request != null) {
            audio.abandonAudioFocusRequest(request);
            request = null;
        }
    }

    private static String name(int change) {
        switch (change) {
            case AudioManager.AUDIOFOCUS_GAIN: return "GAIN";
            case AudioManager.AUDIOFOCUS_LOSS: return "LOSS";
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT: return "LOSS_TRANSIENT";
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK: return "LOSS_TRANSIENT_CAN_DUCK";
            default: return "?";
        }
    }

    private void log(String message) {
        Log.i(TAG, (SystemClock.elapsedRealtime() - started) + " ms: " + message);
    }
}
