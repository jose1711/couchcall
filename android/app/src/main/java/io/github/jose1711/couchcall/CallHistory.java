package io.github.jose1711.couchcall;

import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/** The last call with each contact, kept in the app's preferences. */
final class CallHistory {
    private static final String PREFIX = "log:";

    static final class Entry {
        final String name;
        final long time, seconds;
        final boolean incoming, video, missed, unseen;

        private Entry(JSONObject o) {
            name = o.optString("name");
            time = o.optLong("time");
            seconds = o.optLong("seconds");
            incoming = o.optBoolean("incoming");
            video = o.optBoolean("video");
            missed = o.optBoolean("missed");
            unseen = o.optBoolean("unseen");
        }
    }

    private final SharedPreferences prefs;

    CallHistory(SharedPreferences prefs) { this.prefs = prefs; }

    Entry get(String id) {
        String json = prefs.getString(PREFIX + id, null);
        if (json == null) return null;
        try {
            return new Entry(new JSONObject(json));
        } catch (JSONException e) {
            return null;
        }
    }

    long time(String id) {
        Entry e = get(id);
        return e == null ? 0 : e.time;
    }

    boolean unseenMissed(String id) {
        Entry e = get(id);
        return e != null && e.unseen;
    }

    List<String> unseenIds() {
        List<String> ids = new ArrayList<>();
        for (Map.Entry<String, ?> pref : prefs.getAll().entrySet()) {
            String key = pref.getKey();
            if (key.startsWith(PREFIX) && unseenMissed(key.substring(PREFIX.length()))) {
                ids.add(key.substring(PREFIX.length()));
            }
        }
        return ids;
    }

    void add(String id, String name, boolean incoming, boolean video, long seconds, boolean missed) {
        put(id, name, System.currentTimeMillis(), incoming, video, seconds, missed, missed);
    }

    /** A missed call reported by the core; older than what we already have is ignored. */
    void missed(String id, String name, long time, boolean video) {
        if (time > time(id)) put(id, name, time, true, video, 0, true, true);
    }

    void seen(String id) {
        Entry e = get(id);
        if (e != null && e.unseen) put(id, e.name, e.time, e.incoming, e.video, e.seconds, e.missed, false);
    }

    private void put(String id, String name, long time, boolean incoming, boolean video, long seconds,
            boolean missed, boolean unseen) {
        try {
            JSONObject o = new JSONObject().put("name", name).put("time", time).put("incoming", incoming)
                    .put("video", video).put("seconds", seconds).put("missed", missed).put("unseen", unseen);
            prefs.edit().putString(PREFIX + id, o.toString()).apply();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }
}
