package io.github.jose1711.couchcall;

import android.content.Context;
import android.util.Log;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;

/** The core process (libcouchcore.so) and the framed protocol over its stdin/stdout. */
final class Core {
    interface Listener {
        void onEvent(JSONObject event);
        void onPeerAudio(byte[] pcm);
        void onPeerVideo(byte[] unit);
        void onExit(int code);
    }

    private static final String TAG = "couchcore";
    private final Process process;
    private final ArrayBlockingQueue<Frame> queue = new ArrayBlockingQueue<>(128);
    private final Thread writer;
    private volatile boolean closed;

    private static final class Frame {
        final byte kind;
        final byte[] data;
        Frame(char kind, byte[] data) { this.kind = (byte) kind; this.data = data; }
    }

    Core(Context context, Listener listener) throws IOException {
        String binary = context.getApplicationInfo().nativeLibraryDir + "/libcouchcore.so";
        ProcessBuilder builder = new ProcessBuilder(binary, "-data", context.getFilesDir().getPath());
        // Verbose core logging: adb shell setprop log.tag.Couchcall DEBUG
        if (Log.isLoggable("Couchcall", Log.DEBUG)) builder.command().add("-debug");
        process = builder.start();
        writer = new Thread(this::write, "core-out");
        writer.start();
        new Thread(() -> read(listener), "core-in").start();
        new Thread(this::log, "core-log").start();
    }

    void command(String cmd, String id, boolean video) {
        try {
            JSONObject json = new JSONObject().put("cmd", cmd).put("id", id).put("video", video);
            queue.put(new Frame('C', json.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // Media is dropped when the queue is full, it must not block the microphone or camera.
    void micAudio(byte[] pcm) { queue.offer(new Frame('a', pcm)); }
    void camVideo(byte[] unit) { queue.offer(new Frame('v', unit)); }

    /** Number of frames still waiting to be sent to the core. */
    int backlog() { return queue.size(); }

    /** Closing stdin tells the core to hang up and exit. */
    void close() {
        closed = true;
        writer.interrupt();
        // Safety net: kill the core if it does not exit within two seconds.
        new Thread(() -> {
            try {
                if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "core-stop").start();
    }

    private void write() {
        try (DataOutputStream out = new DataOutputStream(process.getOutputStream())) {
            while (!closed) {
                Frame frame = queue.take();
                out.writeByte(frame.kind);
                out.writeInt(frame.data.length);
                out.write(frame.data);
                if (queue.isEmpty()) out.flush();
            }
        } catch (IOException | InterruptedException e) {
            Log.i(TAG, "output closed");
        }
    }

    private void read(Listener listener) {
        try (DataInputStream in = new DataInputStream(process.getInputStream())) {
            while (true) {
                int kind = in.readUnsignedByte();
                int length = in.readInt();
                if (length < 0 || length > 4 << 20) throw new IOException("bad frame");
                byte[] data = new byte[length];
                in.readFully(data);
                if (kind == 'E') listener.onEvent(new JSONObject(new String(data, StandardCharsets.UTF_8)));
                else if (kind == 'A') listener.onPeerAudio(data);
                else if (kind == 'V') listener.onPeerVideo(data);
            }
        } catch (IOException | JSONException e) {
            Log.i(TAG, "input closed: " + e);
        }
        int code = -1;
        try {
            code = process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!closed) listener.onExit(code);
    }

    private void log() {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(process.getErrorStream()))) {
            for (String line; (line = in.readLine()) != null; ) Log.i(TAG, line);
        } catch (IOException e) {
            Log.i(TAG, "log closed");
        }
    }
}
