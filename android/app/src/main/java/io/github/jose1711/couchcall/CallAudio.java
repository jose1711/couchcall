package io.github.jose1711.couchcall;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.util.Log;
import java.util.concurrent.ArrayBlockingQueue;

/** Microphone and speaker of one call: 16 kHz mono PCM with echo cancellation. */
final class CallAudio {
    private static final String TAG = "Couchcall";
    private static final int RATE = 16000;
    private static final int FRAME_BYTES = 960 * 2; // 60 ms, one MLow codec frame
    private static final int CHUNK_BYTES = 320 * 2; // 20 ms, speaker step
    private static final int MAX_WAITING = 6;       // excess received frames are dropped
    private static final int CAPTURE_DELAY_MS = 60;

    private final ArrayBlockingQueue<byte[]> playback = new ArrayBlockingQueue<>(MAX_WAITING);
    private final AudioManager manager;
    private final Echo echo = new Echo();
    private final Thread recorder, player;
    private volatile boolean running = true;
    private volatile int speakerBacklogMs;

    CallAudio(Context context, Core core) {
        manager = context.getSystemService(AudioManager.class);
        manager.setMode(AudioManager.MODE_IN_COMMUNICATION);
        recorder = new Thread(() -> record(core), "mic");
        player = new Thread(this::play, "speaker");
        recorder.start();
        player.start();
    }

    void received(byte[] pcm) {
        // When falling behind drop the oldest audio so that latency does not grow.
        while (!playback.offer(pcm)) playback.poll();
    }

    void stop() {
        running = false;
        recorder.interrupt();
        player.interrupt();
        try {
            recorder.join(1000);
            player.join(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!recorder.isAlive() && !player.isAlive()) echo.destroy();
        manager.setMode(AudioManager.MODE_NORMAL);
    }

    @SuppressLint("MissingPermission")
    private void record(Core core) {
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        // CAMCORDER is the raw signal: the app cancels echo itself, system processing would fight it.
        // (USB microphones on some TVs are also silent with the voice sources.)
        AudioRecord record = new AudioRecord(MediaRecorder.AudioSource.CAMCORDER, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, Math.max(min, FRAME_BYTES * 4));
        int frames = 0;
        try {
            record.startRecording();
            while (running) {
                byte[] frame = new byte[FRAME_BYTES];
                for (int done = 0; done < frame.length && running; ) {
                    int n = record.read(frame, done, frame.length - done);
                    if (n <= 0) throw new IllegalStateException("AudioRecord " + n);
                    done += n;
                }
                echo.capture(frame, speakerBacklogMs + CAPTURE_DELAY_MS);
                core.micAudio(frame);
                if (++frames % 80 == 0) {
                    Log.d(TAG, echo.stats() + "; speaker " + speakerBacklogMs + " ms + " + playback.size()
                            + " frames, to core " + core.backlog());
                }
            }
        } catch (IllegalStateException e) {
            Log.e(TAG, "microphone", e);
        } finally {
            record.release();
        }
    }

    private void play() {
        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(Math.max(min, CHUNK_BYTES * 4))
                .build();
        try {
            track.play();
            long written = 0;
            byte[] frame = null;
            int offset = 0;
            while (running) {
                // The speaker runs all the time (silence on gaps) so that AEC has a continuous reference.
                if (frame == null) {
                    frame = playback.poll();
                    offset = 0;
                }
                byte[] chunk = new byte[CHUNK_BYTES];
                if (frame != null) {
                    int n = Math.min(chunk.length, frame.length - offset);
                    System.arraycopy(frame, offset, chunk, 0, n);
                    offset += n;
                    if (offset >= frame.length) frame = null;
                }
                echo.render(chunk);
                if (track.write(chunk, 0, chunk.length) < 0) throw new IllegalStateException("AudioTrack");
                written += chunk.length / 2;
                speakerBacklogMs = (int) ((written - (track.getPlaybackHeadPosition() & 0xffffffffL)) * 1000 / RATE);
            }
        } catch (IllegalStateException e) {
            Log.e(TAG, "speaker", e);
        } finally {
            track.release();
        }
    }
}
