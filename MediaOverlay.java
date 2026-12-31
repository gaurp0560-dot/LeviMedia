package dev.levimedia;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Floating media window: audio player (keeps playing when the window is hidden) and image viewer.
 * Drag the top-left grip to move, drag the bottom-right corner to resize.
 */
public final class MediaOverlay {
    private static java.lang.ref.WeakReference<Activity> last;

    /** Called repeatedly by the native side; attaches once per Activity. */
    public static synchronized void start(final Activity act) {
        if (act == null || act.isFinishing() || act.isDestroyed()) return;
        if (last != null && last.get() == act) return;
        last = new java.lang.ref.WeakReference<Activity>(act);
        act.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    new MediaOverlay(act).build();
                    android.util.Log.i("LeviMedia", "overlay attached to " + act.getClass().getName());
                } catch (Throwable t) {
                    android.util.Log.e("LeviMedia", "build failed", t);
                    synchronized (MediaOverlay.class) { last = null; }
                }
            }
        });
    }

    private static final String[] AUDIO_EXT = {"mp3", "ogg", "m4a", "wav", "flac", "aac", "opus"};
    private static final String[] IMAGE_EXT = {"jpg", "jpeg", "png", "webp", "bmp", "gif"};
    private static final String[] VIDEO_EXT = {"mp4", "mkv", "webm", "3gp", "mov", "m4v"};
    private static final int MAX_FILES = 500;

    private final Activity act;
    private final SharedPreferences prefs;
    private final float density;
    private final Handler handler = new Handler(Looper.getMainLooper());

    // window
    private FrameLayout panel;
    private Icon fab;
    private Glow glow;
    private int px, py, pw, ph, fx, fy;
    private boolean visible;

    // shared
    private EditText folderBox;
    private TextView status;
    private TextView tabAudio, tabImages, tabVideo;
    private LinearLayout audioPane;
    private FrameLayout imagePane;
    private FrameLayout videoPane;

    // audio
    private final List<File> audioFiles = new ArrayList<File>();
    private final List<String> audioNames = new ArrayList<String>();
    private ArrayAdapter<String> audioAdapter;
    private MediaPlayer player;
    private boolean prepared;
    private boolean userSeeking;
    private int audioIndex = -1;
    private TextView nowPlaying;
    private Icon btnPlay;
    private SeekBar seek, volSeek;
    private EditText urlBox;

    // images
    private final List<File> imageFiles = new ArrayList<File>();
    private final List<String> imageNames = new ArrayList<String>();
    private ArrayAdapter<String> imageAdapter;
    private ListView imageList;
    private FrameLayout imageLayer;
    private ZoomImageView zoom;
    private TextView imageTitle;
    private int imageIndex = -1;
    private Bitmap currentBitmap;

    // video
    private final List<File> videoFiles = new ArrayList<File>();
    private final List<String> videoNames = new ArrayList<String>();
    private ArrayAdapter<String> videoAdapter;
    private FrameLayout videoLayer;
    private TextureView videoTexture;
    private Surface vSurface;
    private MediaPlayer vPlayer;
    private boolean vPrepared;
    private boolean userSeekingV;
    private int vIndex = -1;
    private int pendingVideo = -1;
    private int vW, vH;
    private TextView videoTitle, vTime;
    private Icon vPlay;
    private SeekBar vSeek;
    private LinearLayout videoNav, videoCtl;
    private final Runnable hideBars = new Runnable() {
        @Override public void run() { setVideoBars(false); }
    };

    private MediaOverlay(Activity a) {
        act = a;
        prefs = a.getSharedPreferences("levimedia", Context.MODE_PRIVATE);
        density = a.getResources().getDisplayMetrics().density;
    }

    private int dp(int v) { return Math.round(v * density); }
    private int screenW() { return act.getResources().getDisplayMetrics().widthPixels; }
    private int screenH() { return act.getResources().getDisplayMetrics().heightPixels; }

    private TextView button(String label) {
        TextView t = new TextView(act);
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        t.setMinWidth(dp(40));
        t.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        t.setPadding(dp(8), 0, dp(8), 0);
        return t;
    }

    private Icon iconButton(int type) {
        Icon i = new Icon(act, type);
        i.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        return i;
    }

    private void setPlayIcon(Icon v, boolean playing) {
        v.setType(playing ? Icon.PAUSE : Icon.PLAY);
    }

    private EditText input(String hint) {
        EditText e = new EditText(act);
        e.setSingleLine(true);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        e.setTextColor(Color.WHITE);
        e.setHint(hint);
        e.setHintTextColor(0xFF888888);
        e.setBackgroundColor(0xFF3A3A3A);
        e.setPadding(dp(8), 0, dp(8), 0);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        e.setImeOptions(EditorInfo.IME_ACTION_GO
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        return e;
    }

    private ArrayAdapter<String> adapterFor(List<String> names) {
        return new ArrayAdapter<String>(act, android.R.layout.simple_list_item_1, names) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView t = (TextView) super.getView(position, convertView, parent);
                t.setTextColor(Color.WHITE);
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                t.setSingleLine(true);
                t.setEllipsize(TextUtils.TruncateAt.END);
                return t;
            }
        };
    }

    // ------------------------------------------------------------------ build

    private void build() {
        ViewGroup content = (ViewGroup) act.findViewById(android.R.id.content);
        int sw = screenW(), sh = screenH();

        pw = prefs.getInt("w", Math.min((int) (sw * 0.6f), dp(440)));
        ph = prefs.getInt("h", Math.min((int) (sh * 0.75f), dp(340)));
        px = prefs.getInt("x", (sw - pw) / 2);
        py = prefs.getInt("y", dp(30));
        fx = prefs.getInt("fx", dp(8));
        fy = prefs.getInt("fy", dp(180));
        visible = prefs.getBoolean("visible", false);

        File ext = act.getExternalFilesDir(null);
        File def = ext != null ? new File(ext, "media") : new File("/sdcard/Music");
        try { def.mkdirs(); } catch (Throwable ignored) { }
        String folder = prefs.getString("folder", def.getAbsolutePath());

        // ---- panel ----
        panel = new FrameLayout(act);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF1E1E1E);
        bg.setCornerRadius(dp(8));
        bg.setStroke(dp(1), 0xFF555555);
        panel.setBackground(bg);
        panel.setClickable(true);
        panel.setElevation(dp(8));

        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        panel.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        glow = new Glow(act, density);
        panel.addView(glow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- top bar ----
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xFF2B2B2B);
        col.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));

        Icon grip = iconButton(Icon.GRIP);
        tabAudio = button("Audio");
        tabVideo = button("Video");
        tabImages = button("Images");
        tabAudio.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tabVideo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tabImages.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        Icon hide = iconButton(Icon.CLOSE);
        bar.addView(grip);
        bar.addView(tabAudio);
        bar.addView(tabVideo);
        bar.addView(tabImages);
        bar.addView(new View(act), new LinearLayout.LayoutParams(0, 1, 1f));
        bar.addView(hide);

        // ---- folder row ----
        LinearLayout folderRow = new LinearLayout(act);
        folderRow.setOrientation(LinearLayout.HORIZONTAL);
        folderRow.setGravity(Gravity.CENTER_VERTICAL);
        folderRow.setPadding(dp(4), dp(2), dp(4), dp(2));
        col.addView(folderRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38)));
        folderBox = input("Folder path");
        folderBox.setText(folder);
        Icon scanBtn = iconButton(Icon.REFRESH);
        folderRow.addView(folderBox, new LinearLayout.LayoutParams(0, dp(32), 1f));
        folderRow.addView(scanBtn);

        status = new TextView(act);
        status.setTextColor(0xFF9E9E9E);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        status.setPadding(dp(8), 0, dp(8), dp(2));
        col.addView(status);

        // ---- content ----
        FrameLayout body = new FrameLayout(act);
        col.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        buildAudioPane();
        buildImagePane();
        buildVideoPane();
        body.addView(audioPane, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        body.addView(imagePane, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        body.addView(videoPane, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- resize handle ----
        Icon handle = new Icon(act, Icon.RESIZE);
        GradientDrawable hbg = new GradientDrawable();
        hbg.setColor(0x88000000);
        hbg.setCornerRadius(dp(6));
        handle.setBackground(hbg);
        panel.addView(handle, new FrameLayout.LayoutParams(dp(32), dp(32), Gravity.BOTTOM | Gravity.END));

        // ---- clicks ----
        tabAudio.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showTab(0); }
        });
        tabImages.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showTab(1); }
        });
        tabVideo.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showTab(2); }
        });
        hide.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setVisible(false); }
        });
        scanBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { scan(); hideKeyboard(); }
        });
        folderBox.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent ev) {
                scan();
                hideKeyboard();
                return true;
            }
        });

        // drag to move
        grip.setOnTouchListener(new View.OnTouchListener() {
            float ox, oy;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        ox = px - e.getRawX();
                        oy = py - e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        px = (int) (e.getRawX() + ox);
                        py = (int) (e.getRawY() + oy);
                        applyPanel();
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        save();
                        return true;
                }
                return false;
            }
        });

        // drag to resize
        handle.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy;
            int w0, h0;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = e.getRawX();
                        sy = e.getRawY();
                        w0 = pw;
                        h0 = ph;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        pw = w0 + (int) (e.getRawX() - sx);
                        ph = h0 + (int) (e.getRawY() - sy);
                        applyPanel();
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        save();
                        return true;
                }
                return false;
            }
        });

        // ---- floating button ----
        fab = new Icon(act, Icon.MEDIA);
        fab.setRing(true);
        fab.setTint(Color.BLACK);
        GradientDrawable fbg = new GradientDrawable();
        fbg.setShape(GradientDrawable.OVAL);
        fbg.setColor(0xFFFFFFFF);
        fbg.setStroke(dp(1), 0x33000000);
        fab.setBackground(fbg);
        fab.setElevation(dp(10));
        fab.setOnTouchListener(new View.OnTouchListener() {
            float ox, oy;
            boolean moved;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        ox = fx - e.getRawX();
                        oy = fy - e.getRawY();
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float nx = e.getRawX() + ox, ny = e.getRawY() + oy;
                        if (!moved && Math.abs(nx - fx) + Math.abs(ny - fy) > dp(6)) moved = true;
                        if (moved) {
                            fx = (int) nx;
                            fy = (int) ny;
                            applyFab();
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) setVisible(!visible); else save();
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        save();
                        return true;
                }
                return false;
            }
        });

        content.addView(panel, new FrameLayout.LayoutParams(pw, ph));
        content.addView(fab, new FrameLayout.LayoutParams(dp(44), dp(44)));
        applyPanel();
        applyFab();
        panel.setVisibility(visible ? View.VISIBLE : View.GONE);
        showTab(prefs.getInt("tab", 0));
        scan();
        startTicker();
    }

    private void buildAudioPane() {
        audioPane = new LinearLayout(act);
        audioPane.setOrientation(LinearLayout.VERTICAL);

        ListView list = new ListView(act);
        audioAdapter = adapterFor(audioNames);
        list.setAdapter(audioAdapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                playIndex(position);
            }
        });
        audioPane.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout controls = new LinearLayout(act);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setBackgroundColor(0xFF262626);
        controls.setPadding(dp(6), dp(4), dp(6), dp(4));
        audioPane.addView(controls, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        nowPlaying = new TextView(act);
        nowPlaying.setText("Nothing playing");
        nowPlaying.setTextColor(Color.WHITE);
        nowPlaying.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        nowPlaying.setSingleLine(true);
        nowPlaying.setEllipsize(TextUtils.TruncateAt.END);
        controls.addView(nowPlaying);

        seek = new SeekBar(act);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser && player != null && prepared) player.seekTo(p);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { userSeeking = true; }
            @Override public void onStopTrackingTouch(SeekBar s) { userSeeking = false; }
        });
        controls.addView(seek);

        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        controls.addView(row);

        Icon prev = iconButton(Icon.PREV);
        btnPlay = iconButton(Icon.PLAY);
        Icon next = iconButton(Icon.NEXT);
        Icon volLabel = iconButton(Icon.VOL);
        volSeek = new SeekBar(act);
        volSeek.setMax(100);
        volSeek.setProgress(prefs.getInt("vol", 70));
        volSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) { applyVolume(); }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { save(); }
        });
        row.addView(prev);
        row.addView(btnPlay);
        row.addView(next);
        row.addView(volLabel);
        row.addView(volSeek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        prev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { stepAudio(-1); }
        });
        next.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { stepAudio(1); }
        });
        btnPlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { togglePlay(); }
        });

        LinearLayout urlRow = new LinearLayout(act);
        urlRow.setOrientation(LinearLayout.HORIZONTAL);
        urlRow.setGravity(Gravity.CENTER_VERTICAL);
        controls.addView(urlRow);
        urlBox = input("Audio URL (.mp3 / .ogg ...)");
        Icon urlGo = iconButton(Icon.GO);
        urlRow.addView(urlBox, new LinearLayout.LayoutParams(0, dp(32), 1f));
        urlRow.addView(urlGo);
        urlGo.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { playUrl(); }
        });
        urlBox.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent ev) {
                playUrl();
                return true;
            }
        });
    }

    private void buildImagePane() {
        imagePane = new FrameLayout(act);

        imageList = new ListView(act);
        imageAdapter = adapterFor(imageNames);
        imageList.setAdapter(imageAdapter);
        imageList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                showImage(position);
            }
        });
        imagePane.addView(imageList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        imageLayer = new FrameLayout(act);
        imageLayer.setBackgroundColor(0xFF000000);
        imageLayer.setVisibility(View.GONE);
        imageLayer.setClickable(true);
        zoom = new ZoomImageView(act);
        imageLayer.addView(zoom, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout nav = new LinearLayout(act);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.setBackgroundColor(0xAA000000);
        Icon prev = iconButton(Icon.PREV);
        Icon next = iconButton(Icon.NEXT);
        Icon back = iconButton(Icon.LIST);
        imageTitle = new TextView(act);
        imageTitle.setTextColor(Color.WHITE);
        imageTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        imageTitle.setSingleLine(true);
        imageTitle.setEllipsize(TextUtils.TruncateAt.END);
        imageTitle.setGravity(Gravity.CENTER);
        nav.addView(prev);
        nav.addView(imageTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        nav.addView(next);
        nav.addView(back);
        imageLayer.addView(nav, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40), Gravity.TOP));
        imagePane.addView(imageLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        prev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { stepImage(-1); }
        });
        next.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { stepImage(1); }
        });
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closeImage(); }
        });
    }

    // ------------------------------------------------------------------ window helpers

    private void applyPanel() {
        int sw = screenW(), sh = screenH();
        pw = Math.max(dp(300), Math.min(pw, sw));
        ph = Math.max(dp(240), Math.min(ph, sh));
        px = Math.max(0, Math.min(px, sw - pw));
        py = Math.max(0, Math.min(py, sh - ph));
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) panel.getLayoutParams();
        lp.width = pw;
        lp.height = ph;
        lp.leftMargin = px;
        lp.topMargin = py;
        lp.gravity = Gravity.TOP | Gravity.START;
        panel.setLayoutParams(lp);
    }

    private void applyFab() {
        int size = dp(44);
        fx = Math.max(0, Math.min(fx, screenW() - size));
        fy = Math.max(0, Math.min(fy, screenH() - size));
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) fab.getLayoutParams();
        lp.leftMargin = fx;
        lp.topMargin = fy;
        lp.gravity = Gravity.TOP | Gravity.START;
        fab.setLayoutParams(lp);
    }

    private void setVisible(boolean v) {
        visible = v;
        panel.setVisibility(v ? View.VISIBLE : View.GONE);
        if (v) {
            applyPanel();
        } else {
            closeVideo();
            hideKeyboard();
        }
        save();
    }

    private void showTab(int tab) {
        audioPane.setVisibility(tab == 0 ? View.VISIBLE : View.GONE);
        imagePane.setVisibility(tab == 1 ? View.VISIBLE : View.GONE);
        videoPane.setVisibility(tab == 2 ? View.VISIBLE : View.GONE);
        tabAudio.setBackgroundColor(tab == 0 ? 0xFF8E44AD : Color.TRANSPARENT);
        tabImages.setBackgroundColor(tab == 1 ? 0xFF8E44AD : Color.TRANSPARENT);
        tabVideo.setBackgroundColor(tab == 2 ? 0xFF8E44AD : Color.TRANSPARENT);
        if (tab != 1) closeImage();
        if (tab != 2) closeVideo();
        prefs.edit().putInt("tab", tab).apply();
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(folderBox.getWindowToken(), 0);
    }

    private void save() {
        prefs.edit()
                .putInt("x", px).putInt("y", py).putInt("w", pw).putInt("h", ph)
                .putInt("fx", fx).putInt("fy", fy)
                .putBoolean("visible", visible)
                .putInt("vol", volSeek != null ? volSeek.getProgress() : 70)
                .putString("folder", folderBox.getText().toString().trim())
                .apply();
    }

    // ------------------------------------------------------------------ scanning

    private static boolean hasExt(String name, String[] exts) {
        String n = name.toLowerCase(Locale.ROOT);
        for (String e : exts) if (n.endsWith("." + e)) return true;
        return false;
    }

    private void collect(File dir, int depth) {
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            if (audioFiles.size() + imageFiles.size() + videoFiles.size() >= MAX_FILES) return;
            if (f.isDirectory()) {
                if (depth < 2) collect(f, depth + 1);
            } else if (hasExt(f.getName(), AUDIO_EXT)) {
                audioFiles.add(f);
            } else if (hasExt(f.getName(), IMAGE_EXT)) {
                imageFiles.add(f);
            } else if (hasExt(f.getName(), VIDEO_EXT)) {
                videoFiles.add(f);
            }
        }
    }

    private void scan() {
        audioFiles.clear();
        imageFiles.clear();
        videoFiles.clear();
        File dir = new File(folderBox.getText().toString().trim());
        boolean readable = dir.isDirectory() && dir.canRead() && dir.listFiles() != null;
        if (readable) {
            try { collect(dir, 0); } catch (Throwable ignored) { }
        }
        Comparator<File> byName = new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        };
        Collections.sort(audioFiles, byName);
        Collections.sort(imageFiles, byName);
        Collections.sort(videoFiles, byName);
        audioNames.clear();
        for (File f : audioFiles) audioNames.add(f.getName());
        imageNames.clear();
        for (File f : imageFiles) imageNames.add(f.getName());
        audioAdapter.notifyDataSetChanged();
        videoNames.clear();
        for (File f : videoFiles) videoNames.add(f.getName());
        imageAdapter.notifyDataSetChanged();
        videoAdapter.notifyDataSetChanged();
        audioIndex = -1;
        if (!readable) {
            status.setText("Cannot read this folder (wrong path or no permission).");
        } else if (audioFiles.isEmpty() && imageFiles.isEmpty() && videoFiles.isEmpty()) {
            status.setText("Folder is empty. Put audio, video or image files in it, then tap Scan.");
        } else {
            status.setText(audioFiles.size() + " audio, " + videoFiles.size() + " video, " + imageFiles.size() + " images");
        }
        save();
    }

    // ------------------------------------------------------------------ audio

    private void applyVolume() {
        float v = volSeek.getProgress() / 100f;
        if (player != null && prepared) {
            try { player.setVolume(v, v); } catch (Throwable ignored) { }
        }
        if (vPlayer != null && vPrepared) {
            try { vPlayer.setVolume(v, v); } catch (Throwable ignored) { }
        }
    }

    private void releasePlayer() {
        if (player != null) {
            try { player.release(); } catch (Throwable ignored) { }
            player = null;
        }
        prepared = false;
    }

    private void playSource(String source, String title) {
        pauseVideo();
        releasePlayer();
        nowPlaying.setText("Loading: " + title);
        setPlayIcon(btnPlay, false);
        try {
            final MediaPlayer mp = new MediaPlayer();
            player = mp;
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build());
            mp.setDataSource(source);
            final String shown = title;
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer m) {
                    if (m != player) return;
                    prepared = true;
                    seek.setMax(Math.max(1, m.getDuration()));
                    applyVolume();
                    m.start();
                    nowPlaying.setText(shown);
                    setPlayIcon(btnPlay, true);
                    updateFab();
                }
            });
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer m) {
                    if (m != player) return;
                    if (!audioFiles.isEmpty() && audioIndex >= 0) stepAudio(1);
                    else { setPlayIcon(btnPlay, false); updateFab(); }
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer m, int what, int extra) {
                    nowPlaying.setText("Cannot play this file");
                    setPlayIcon(btnPlay, false);
                    prepared = false;
                    updateFab();
                    return true;
                }
            });
            mp.prepareAsync();
        } catch (Throwable t) {
            nowPlaying.setText("Cannot play this file");
            releasePlayer();
            updateFab();
        }
    }

    private void playIndex(int i) {
        if (i < 0 || i >= audioFiles.size()) return;
        audioIndex = i;
        File f = audioFiles.get(i);
        playSource(f.getAbsolutePath(), f.getName());
    }

    private void stepAudio(int dir) {
        if (audioFiles.isEmpty()) return;
        int n = audioFiles.size();
        int i = audioIndex < 0 ? 0 : (audioIndex + dir + n) % n;
        playIndex(i);
    }

    private void togglePlay() {
        if (player == null) {
            if (!audioFiles.isEmpty()) playIndex(Math.max(0, audioIndex));
            return;
        }
        if (!prepared) return;
        try {
            if (player.isPlaying()) {
                player.pause();
                setPlayIcon(btnPlay, false);
            } else {
                pauseVideo();
                player.start();
                setPlayIcon(btnPlay, true);
            }
        } catch (Throwable ignored) { }
        updateFab();
    }

    private void playUrl() {
        String u = urlBox.getText().toString().trim();
        if (u.isEmpty()) return;
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://" + u;
        audioIndex = -1;
        playSource(u, u);
        hideKeyboard();
    }

    private void updateFab() {
        boolean audioOn = false, videoOn = false;
        try { audioOn = player != null && prepared && player.isPlaying(); } catch (Throwable ignored) { }
        try { videoOn = vPlayer != null && vPrepared && vPlayer.isPlaying(); } catch (Throwable ignored) { }
        boolean playing = audioOn || videoOn;
        fab.setType(audioOn ? Icon.EQ : Icon.MEDIA);
        // the outline only animates while something plays, so idle costs no battery
        fab.setAnimating(playing);
        glow.setAnimating(playing && visible);
    }

    private void startTicker() {
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    if (player != null && prepared && !userSeeking) {
                        seek.setProgress(player.getCurrentPosition());
                    }
                    if (vPlayer != null && vPrepared && !userSeekingV) {
                        int pos = vPlayer.getCurrentPosition();
                        vSeek.setProgress(pos);
                        vTime.setText(fmt(pos) + " / " + fmt(vPlayer.getDuration()));
                    }
                    updateFab();
                } catch (Throwable ignored) { }
                handler.postDelayed(this, 500);
            }
        }, 500);
    }

    // ------------------------------------------------------------------ images

    private void showImage(int i) {
        if (i < 0 || i >= imageFiles.size()) return;
        imageIndex = i;
        File f = imageFiles.get(i);
        imageTitle.setText(f.getName() + "  (" + (i + 1) + "/" + imageFiles.size() + ")");
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int sample = 1;
            while (o.outWidth / sample > 2048 || o.outHeight / sample > 2048) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            Bitmap bmp = BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
            if (bmp == null) {
                imageTitle.setText("Cannot open " + f.getName());
            } else {
                zoom.setImageBitmap(bmp);
                zoom.fit();
                if (currentBitmap != null && currentBitmap != bmp) currentBitmap.recycle();
                currentBitmap = bmp;
            }
        } catch (Throwable t) {
            imageTitle.setText("Cannot open " + f.getName());
        }
        imageLayer.setVisibility(View.VISIBLE);
    }

    private void stepImage(int dir) {
        if (imageFiles.isEmpty()) return;
        int n = imageFiles.size();
        showImage((imageIndex + dir + n) % n);
    }

    private void closeImage() {
        if (imageLayer != null) imageLayer.setVisibility(View.GONE);
    }

    // ------------------------------------------------------------------ video

    private static String fmt(int ms) {
        int sec = Math.max(0, ms / 1000);
        return (sec / 60) + ":" + (sec % 60 < 10 ? "0" : "") + (sec % 60);
    }

    private void buildVideoPane() {
        videoPane = new FrameLayout(act);

        ListView list = new ListView(act);
        videoAdapter = adapterFor(videoNames);
        list.setAdapter(videoAdapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                showVideo(position);
            }
        });
        videoPane.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        videoLayer = new FrameLayout(act);
        videoLayer.setBackgroundColor(0xFF000000);
        videoLayer.setVisibility(View.GONE);
        videoLayer.setClickable(true);

        videoTexture = new TextureView(act);
        videoTexture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                vSurface = new Surface(st);
                if (pendingVideo >= 0) {
                    int i = pendingVideo;
                    pendingVideo = -1;
                    startVideo(i);
                }
            }
            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) { fitVideo(); }
            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                releaseVideoPlayer();
                if (vSurface != null) {
                    vSurface.release();
                    vSurface = null;
                }
                return true;
            }
            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture st) { }
        });
        videoLayer.addView(videoTexture, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // tap the video to show or hide the title bar and the controls
        videoTexture.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (videoNav.getVisibility() == View.VISIBLE) {
                    handler.removeCallbacks(hideBars);
                    setVideoBars(false);
                } else {
                    showVideoBars();
                }
            }
        });

        // top bar: previous, title, next, back to list
        LinearLayout nav = new LinearLayout(act);
        videoNav = nav;
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.setBackgroundColor(0xAA000000);
        Icon prev = iconButton(Icon.PREV);
        Icon next = iconButton(Icon.NEXT);
        Icon back = iconButton(Icon.LIST);
        videoTitle = new TextView(act);
        videoTitle.setTextColor(Color.WHITE);
        videoTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        videoTitle.setSingleLine(true);
        videoTitle.setEllipsize(TextUtils.TruncateAt.END);
        videoTitle.setGravity(Gravity.CENTER);
        nav.addView(prev);
        nav.addView(videoTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        nav.addView(next);
        nav.addView(back);
        videoLayer.addView(nav, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40), Gravity.TOP));

        // bottom bar: play/pause, seek, time
        LinearLayout ctl = new LinearLayout(act);
        videoCtl = ctl;
        ctl.setOrientation(LinearLayout.HORIZONTAL);
        ctl.setGravity(Gravity.CENTER_VERTICAL);
        ctl.setBackgroundColor(0xAA000000);
        vPlay = iconButton(Icon.PLAY);
        vSeek = new SeekBar(act);
        vTime = new TextView(act);
        vTime.setTextColor(Color.WHITE);
        vTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        vTime.setText("0:00 / 0:00");
        vTime.setPadding(dp(4), 0, dp(36), 0);
        ctl.addView(vPlay);
        ctl.addView(vSeek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ctl.addView(vTime);
        videoLayer.addView(ctl, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40), Gravity.BOTTOM));

        videoPane.addView(videoLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        vSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (fromUser && vPlayer != null && vPrepared) vPlayer.seekTo(p);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {
                userSeekingV = true;
                handler.removeCallbacks(hideBars);
            }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                userSeekingV = false;
                showVideoBars();
            }
        });
        vPlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleVideo(); }
        });
        prev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { stepVideo(-1); }
        });
        next.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { stepVideo(1); }
        });
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closeVideo(); }
        });
    }

    private void showVideo(int i) {
        if (i < 0 || i >= videoFiles.size()) return;
        vIndex = i;
        videoLayer.setVisibility(View.VISIBLE);
        if (vSurface != null) {
            startVideo(i);
        } else {
            pendingVideo = i; // starts as soon as the texture is ready
        }
    }

    private void startVideo(int i) {
        if (i < 0 || i >= videoFiles.size() || vSurface == null) return;
        pauseAudio();
        releaseVideoPlayer();
        handler.removeCallbacks(hideBars);
        setVideoBars(true);
        vIndex = i;
        File f = videoFiles.get(i);
        videoTitle.setText(f.getName() + "  (" + (i + 1) + "/" + videoFiles.size() + ")");
        setPlayIcon(vPlay, false);
        vSeek.setProgress(0);
        vW = 0;
        vH = 0;
        try {
            final MediaPlayer mp = new MediaPlayer();
            vPlayer = mp;
            mp.setSurface(vSurface);
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build());
            mp.setDataSource(f.getAbsolutePath());
            mp.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
                @Override
                public void onVideoSizeChanged(MediaPlayer m, int w, int h) {
                    vW = w;
                    vH = h;
                    fitVideo();
                }
            });
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer m) {
                    if (m != vPlayer) return;
                    vPrepared = true;
                    vSeek.setMax(Math.max(1, m.getDuration()));
                    vW = m.getVideoWidth();
                    vH = m.getVideoHeight();
                    fitVideo();
                    applyVolume();
                    m.start();
                    setPlayIcon(vPlay, true);
                    showVideoBars();
                }
            });
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer m) {
                    if (m != vPlayer) return;
                    if (videoFiles.size() > 1) stepVideo(1);
                    else {
                        setPlayIcon(vPlay, false);
                        showVideoBars();
                    }
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer m, int what, int extra) {
                    videoTitle.setText("Cannot play this video");
                    setPlayIcon(vPlay, false);
                    vPrepared = false;
                    return true;
                }
            });
            mp.prepareAsync();
        } catch (Throwable t) {
            videoTitle.setText("Cannot play this video");
            releaseVideoPlayer();
        }
    }

    private void stepVideo(int dir) {
        if (videoFiles.isEmpty()) return;
        int n = videoFiles.size();
        int i = vIndex < 0 ? 0 : (vIndex + dir + n) % n;
        showVideo(i);
    }

    private void toggleVideo() {
        if (vPlayer == null) {
            if (vIndex >= 0) showVideo(vIndex);
            return;
        }
        if (!vPrepared) return;
        try {
            if (vPlayer.isPlaying()) {
                vPlayer.pause();
                setPlayIcon(vPlay, false);
            } else {
                pauseAudio();
                vPlayer.start();
                setPlayIcon(vPlay, true);
            }
        } catch (Throwable ignored) { }
        showVideoBars();
    }

    private void setVideoBars(boolean show) {
        int vis = show ? View.VISIBLE : View.GONE;
        if (videoNav != null) videoNav.setVisibility(vis);
        if (videoCtl != null) videoCtl.setVisibility(vis);
    }

    /** Shows the title bar and controls, and hides them again after a moment while the video plays. */
    private void showVideoBars() {
        setVideoBars(true);
        handler.removeCallbacks(hideBars);
        try {
            if (vPlayer != null && vPrepared && vPlayer.isPlaying()) handler.postDelayed(hideBars, 2500);
        } catch (Throwable ignored) { }
    }

    private void pauseVideo() {
        try {
            if (vPlayer != null && vPrepared && vPlayer.isPlaying()) {
                vPlayer.pause();
                setPlayIcon(vPlay, false);
            }
        } catch (Throwable ignored) { }
    }

    private void pauseAudio() {
        try {
            if (player != null && prepared && player.isPlaying()) {
                player.pause();
                setPlayIcon(btnPlay, false);
                updateFab();
            }
        } catch (Throwable ignored) { }
    }

    private void releaseVideoPlayer() {
        if (vPlayer != null) {
            try { vPlayer.release(); } catch (Throwable ignored) { }
            vPlayer = null;
        }
        vPrepared = false;
    }

    private void closeVideo() {
        pendingVideo = -1;
        handler.removeCallbacks(hideBars);
        setVideoBars(true);
        releaseVideoPlayer();
        if (videoLayer != null) videoLayer.setVisibility(View.GONE);
    }

    /** Keeps the video's aspect ratio inside the TextureView. */
    private void fitVideo() {
        if (videoTexture == null || vW <= 0 || vH <= 0) return;
        float vw = videoTexture.getWidth(), vh = videoTexture.getHeight();
        if (vw <= 0 || vh <= 0) return;
        float scale = Math.min(vw / vW, vh / vH);
        float sx = scale * vW / vw;
        float sy = scale * vH / vh;
        Matrix mt = new Matrix();
        mt.setScale(sx, sy, vw / 2f, vh / 2f);
        videoTexture.setTransform(mt);
    }

    /** Small vector icons drawn with Canvas, so they look the same on every phone. */
    private static final class Icon extends View {
        static final int GRIP = 0, PREV = 1, NEXT = 2, PLAY = 3, PAUSE = 4, CLOSE = 5, RESIZE = 6,
                REFRESH = 7, LIST = 8, GO = 9, VOL = 10, MEDIA = 11, NOTE = 12, EQ = 13;

        private int type;
        private int tint = Color.WHITE;
        private boolean ring, animating;
        private float angle;
        private Shader sweep;
        private final Matrix sweepMatrix = new Matrix();
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rect = new RectF();

        Icon(Context c, int type) {
            super(c);
            this.type = type;
            setClickable(true);
        }

        void setTint(int color) {
            tint = color;
            invalidate();
        }

        void setRing(boolean r) {
            ring = r;
            invalidate();
        }

        void setAnimating(boolean a) {
            if (a == animating) return;
            animating = a;
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            sweep = new SweepGradient(w / 2f, h / 2f,
                    new int[] {0xFF8E44AD, 0xFF3498DB, 0xFF1ABC9C, 0xFFF39C12, 0xFF8E44AD}, null);
        }

        private void drawRing(Canvas c, float w, float h) {
            float d = getResources().getDisplayMetrics().density;
            float width = (animating ? 2.5f : 1.5f) * d;
            float r = Math.min(w, h) / 2f - width / 2f - 0.5f * d;
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(width);
            if (animating && sweep != null) {
                angle = (angle + 6f) % 360f;
                sweepMatrix.setRotate(angle, w / 2f, h / 2f);
                sweep.setLocalMatrix(sweepMatrix);
                ringPaint.setShader(sweep);
            } else {
                ringPaint.setShader(null);
                ringPaint.setColor((tint & 0x00FFFFFF) == 0 ? 0x33000000 : 0x66FFFFFF);
            }
            c.drawCircle(w / 2f, h / 2f, r, ringPaint);
        }

        void setType(int t) {
            if (t != type) {
                type = t;
                invalidate();
            }
        }

        @Override
        protected void drawableStateChanged() {
            super.drawableStateChanged();
            invalidate();
        }

        private void line(Canvas c, float x1, float y1, float x2, float y2) {
            c.drawLine(x1, y1, x2, y2, p);
        }

        private void triangle(Canvas c, float x1, float y1, float x2, float y2, float x3, float y3) {
            path.reset();
            path.moveTo(x1, y1);
            path.lineTo(x2, y2);
            path.lineTo(x3, y3);
            path.close();
            p.setStyle(Paint.Style.FILL);
            c.drawPath(path, p);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float size = Math.min(w, h);
            if (size <= 0) return;
            if (ring) drawRing(c, w, h);
            c.save();
            c.translate((w - size) / 2f, (h - size) / 2f);
            c.scale(size / 24f, size / 24f);

            p.setColor(tint);
            p.setAlpha(isPressed() ? 110 : 255);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeWidth(2f);
            p.setStyle(Paint.Style.STROKE);

            switch (type) {
                case GRIP:
                    line(c, 6, 8, 18, 8);
                    line(c, 6, 12, 18, 12);
                    line(c, 6, 16, 18, 16);
                    break;
                case PREV:
                    line(c, 7, 7, 7, 17);
                    triangle(c, 18, 7, 18, 17, 9.5f, 12);
                    break;
                case NEXT:
                    line(c, 17, 7, 17, 17);
                    triangle(c, 6, 7, 6, 17, 14.5f, 12);
                    break;
                case PLAY:
                    triangle(c, 8, 6, 8, 18, 18.5f, 12);
                    break;
                case PAUSE:
                    p.setStyle(Paint.Style.FILL);
                    rect.set(7.5f, 6, 10.5f, 18);
                    c.drawRoundRect(rect, 1, 1, p);
                    rect.set(13.5f, 6, 16.5f, 18);
                    c.drawRoundRect(rect, 1, 1, p);
                    break;
                case CLOSE:
                    p.setStrokeWidth(2.4f);
                    line(c, 7, 7, 17, 17);
                    line(c, 17, 7, 7, 17);
                    break;
                case RESIZE:
                    p.setStrokeWidth(1.8f);
                    line(c, 18, 9, 9, 18);
                    line(c, 18, 13, 13, 18);
                    line(c, 18, 17, 17, 18);
                    break;
                case REFRESH:
                    rect.set(6, 6, 18, 18);
                    c.drawArc(rect, 40, 280, false, p);
                    triangle(c, 18.5f, 10.4f, 18.6f, 6.5f, 14.6f, 9.8f);
                    break;
                case LIST:
                    p.setStrokeWidth(2f);
                    line(c, 10.5f, 8, 19, 8);
                    line(c, 10.5f, 12, 19, 12);
                    line(c, 10.5f, 16, 19, 16);
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(6.5f, 8, 1.3f, p);
                    c.drawCircle(6.5f, 12, 1.3f, p);
                    c.drawCircle(6.5f, 16, 1.3f, p);
                    break;
                case GO:
                    line(c, 6, 12, 18, 12);
                    line(c, 13, 7, 18, 12);
                    line(c, 13, 17, 18, 12);
                    break;
                case VOL:
                    path.reset();
                    path.moveTo(5, 10);
                    path.lineTo(8.5f, 10);
                    path.lineTo(12.5f, 6.5f);
                    path.lineTo(12.5f, 17.5f);
                    path.lineTo(8.5f, 14);
                    path.lineTo(5, 14);
                    path.close();
                    p.setStyle(Paint.Style.FILL);
                    c.drawPath(path, p);
                    p.setStyle(Paint.Style.STROKE);
                    rect.set(9, 8, 19, 16);
                    c.drawArc(rect, -55, 110, false, p);
                    break;
                case MEDIA:
                    p.setStrokeWidth(1.8f);
                    rect.set(5, 6.5f, 19, 17.5f);
                    c.drawRoundRect(rect, 2.5f, 2.5f, p);
                    triangle(c, 10.5f, 9.2f, 10.5f, 14.8f, 15, 12);
                    break;
                case NOTE:
                    p.setStyle(Paint.Style.FILL);
                    rect.set(6.4f, 14.5f, 11.6f, 18.5f);
                    c.drawOval(rect, p);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(2f);
                    line(c, 11.5f, 16.5f, 11.5f, 6);
                    line(c, 11.5f, 6, 17.5f, 8.5f);
                    break;
                case EQ: {
                    // four bouncing bars, like a music equalizer
                    p.setStyle(Paint.Style.FILL);
                    double t = System.nanoTime() / 1.0e9;
                    for (int i = 0; i < 4; i++) {
                        double wave = 0.5 + 0.5 * Math.sin(t * (4.0 + i * 1.7) + i * 1.9);
                        float bh = 3f + 10f * (float) wave;
                        float bx = 5.4f + i * 3.7f;
                        rect.set(bx, 18f - bh, bx + 2.3f, 18f);
                        c.drawRoundRect(rect, 1.1f, 1.1f, p);
                    }
                    break;
                }
                default:
                    break;
            }
            c.restore();
            if ((ring && animating) || type == EQ) postInvalidateDelayed(33);
        }
    }

    /** Animated rounded outline drawn over the window while media plays. */
    private static final class Glow extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final Matrix mx = new Matrix();
        private final float stroke, radius;
        private Shader sweep;
        private float angle;
        private boolean animating;

        Glow(Context c, float density) {
            super(c);
            stroke = 2.5f * density;
            radius = 8f * density;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(stroke);
            setClickable(false);
            setFocusable(false);
        }

        void setAnimating(boolean a) {
            if (a == animating) return;
            animating = a;
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            sweep = new SweepGradient(w / 2f, h / 2f,
                    new int[] {0xFF8E44AD, 0xFF3498DB, 0xFF1ABC9C, 0xFFF39C12, 0xFF8E44AD}, null);
        }

        @Override
        protected void onDraw(Canvas c) {
            if (!animating || sweep == null) return;
            angle = (angle + 6f) % 360f;
            mx.setRotate(angle, getWidth() / 2f, getHeight() / 2f);
            sweep.setLocalMatrix(mx);
            p.setShader(sweep);
            float half = stroke / 2f;
            r.set(half, half, getWidth() - half, getHeight() - half);
            c.drawRoundRect(r, radius, radius, p);
            postInvalidateDelayed(33);
        }
    }

    /** ImageView with pinch zoom, drag and double-tap to fit. */
    private static final class ZoomImageView extends ImageView {
        private final Matrix m = new Matrix();
        private final ScaleGestureDetector scaleDetector;
        private final GestureDetector tapDetector;
        private float lastX, lastY;

        ZoomImageView(Context c) {
            super(c);
            setScaleType(ScaleType.MATRIX);
            scaleDetector = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override
                public boolean onScale(ScaleGestureDetector d) {
                    float f = d.getScaleFactor();
                    m.postScale(f, f, d.getFocusX(), d.getFocusY());
                    setImageMatrix(m);
                    return true;
                }
            });
            tapDetector = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
                @Override
                public boolean onDoubleTap(MotionEvent e) {
                    fit();
                    return true;
                }
            });
        }

        void fit() {
            Drawable d = getDrawable();
            if (d == null || getWidth() == 0) return;
            float vw = getWidth(), vh = getHeight();
            float dw = d.getIntrinsicWidth(), dh = d.getIntrinsicHeight();
            if (dw <= 0 || dh <= 0) return;
            float s = Math.min(vw / dw, vh / dh);
            m.reset();
            m.postScale(s, s);
            m.postTranslate((vw - dw * s) / 2f, (vh - dh * s) / 2f);
            setImageMatrix(m);
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            fit();
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            tapDetector.onTouchEvent(e);
            scaleDetector.onTouchEvent(e);
            if (!scaleDetector.isInProgress() && e.getPointerCount() == 1) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        lastX = e.getX();
                        lastY = e.getY();
                        break;
                    case MotionEvent.ACTION_MOVE:
                        m.postTranslate(e.getX() - lastX, e.getY() - lastY);
                        lastX = e.getX();
                        lastY = e.getY();
                        setImageMatrix(m);
                        break;
                }
            } else if (e.getPointerCount() > 1) {
                lastX = e.getX();
                lastY = e.getY();
            }
            return true;
        }
    }
}
