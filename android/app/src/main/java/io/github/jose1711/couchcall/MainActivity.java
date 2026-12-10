package io.github.jose1711.couchcall;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.util.Base64;
import android.util.Log;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** D-pad driven screens: login, contacts, ringing and the call itself. */
public class MainActivity extends Activity implements Core.Listener {
    private static final String TAG = "Couchcall";

    private static final class Contact {
        final String id, original;
        String name; // name shown in the app, can be changed locally
        Contact(String id, String original, String name) {
            this.id = id;
            this.original = original;
            this.name = name;
        }
        @Override public String toString() { return name; }
    }

    private final Map<String, Bitmap> avatars = new HashMap<>();
    private final Set<String> requested = new HashSet<>();
    private ArrayAdapter<Contact> home;
    private final Map<String, String> abouts = new HashMap<>();
    private CallHistory history;
    // The current call, for the history.
    private String callId, callName;
    private boolean callIncoming, callAnswered, callElsewhere;
    private long activeSince;
    // Pictures taken in the app take precedence over WhatsApp profile pictures.
    private final Map<String, Bitmap> photos = new HashMap<>();
    private PhotoCamera photoCamera;
    private Surface photoSurface;

    private Core core;
    private FrameLayout root;
    private TextView status;
    private final List<Contact> contacts = new ArrayList<>();
    private boolean ready, started, choosing;

    // State of the current call. Media is changed on the main thread and read by the core thread.
    private String peer;
    private boolean video;
    private volatile CallAudio audio;
    private volatile VideoIn videoIn;
    private VideoOut videoOut;
    private TextureView remote, local;
    private Surface remoteSurface, localSurface;
    private Ringtone ringtone;
    private int videoWidth = 4, videoHeight = 3, orientation;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        history = new CallHistory(prefs());
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(17, 27, 33));
        setContentView(root);
        List<String> missing = new ArrayList<>();
        for (String p : Arrays.asList(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        }
        if (!missing.isEmpty()) requestPermissions(missing.toArray(new String[0]), 1);
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        if (started) startCore();
    }

    // Calls are only received while the app is on screen; the core exits when it is left.
    @Override protected void onStart() {
        super.onStart();
        started = true;
        startCore();
    }

    @Override protected void onStop() {
        started = false;
        closePhoto();
        endCall();
        if (core != null) core.close();
        core = null;
        super.onStop();
    }

    private void startCore() {
        if (core != null || !started) return;
        ready = false;
        requested.clear();
        message(getString(R.string.connecting));
        try {
            core = new Core(this, this);
        } catch (IOException e) {
            Log.e(TAG, "core", e);
            message(getString(R.string.core_failed, e.getMessage()));
        }
    }

    @Override public void onExit(int code) {
        runOnUiThread(() -> {
            if (core == null) return;
            endCall();
            core = null;
            Log.w(TAG, "core exited with " + code);
            message(getString(R.string.connection_lost));
            root.postDelayed(this::startCore, 3000);
        });
    }

    @Override public void onPeerAudio(byte[] pcm) {
        CallAudio a = audio;
        if (a != null) a.received(pcm);
    }

    @Override public void onPeerVideo(byte[] unit) {
        VideoIn v = videoIn;
        if (v != null) v.received(unit);
    }

    @Override public void onEvent(JSONObject e) {
        runOnUiThread(() -> handle(e));
    }

    private void handle(JSONObject e) {
        if (core == null) return;
        switch (e.optString("event")) {
            case "qr":
                showQr(e.optString("png"));
                break;
            case "account": // sent first, before connecting
                claimData(e.optString("account"));
                break;
            case "ready":
                forgetOtherAccount(e.optString("account"));
                ready = true;
                if (peer == null) showHome();
                break;
            case "offline":
                if (peer == null) message(getString(R.string.waiting_network));
                break;
            case "contacts":
                setContacts(e.optJSONArray("list"));
                if (ready && peer == null && !choosing) showHome();
                break;
            case "incoming":
                showIncoming(e.optString("id"), e.optString("name"), e.optBoolean("video"));
                break;
            case "about":
                abouts.put(e.optString("id"), e.optString("text"));
                if (home != null) home.notifyDataSetChanged();
                break;
            case "missed":
                history.missed(e.optString("id"), e.optString("name"), e.optLong("time"), e.optBoolean("video"));
                if (ready && peer == null && !choosing) showHome();
                break;
            case "avatar":
                loadAvatar(e.optString("id"), e.optString("path"));
                break;
            case "active":
                if (activeSince == 0) activeSince = SystemClock.elapsedRealtime();
                if (status != null && peer != null) status.setText(peer);
                break;
            case "keyframe":
                if (videoOut != null) videoOut.keyframe();
                break;
            case "videoState":
                orientation = e.optInt("orientation");
                Log.i(TAG, "peer orientation " + orientation * 90 + "°");
                layoutRemote();
                break;
            case "ended":
                Log.i(TAG, "call ended " + e.optString("reason"));
                callElsewhere = e.optString("reason").contains("accepted_elsewhere");
                endCall();
                showHome();
                break;
            case "fatal":
                message("logged_out".equals(e.optString("code"))
                        ? getString(R.string.logged_out, e.optString("message")) : e.optString("message"));
                break;
            default:
        }
    }

    private void setContacts(JSONArray list) {
        contacts.clear();
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject c = list.optJSONObject(i);
            String id = c.optString("id"), name = c.optString("name");
            migrate(c.optString("pn"), id);
            contacts.add(new Contact(id, name, customName(id, name)));
            loadPhoto(id);
        }
        sortContacts();
    }

    /** A contact first known by phone number can later get its LID; keep what was set for it. */
    private void migrate(String from, String to) {
        if (from.isEmpty() || from.equals(to)) return;
        SharedPreferences.Editor editor = prefs().edit();
        Set<String> shown = shown();
        if (shown.remove(from)) {
            shown.add(to);
            editor.putStringSet("shown", shown);
        }
        for (String key : new String[]{"name:", "log:"}) {
            String value = prefs().getString(key + from, null);
            if (value != null) editor.putString(key + to, value).remove(key + from);
        }
        editor.apply();
        File photo = photoFile(from);
        if (photo.exists() && !photo.renameTo(photoFile(to))) Log.w(TAG, "picture not moved");
    }

    /**
     * Data stored by older versions has no owner recorded. It belongs to the account linked now;
     * without a linked account the owner is unknown and the data is removed.
     */
    private void claimData(String account) {
        if (!prefs().getString("account", "").isEmpty()) return;
        if (account.isEmpty()) forgetData();
        else prefs().edit().putString("account", account).apply();
    }

    /** Names, history and pictures belong to one account; another one must not see them. */
    private void forgetOtherAccount(String account) {
        if (account.isEmpty()) return;
        String previous = prefs().getString("account", "");
        if (!previous.isEmpty() && !previous.equals(account)) forgetData();
        prefs().edit().putString("account", account).apply();
    }

    private void forgetData() {
        prefs().edit().clear().apply();
        File[] files = new File(getFilesDir(), "photos").listFiles();
        if (files != null) {
            for (File file : files) {
                if (!file.delete()) Log.w(TAG, "picture not deleted");
            }
        }
        contacts.clear();
        avatars.clear();
        photos.clear();
        abouts.clear();
        requested.clear();
    }

    private String customName(String id, String fallback) {
        return prefs().getString("name:" + id, fallback);
    }

    private void sortContacts() {
        Collator collator = Collator.getInstance(Locale.getDefault());
        contacts.sort((a, b) -> collator.compare(a.name, b.name));
    }

    private void requestAvatar(String id) {
        if (core != null && requested.add(id)) core.command("avatar", id, false);
    }

    private void loadAvatar(String id, String path) {
        if (path.isEmpty()) { // removed or hidden by the contact
            avatars.remove(id);
            if (home != null) home.notifyDataSetChanged();
            return;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 2;
        Bitmap bitmap = BitmapFactory.decodeFile(path, options);
        if (bitmap == null) return;
        avatars.put(id, bitmap);
        if (home != null) home.notifyDataSetChanged();
    }

    /** Round contact picture, an empty grey circle when there is none. */
    private ImageView avatar(String id, int size) {
        ImageView image = new ImageView(this);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(Color.rgb(60, 75, 84));
        image.setBackground(circle);
        image.setClipToOutline(true);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setImageBitmap(photos.containsKey(id) ? photos.get(id) : avatars.get(id));
        image.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        return image;
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("MainActivity", MODE_PRIVATE);
    }

    private TextView text(String value, float size) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(Color.WHITE);
        view.setGravity(Gravity.CENTER);
        return view;
    }

    private Button button(String label, View.OnClickListener action) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(22);
        b.setOnClickListener(action);
        return b;
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        column.setPadding(48, 32, 48, 32);
        return column;
    }

    private void show(View view) {
        home = null;
        root.removeAllViews();
        root.addView(view, new FrameLayout.LayoutParams(-1, -1));
    }

    private void message(String value) {
        status = text(value, 28);
        show(status);
    }

    private void showQr(String png) {
        byte[] data = Base64.decode(png, Base64.DEFAULT);
        LinearLayout column = column();
        column.addView(text(getString(R.string.qr_hint), 20));
        ImageView image = new ImageView(this);
        android.graphics.drawable.BitmapDrawable bitmap = new android.graphics.drawable.BitmapDrawable(
                getResources(), BitmapFactory.decodeByteArray(data, 0, data.length));
        bitmap.setFilterBitmap(false);
        image.setImageDrawable(bitmap);
        image.setBackgroundColor(Color.WHITE);
        image.setPadding(24, 24, 24, 24);
        column.addView(image, new LinearLayout.LayoutParams(720, 720));
        show(column);
    }

    /**
     * Home screen: the selected contacts, plus anyone with an unseen missed call. The most
     * recently called ones come first. Opens the selection when nothing is selected.
     */
    private void showHome() {
        status = null;
        choosing = false;
        Set<String> shown = shown();
        List<Contact> rows = new ArrayList<>();
        Set<String> known = new HashSet<>();
        for (Contact c : contacts) {
            known.add(c.id);
            if (shown.contains(c.id) || history.unseenMissed(c.id)) rows.add(c);
        }
        for (String id : history.unseenIds()) {
            if (!known.contains(id)) {
                CallHistory.Entry entry = history.get(id);
                String name = entry.name.isEmpty() ? getString(R.string.unknown) : entry.name;
                rows.add(new Contact(id, name, customName(id, name)));
            }
        }
        if (shown.isEmpty() && !contacts.isEmpty() && rows.isEmpty()) {
            showSelection();
            return;
        }
        // Stable sort: contacts never called stay in alphabetical order.
        rows.sort((a, b) -> Long.compare(history.time(b.id), history.time(a.id)));
        LinearLayout column = column();
        column.addView(text(getString(R.string.who_to_call), 22));
        if (rows.isEmpty()) {
            column.addView(text(getString(R.string.waiting_contacts), 18));
            show(column);
            return;
        }
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(8);
        StateListDrawable selector = new StateListDrawable();
        // A frame, so that the picture of the focused row keeps its colours.
        GradientDrawable frame = card(Color.TRANSPARENT);
        frame.setStroke(6, Color.rgb(37, 211, 102));
        selector.addState(new int[]{android.R.attr.state_focused}, frame);
        selector.addState(new int[]{}, card(Color.TRANSPARENT));
        list.setSelector(selector);
        list.setDrawSelectorOnTop(true);
        ArrayAdapter<Contact> adapter = new ArrayAdapter<Contact>(this, android.R.layout.simple_list_item_1, rows) {
            @Override public View getView(int position, View old, android.view.ViewGroup parent) {
                return contactRow(rows.get(position));
            }
        };
        list.setAdapter(adapter);
        for (Contact c : rows) requestAvatar(c.id);
        list.setOnItemClickListener((parent, view, position, id) -> choose(rows.get(position)));
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(1000, 0, 1);
        size.setMargins(0, 24, 0, 16);
        column.addView(list, size);
        Button select = button(getString(R.string.choose_contacts), v -> showSelection());
        select.setTextSize(16);
        column.addView(select, new LinearLayout.LayoutParams(360, -2));
        show(column);
        home = adapter;
        list.requestFocus();
    }

    private GradientDrawable card(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(24);
        shape.setColor(color);
        return shape;
    }

    /** Picture, name, the last call and the "about" text. */
    private View contactRow(Contact c) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(28, 16, 28, 16);
        row.setBackground(card(Color.rgb(31, 44, 51)));
        row.addView(avatar(c.id, 112));
        LinearLayout lines = new LinearLayout(this);
        lines.setOrientation(LinearLayout.VERTICAL);
        lines.setPadding(32, 0, 0, 0);
        lines.addView(line(c.name, 24, Color.WHITE));
        CallHistory.Entry last = history.get(c.id);
        if (last != null) {
            lines.addView(line(describe(last), 15,
                    last.unseen ? Color.rgb(255, 110, 110) : Color.rgb(134, 150, 160)));
        }
        String about = abouts.get(c.id);
        if (about != null && !about.isEmpty()) {
            TextView view = line(about, 14, Color.rgb(134, 150, 160));
            view.setTypeface(null, Typeface.ITALIC);
            lines.addView(view);
        }
        row.addView(lines, new LinearLayout.LayoutParams(0, -2, 1));
        return row;
    }

    private TextView line(String value, float size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    /** For example "↙ Missed video call · today 14:20" or "↗ Voice call · yesterday 9:05 · 3:12". */
    private String describe(CallHistory.Entry e) {
        int kind;
        if (e.missed) kind = e.video ? R.string.missed_video : R.string.missed_voice;
        else kind = e.video ? R.string.video_call : R.string.voice_call;
        String text = (e.incoming ? "↙ " : "↗ ") + getString(kind) + " · " + when(e.time);
        if (e.seconds > 0) text += " · " + DateUtils.formatElapsedTime(e.seconds);
        else if (!e.incoming) text += " · " + getString(R.string.not_answered);
        return text;
    }

    private String when(long time) {
        String clock = android.text.format.DateFormat.getTimeFormat(this).format(new Date(time));
        if (DateUtils.isToday(time)) return getString(R.string.today, clock);
        if (DateUtils.isToday(time + DateUtils.DAY_IN_MILLIS)) return getString(R.string.yesterday, clock);
        return DateUtils.formatDateTime(this, time, DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_NO_YEAR
                | DateUtils.FORMAT_NUMERIC_DATE) + " " + clock;
    }

    private void showSelection() {
        choosing = true;
        Set<String> shown = shown();
        List<Contact> rows = new ArrayList<>(contacts);
        // Selected ones first so they need not be searched for (order within each group is kept).
        rows.sort((a, b) -> Boolean.compare(shown.contains(b.id), shown.contains(a.id)));
        LinearLayout column = column();
        column.addView(text(getString(R.string.which_contacts), 28));
        ListView list = list(rows, android.R.layout.simple_list_item_multiple_choice, 26);
        list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        for (int i = 0; i < rows.size(); i++) list.setItemChecked(i, shown.contains(rows.get(i).id));
        list.setOnItemClickListener((parent, view, position, id) -> {
            Set<String> changed = shown();
            if (list.isItemChecked(position)) changed.add(rows.get(position).id);
            else changed.remove(rows.get(position).id);
            prefs().edit().putStringSet("shown", changed).apply();
        });
        column.addView(list, new LinearLayout.LayoutParams(900, 0, 1));
        column.addView(button(getString(R.string.done), v -> {
            if (!shown().isEmpty()) showHome();
        }), new LinearLayout.LayoutParams(480, -2));
        show(column);
        list.requestFocus();
    }

    /** A copy, the set returned by preferences must not be modified. */
    private Set<String> shown() {
        return new HashSet<>(prefs().getStringSet("shown", new HashSet<>()));
    }

    private ListView list(List<Contact> rows, int layout, float textSize) {
        ListView list = new ListView(this);
        list.setAdapter(new ArrayAdapter<Contact>(this, layout, rows) {
            @Override public View getView(int position, View old, android.view.ViewGroup parent) {
                TextView row = (TextView) super.getView(position, old, parent);
                row.setTextSize(textSize);
                return row;
            }
        });
        return list;
    }

    private void choose(Contact c) {
        history.seen(c.id);
        if (home != null) home.notifyDataSetChanged();
        List<String> items = new ArrayList<>(Arrays.asList(
                getString(R.string.video_call), getString(R.string.voice_call),
                getString(R.string.rename), getString(R.string.take_photo)));
        if (photos.containsKey(c.id)) items.add(getString(R.string.remove_photo));
        new AlertDialog.Builder(this)
                .setTitle(c.name)
                .setItems(items.toArray(new String[0]), (dialog, which) -> {
                    if (which == 2) {
                        rename(c);
                        return;
                    }
                    if (which == 3) {
                        takePhoto(c);
                        return;
                    }
                    if (which == 4) {
                        if (photoFile(c.id).delete()) photos.remove(c.id);
                        if (peer == null) showHome();
                        return;
                    }
                    if (core == null || peer != null) return;
                    peer = c.name;
                    video = which == 0;
                    startHistory(c.id, c.name, false);
                    core.command("call", c.id, video);
                    showCall(getString(R.string.calling, c.name));
                })
                .show();
    }

    private File photoFile(String id) {
        return new File(getFilesDir(), "photos/" + id.replaceAll("[^0-9A-Za-z@]", "_") + ".jpg");
    }

    private void loadPhoto(String id) {
        File file = photoFile(id);
        if (!file.exists()) return;
        Bitmap bitmap = BitmapFactory.decodeFile(file.getPath());
        if (bitmap != null) photos.put(id, bitmap);
    }

    private void takePhoto(Contact c) {
        if (peer != null) return;
        choosing = true; // a contact sync must not redraw this screen
        LinearLayout column = column();
        column.addView(text(getString(R.string.photo_for, c.name), 28));
        TextureView preview = new TextureView(this);
        preview.setSurfaceTextureListener(surfaceListener(texture -> {
            texture.setDefaultBufferSize(640, 480);
            photoSurface = new Surface(texture);
            photoCamera = new PhotoCamera(this, photoSurface);
        }));
        column.addView(preview, new LinearLayout.LayoutParams(960, 720));
        Button shoot = button(getString(R.string.shoot), null);
        shoot.setOnClickListener(v -> {
            shoot.setEnabled(false);
            countdown(c, preview, shoot, 3);
        });
        column.addView(shoot, new LinearLayout.LayoutParams(480, -2));
        show(column);
        shoot.requestFocus();
    }

    private void countdown(Contact c, TextureView preview, Button shoot, int seconds) {
        // The screen may have been closed meanwhile (Back, incoming call).
        if (!preview.isAttachedToWindow()) return;
        if (seconds > 0) {
            shoot.setText(String.valueOf(seconds));
            preview.postDelayed(() -> countdown(c, preview, shoot, seconds - 1), 1000);
            return;
        }
        if (preview.isAvailable()) savePhoto(c.id, preview.getBitmap(640, 480));
        closePhoto();
        showHome();
    }

    private void savePhoto(String id, Bitmap frame) {
        int side = Math.min(frame.getWidth(), frame.getHeight());
        Bitmap square = Bitmap.createBitmap(frame, (frame.getWidth() - side) / 2,
                (frame.getHeight() - side) / 2, side, side);
        File file = photoFile(id);
        file.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(file)) {
            square.compress(Bitmap.CompressFormat.JPEG, 90, out);
            photos.put(id, square);
        } catch (IOException e) {
            Log.e(TAG, "picture", e);
        }
    }

    private void closePhoto() {
        if (photoCamera != null) photoCamera.close();
        photoCamera = null;
        if (photoSurface != null) photoSurface.release();
        photoSurface = null;
    }

    /** The name is local to this app; an empty field restores the one from the phone. */
    private void rename(Contact c) {
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setText(c.name);
        input.selectAll();
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.name_for, c.original))
                .setView(input)
                .setPositiveButton(R.string.save, (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    SharedPreferences.Editor editor = prefs().edit();
                    if (name.isEmpty() || name.equals(c.original)) editor.remove("name:" + c.id);
                    else editor.putString("name:" + c.id, name);
                    editor.apply();
                    c.name = name.isEmpty() ? c.original : name;
                    sortContacts();
                    if (peer == null) showHome();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void showIncoming(String id, String fromPhone, boolean withVideo) {
        closePhoto();
        loadPhoto(id);
        String name = customName(id, fromPhone.isEmpty() ? getString(R.string.unknown) : fromPhone);
        requestAvatar(id);
        peer = name;
        video = withVideo;
        startHistory(id, name, true);
        LinearLayout column = column();
        column.setGravity(Gravity.CENTER);
        column.addView(avatar(id, 320));
        column.addView(text(name, 48));
        column.addView(text(getString(withVideo ? R.string.incoming_video : R.string.incoming_voice), 24));
        Button answer = button(getString(R.string.answer), v -> {
            callAnswered = true;
            stopRinging();
            showCall(name);
            core.command("answer", "", false);
        });
        column.addView(answer, new LinearLayout.LayoutParams(480, -2));
        column.addView(button(getString(R.string.decline), v -> {
                    callAnswered = true; // seen and declined, not missed
                    core.command("reject", "", false);
                }),
                new LinearLayout.LayoutParams(480, -2));
        show(column);
        answer.requestFocus();
        ringtone = RingtoneManager.getRingtone(this,
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE));
        if (ringtone != null) {
            ringtone.setLooping(true);
            ringtone.play();
        }
    }

    private void stopRinging() {
        if (ringtone != null) ringtone.stop();
        ringtone = null;
    }

    private void showCall(String title) {
        audio = new CallAudio(this, core);
        orientation = 0;
        FrameLayout screen = new FrameLayout(this);
        screen.setBackgroundColor(Color.BLACK);
        if (video) {
            remote = new TextureView(this);
            screen.addView(remote, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
            local = new TextureView(this);
            screen.addView(local, new FrameLayout.LayoutParams(400, 300, Gravity.BOTTOM | Gravity.END));
            remote.setSurfaceTextureListener(surfaceListener(texture -> {
                remoteSurface = new Surface(texture);
                videoIn = new VideoIn(remoteSurface, (w, h) -> runOnUiThread(() -> {
                    videoWidth = w;
                    videoHeight = h;
                    layoutRemote();
                }));
            }));
            local.setSurfaceTextureListener(surfaceListener(texture -> {
                texture.setDefaultBufferSize(640, 480);
                localSurface = new Surface(texture);
                if (core != null) videoOut = new VideoOut(this, core, localSurface);
            }));
        }
        status = text(title, 28);
        screen.addView(status, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        Button hangup = button(getString(R.string.hang_up), v -> core.command("hangup", "", false));
        screen.addView(hangup, new FrameLayout.LayoutParams(360, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        show(screen);
        hangup.requestFocus();
    }

    private interface TextureReady { void ready(SurfaceTexture texture); }

    private TextureView.SurfaceTextureListener surfaceListener(TextureReady action) {
        return new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture t, int w, int h) { action.ready(t); }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture t, int w, int h) {}
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture t) { return true; }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture t) {}
        };
    }

    /** Keeps the aspect ratio and rotates the picture according to the peer's phone orientation. */
    private void layoutRemote() {
        if (remote == null || root.getWidth() == 0) return;
        boolean sideways = orientation % 2 != 0;
        float w = sideways ? videoHeight : videoWidth, h = sideways ? videoWidth : videoHeight;
        float scale = Math.min(root.getWidth() / w, root.getHeight() / h);
        int width = Math.round(videoWidth * scale), height = Math.round(videoHeight * scale);
        remote.setLayoutParams(new FrameLayout.LayoutParams(width, height, Gravity.CENTER));
        // The value from the video stream is counter-clockwise (determined by a test with value 1).
        remote.setRotation(-orientation * 90);
    }

    private void startHistory(String id, String name, boolean incoming) {
        callId = id;
        callName = name;
        callIncoming = incoming;
        callAnswered = callElsewhere = false;
        activeSince = 0;
    }

    private void saveHistory() {
        // A call picked up on another device is not our business.
        if (callId == null || callElsewhere) {
            callId = null;
            return;
        }
        long seconds = activeSince == 0 ? 0 : (SystemClock.elapsedRealtime() - activeSince) / 1000;
        history.add(callId, callName, callIncoming, video, seconds, callIncoming && !callAnswered);
        callId = null;
    }

    private void endCall() {
        saveHistory();
        stopRinging();
        CallAudio a = audio;
        VideoIn in = videoIn;
        audio = null;
        videoIn = null;
        if (a != null) a.stop();
        if (in != null) in.stop();
        if (videoOut != null) videoOut.stop();
        videoOut = null;
        if (remoteSurface != null) remoteSurface.release();
        if (localSurface != null) localSurface.release();
        remoteSurface = localSurface = null;
        remote = local = null;
        peer = null;
    }

    @Override public void onBackPressed() {
        if (peer != null && core != null) core.command("hangup", "", false);
        else if (choosing && !shown().isEmpty()) {
            closePhoto();
            showHome();
        }
        else super.onBackPressed();
    }
}
