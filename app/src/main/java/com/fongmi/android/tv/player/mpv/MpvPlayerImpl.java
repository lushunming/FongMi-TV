package com.fongmi.android.tv.player.mpv;

import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import androidx.media3.common.C;
import androidx.media3.ui.SubtitleView;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Drm;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.player.IPlayer;
import com.orhanobut.logger.Logger;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import dev.jdtech.mpv.MPVLib;

public class MpvPlayerImpl implements IPlayer, MPVLib.EventObserver {

    private static final String TAG = "MPVPlayer";

    private static final String PROP_TIME_POS = "time-pos";
    private static final String PROP_DURATION = "duration";
    private static final String PROP_PAUSE = "pause";
    private static final String PROP_PAUSED_FOR_CACHE = "paused-for-cache";
    private static final String PROP_EOF = "eof-reached";
    private static final String PROP_CORE_IDLE = "core-idle";
    private static final String PROP_WIDTH = "width";
    private static final String PROP_HEIGHT = "height";
    private static final String PROP_TRACK_LIST = "track-list";
    private static final String PROP_CACHE_DURATION = "demuxer-cache-duration";
    private static final String PROP_LIVE = "live";

    // libmpv error codes (see mpv/client.h)
    private static final int MPV_ERROR_LOADING_FAILED = -13;
    private static final int MPV_ERROR_AO_INIT_FAILED = -14;
    private static final int MPV_ERROR_VO_INIT_FAILED = -15;
    private static final int MPV_ERROR_UNKNOWN_FORMAT = -17;
    private static final int MPV_ERROR_UNSUPPORTED = -18;

    private IPlayer.Listener listener;
    private MPVLib mpv;
    private SurfaceView surfaceView;
    private ImageView artworkView;
    private SurfaceHolder.Callback surfaceCallback;
    private int decode;

    // Surface tracking
    private volatile boolean surfaceReady;
    private String pendingUrl;
    private List<Sub> pendingSubs;

    // Cached state from observeProperty callbacks (called on mpv's native thread)
    private volatile long position;
    private volatile long duration = -1;
    private volatile long buffered;
    private volatile int videoWidth;
    private volatile int videoHeight;
    private volatile boolean paused = true;
    private volatile boolean pausedForCache;
    private volatile boolean ended;
    private volatile boolean idle = true;
    private volatile boolean released;
    private volatile boolean live;
    private volatile String format;
    // last reported playing state, mirrors ExoPlayer semantics
    private volatile boolean playing;
    // guards early track-list notifications fired by observeProperty() before a file is loaded
    private volatile boolean fileLoaded;
    // tracks whether vo=gpu has been enabled for this instance (only enable once)
    private volatile boolean voEnabled;
    // last known surface size, used to detect a real resize (fullscreen, rotation)
    private volatile int lastWidth;
    private volatile int lastHeight;
    // debounced task that pushes the new surface size to mpv
    private final Runnable surfaceSizeTask = () -> applySurfaceSize(lastWidth, lastHeight);
    // last loaded url, used by prepare() to resume after stop()
    private volatile String lastUrl;
    // a load is in flight, prevents prepare() from loading the same file twice
    private volatile boolean loading;
    // seek requested before the file was loaded, applied once it is ready
    private volatile double pendingSeek = -1;
    // mirrors ExoPlayerImpl.initTrack: the track list is only reported once per player
    private volatile boolean initTrack;

    @Override
    public void init(ViewGroup container, int decode) {
        this.decode = decode;

        // 1. Create MPVLib instance via static factory
        mpv = MPVLib.create(container.getContext());
        Logger.t(TAG).d("MPVLib.create ok, decode=%d", decode);

        // 2. Set default options BEFORE init() — vo, gpu-context, hwdec must be pre-init
        applyDefaultOptions();

        // 3. Initialize mpv core
        mpv.init();
        Logger.t(TAG).d("mpv.init ok");

        // 4. Register observer after init so we receive events
        mpv.addObserver(this);

        // 5. Observe properties for state tracking
        observeProperties();

        // 6. Create SurfaceView. IMPORTANT: register the callback BEFORE addView,
        //    otherwise an already-created surface never delivers surfaceCreated
        //    and libmpv's android gpu vo fails with "Missing surface pointer".
        surfaceView = new SurfaceView(container.getContext());
        surfaceView.setClickable(false);
        surfaceView.setFocusable(false);
        // The surface must not swallow touch events. The activity listens for gestures
        // (double tap fullscreen, swipe brightness/volume, pinch zoom) on the parent
        // container, so a touch consumed here never reaches them.
        surfaceView.setOnTouchListener((v, e) -> false);

        surfaceCallback = new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                surfaceReady = true;
                Logger.t(TAG).d("surfaceCreated, attachSurface");
                attachSurfaceIfNeeded(holder);
                // If loadfile was deferred, execute now
                if (pendingUrl != null && mpv != null) {
                    String url = pendingUrl;
                    pendingUrl = null;
                    doLoadFile(url);
                }
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                int w = width > 0 ? width : holder.getSurfaceFrame().width();
                int h = height > 0 ? height : holder.getSurfaceFrame().height();
                if (w <= 0 || h <= 0) return;
                if (w == lastWidth && h == lastHeight) return;
                lastWidth = w;
                lastHeight = h;
                // mpv renders into the surface using the size given by android-surface-size.
                // It has to follow the view when the app goes fullscreen or rotates.
                // Debounced because a single layout pass fires surfaceChanged several times
                // and every property write makes mpv rebuild its GPU context.
                App.post(surfaceSizeTask, 200);
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                surfaceReady = false;
                if (mpv != null) {
                    try {
                        mpv.detachSurface();
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                }
            }
        };
        surfaceView.getHolder().addCallback(surfaceCallback);
        // Poster shown behind the video until the first frame is rendered,
        // the same as ExoPlayer's use_artwork behaviour.
        artworkView = new ImageView(container.getContext());
        artworkView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        // must not take part in touch handling, it sits above the surface and would
        // otherwise consume ACTION_DOWN and break the app gestures
        artworkView.setClickable(false);
        artworkView.setFocusable(false);
        artworkView.setEnabled(false);
        container.addView(artworkView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        container.addView(surfaceView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        // Do not attach here: the SurfaceView may hand out a placeholder surface that is
        // replaced once laid out, leaving mpv holding a dead surface ("Missing surface
        // pointer"). Only surfaceCreated() delivers the real, stable Surface.
    }

    private void attachSurfaceIfNeeded(SurfaceHolder holder) {
        if (mpv == null || holder == null) return;
        try {
            mpv.attachSurface(holder.getSurface());
            int w = holder.getSurfaceFrame().width();
            int h = holder.getSurfaceFrame().height();
            lastWidth = w;
            lastHeight = h;
            applySurfaceSize(w, h);
            // Only enable the Android GPU VO on the FIRST surface creation.
            // Subsequent surface recreations (e.g., line switch, activity lifecycle) just re-attach.
            if (!voEnabled) {
                enableVideoOutput();
                voEnabled = true;
            }
        } catch (Throwable e) {
            Logger.t(TAG).e(e, "attachSurface failed");
        }
    }

    private void applySurfaceSize(int width, int height) {
        if (mpv == null || released) return;
        try {
            if (width <= 0 || height <= 0) return;
            // required by libmpv android gpu vo, otherwise GPU context init fails
            mpv.setPropertyString("android-surface-size", width + "x" + height);
            Logger.t(TAG).d("android-surface-size=%dx%d", width, height);
        } catch (Throwable e) {
            Logger.t(TAG).e(e, "set android-surface-size failed");
        }
    }

    private void applyDefaultOptions() {
        // These MUST be set before mpv.init().
        // NOTE: do NOT set "vo" or "gpu-context" here — the Android GPU VO requires the
        // Surface to be attached first; otherwise mpv init fails with "Missing surface pointer"
        // and falls back to "Video: no video". They are set after attachSurface() instead.
        mpv.setOptionString("ao", "audiotrack");
        mpv.setOptionString("audio-channels", "stereo");
        // http-header-fields is a STRING LIST option. Its default separator is ",",
        // but browser User-Agent values contain commas themselves (e.g. "(KHTML, like Gecko)"),
        // which would corrupt the list and produce a malformed HTTP request -> HTTP 400.
        // Use "\n" as the list separator and pass one "Key: Value" pair per line.
        mpv.setOptionString("list-separator", "\n");
        mpv.setOptionString("hwdec", decode == HARD ? "mediacodec" : "no");
        mpv.setOptionString("hwdec-codecs", "h264,hevc,mpeg2,mpeg4,vp8,vp9,av1");
        mpv.setOptionString("force-window", "no");
        mpv.setOptionString("idle", "yes");
        // keep the file loaded at EOF, otherwise pressing play after the end has nothing
        // to resume (mpv would have unloaded the file already)
        mpv.setOptionString("keep-open", "yes");
        mpv.setOptionString("sub-auto", "fuzzy");
        mpv.setOptionString("sub-font-size", "40");
        mpv.setOptionString("audio-samplerate", "48000");
        mpv.setOptionString("vd-lavc-skiploopfilter", "nonref");
        mpv.setOptionString("cache", "yes");
        mpv.setOptionString("cache-secs", "30");
        mpv.setOptionString("network-timeout", "10");
        // local/proxied http streams often close early (End of file -> LOADING_FAILED)
        mpv.setOptionString("stream-lavf-o", "reconnect=1,reconnect_on_network_error=1,reconnect_streamed=1,reconnect_delay_max=10");
        // Do NOT set reset-on-next-file=pause — mpv must auto-play after loadfile
    }

    /**
     * Enable the Android GPU video output.  Must be called ONLY after the Surface has been
     * attached, otherwise the gpu-context=android VO fails with "Missing surface pointer".
     */
    private void enableVideoOutput() {
        if (mpv == null) return;
        try {
            mpv.setPropertyString("gpu-context", "android");
            // NOTE: do NOT set "gpu-api" here — it is an init-time only option and some
            // mpv builds reject it at runtime ("Option gpu-api: 'opengles2' isn't supported").
            mpv.setPropertyString("vo", "gpu");
            Logger.t(TAG).d("vo=gpu enabled (surface already attached)");
        } catch (Throwable e) {
            Logger.t(TAG).e(e, "enable vo=gpu failed");
        }
    }

    private void observeProperties() {
        mpv.observeProperty(PROP_TIME_POS, MPVLib.MpvFormat.MPV_FORMAT_DOUBLE);
        mpv.observeProperty(PROP_DURATION, MPVLib.MpvFormat.MPV_FORMAT_DOUBLE);
        mpv.observeProperty(PROP_PAUSE, MPVLib.MpvFormat.MPV_FORMAT_FLAG);
        mpv.observeProperty(PROP_PAUSED_FOR_CACHE, MPVLib.MpvFormat.MPV_FORMAT_FLAG);
        mpv.observeProperty(PROP_EOF, MPVLib.MpvFormat.MPV_FORMAT_FLAG);
        mpv.observeProperty(PROP_CORE_IDLE, MPVLib.MpvFormat.MPV_FORMAT_FLAG);
        mpv.observeProperty(PROP_WIDTH, MPVLib.MpvFormat.MPV_FORMAT_INT64);
        mpv.observeProperty(PROP_HEIGHT, MPVLib.MpvFormat.MPV_FORMAT_INT64);
        mpv.observeProperty(PROP_TRACK_LIST, MPVLib.MpvFormat.MPV_FORMAT_NONE);
        mpv.observeProperty(PROP_CACHE_DURATION, MPVLib.MpvFormat.MPV_FORMAT_DOUBLE);
        mpv.observeProperty(PROP_LIVE, MPVLib.MpvFormat.MPV_FORMAT_FLAG);
    }

    private void doLoadFile(String url) {
        if (mpv == null) return;
        ended = false;
        idle = false;
        fileLoaded = false;
        paused = false; // expect auto-play
        pausedForCache = false;
        position = 0;
        duration = -1;
        buffered = 0;
        loading = true;
        lastUrl = url;
        Logger.t(TAG).d("loadfile %s", url);
        mpv.command(new String[]{"loadfile", url});
        // Explicitly ensure playback starts (some mpv builds default to paused)
        mpv.setPropertyBoolean(PROP_PAUSE, false);
        updatePlayingState();
    }

    // ---------------------------------------------------------------- IPlayer

    @Override
    public void setMediaItem(Map<String, String> headers, Uri uri, String format, Drm drm, List<Sub> subs) {
        if (mpv == null || uri == null) return;

        pendingSubs = subs;
        this.format = format;
        applyHeaders(headers);

        String url = uri.toString();
        if (surfaceReady) {
            doLoadFile(url);
        } else {
            // Defer until surface is created
            pendingUrl = url;
        }
    }

    private void applyHeaders(Map<String, String> headers) {
        if (mpv == null || headers == null || headers.isEmpty()) return;
        // User-Agent / Referer go through mpv's dedicated options: they are plain strings
        // with no list parsing, so values containing commas are sent verbatim.
        String ua = getHeader(headers, "User-Agent");
        if (ua != null) setOption("user-agent", ua);
        String referer = getHeader(headers, "Referer");
        if (referer != null) setOption("referer", referer);
        // Everything else (e.g. Cookie) goes through http-header-fields, one pair per line.
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String key = entry.getKey();
            if ("User-Agent".equalsIgnoreCase(key) || "Referer".equalsIgnoreCase(key)) continue;
            if (sb.length() > 0) sb.append("\n");
            sb.append(key).append(": ").append(entry.getValue());
        }
        if (sb.length() > 0) setOption("http-header-fields", sb.toString());
        Logger.t(TAG).d("headers applied: ua=%s referer=%s others=%d",
                ua != null, referer != null, headers.size() - (ua != null ? 1 : 0) - (referer != null ? 1 : 0));
    }

    private String getHeader(Map<String, String> headers, String name) {
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (name.equalsIgnoreCase(entry.getKey())) return entry.getValue();
        }
        return null;
    }

    private void setOption(String name, String value) {
        try {
            mpv.setOptionString(name, value);
        } catch (Throwable e1) {
            Logger.t(TAG).d("setOptionString(%s) failed, trying setPropertyString: %s", name, e1.getMessage());
            try {
                mpv.setPropertyString(name, value);
            } catch (Throwable e2) {
                Logger.t(TAG).e(e2, "set %s failed", name);
            }
        }
    }

    private void applyPendingSubs() {
        if (mpv == null || pendingSubs == null) return;
        for (Sub sub : pendingSubs) {
            if (sub.getUrl().isEmpty()) continue;
            mpv.command(new String[]{"sub-add", sub.getUrl(), "auto", sub.getName(), sub.getLang()});
        }
        pendingSubs = null;
    }

    @Override
    public void clearMediaItems() {
        stop();
    }

    @Override
    public void prepare() {
        // mpv prepares automatically after loadfile, but after stop() the file is gone.
        // ExoPlayer re-prepares the current media item here, so do the same for mpv,
        // otherwise pressing play after a stop does nothing.
        if (mpv == null || loading || lastUrl == null || !idle) return;
        Logger.t(TAG).d("prepare, reload %s", lastUrl);
        doLoadFile(lastUrl);
    }

    @Override
    public void play() {
        if (mpv == null) return;
        // A finished file stays flagged as ended. Clear it here, otherwise isPlaying()
        // would stay false forever and the play button could never pause again.
        ended = false;
        paused = false;
        mpv.setPropertyBoolean(PROP_PAUSE, false);
        updatePlayingState();
    }

    @Override
    public void pause() {
        if (mpv == null) return;
        paused = true;
        mpv.setPropertyBoolean(PROP_PAUSE, true);
        updatePlayingState();
    }

    @Override
    public void stop() {
        if (mpv == null) return;
        ended = false;
        idle = true;
        fileLoaded = false;
        loading = false;
        position = 0;
        buffered = 0;
        mpv.command(new String[]{"stop"});
        updatePlayingState();
    }

    @Override
    public void release() {
        released = true;
        voEnabled = false;
        if (surfaceView != null && surfaceView.getHolder() != null && surfaceCallback != null) {
            surfaceView.getHolder().removeCallback(surfaceCallback);
        }
        if (mpv != null) {
            try {
                mpv.removeObserver(this);
                mpv.detachSurface();
                mpv.destroy();
            } catch (Exception e) {
                e.printStackTrace();
            }
            mpv = null;
        }
        if (surfaceView != null && surfaceView.getParent() != null) {
            ((ViewGroup) surfaceView.getParent()).removeView(surfaceView);
        }
        if (artworkView != null && artworkView.getParent() != null) {
            ((ViewGroup) artworkView.getParent()).removeView(artworkView);
        }
        surfaceView = null;
        artworkView = null;
    }

    @Override
    public void seekTo(long time) {
        if (mpv == null) return;
        // C.TIME_UNSET means "no position known", media3 ignores such a seek as well
        if (time == C.TIME_UNSET) return;
        double seconds = time / 1000.0;
        if (!fileLoaded || idle) {
            // The app asks for the history position right after prepare(), long before
            // mpv opened the file. Setting time-pos then fails ("property unavailable")
            // and the position is lost, so the video would always start from the
            // beginning. Remember it and apply it once the file is loaded.
            pendingSeek = seconds;
            Logger.t(TAG).d("seek deferred: %.1fs", seconds);
            return;
        }
        pendingSeek = -1;
        try {
            mpv.setPropertyDouble(PROP_TIME_POS, seconds);
        } catch (Throwable e) {
            Logger.t(TAG).e(e, "seek failed");
        }
    }

    private void applyPendingSeek() {
        double seek = pendingSeek;
        if (seek < 0) return;
        pendingSeek = -1;
        Logger.t(TAG).d("apply pending seek %.1fs", seek);
        try {
            mpv.setPropertyDouble(PROP_TIME_POS, seek);
        } catch (Throwable e) {
            Logger.t(TAG).e(e, "apply pending seek failed");
        }
    }

    @Override
    public void seekToDefaultPosition() {
        seekTo(0);
    }

    @Override
    public long getPosition() {
        return position;
    }

    @Override
    public long getDuration() {
        return duration;
    }

    @Override
    public long getBuffered() {
        return buffered;
    }

    @Override
    public float getSpeed() {
        if (mpv == null) return 1.0f;
        try {
            Double speed = mpv.getPropertyDouble("speed");
            return speed == null ? 1.0f : speed.floatValue();
        } catch (Exception e) {
            return 1.0f;
        }
    }

    @Override
    public void setSpeed(float speed) {
        if (mpv == null) return;
        mpv.setPropertyDouble("speed", speed);
    }

    @Override
    public boolean isPlaying() {
        return playing;
    }

    @Override
    public boolean isEnded() {
        return ended;
    }

    @Override
    public boolean isIdle() {
        return idle;
    }

    @Override
    public boolean isLive() {
        return live || getDuration() < TimeUnit.MINUTES.toMillis(1);
    }

    @Override
    public boolean isVod() {
        return !live && getDuration() > TimeUnit.MINUTES.toMillis(1);
    }

    @Override
    public boolean haveTrack(int type) {
        return !getTracks(type).isEmpty();
    }

    @Override
    public int getVideoWidth() {
        return videoWidth;
    }

    @Override
    public int getVideoHeight() {
        return videoHeight;
    }

    @Override
    public void setTrack(List<Track> tracks) {
        if (mpv == null || tracks.isEmpty()) return;
        for (Track track : tracks) {
            if (!track.isSelected()) continue;
            String prop = getTrackProperty(track.getType());
            if (prop == null) continue;
            String format = track.getFormat();
            // mpv addresses tracks by numeric id. Tracks saved by ExoPlayer use
            // "<groupId><mimeType>" and are meaningless for mpv, so ignore them
            // instead of letting mpv log a property error.
            if (format == null || !format.matches("\\d+")) continue;
            try {
                mpv.setPropertyString(prop, format);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    private String getTrackProperty(int type) {
        switch (type) {
            case 1:
                return "aid";
            case 2:
                return "vid";
            case 3:
                return "sid";
            default:
                return null;
        }
    }

    @Override
    public void resetTrack() {
        if (mpv == null) return;
        try {
            mpv.setPropertyString("aid", "auto");
            mpv.setPropertyString("vid", "auto");
            mpv.setPropertyString("sid", "auto");
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public List<Track> getTracks(int type) {
        List<Track> items = new ArrayList<>();
        if (mpv == null) return items;
        try {
            String json = mpv.getPropertyString(PROP_TRACK_LIST);
            if (json == null || json.isEmpty()) return items;
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.getJSONObject(i);
                int trackType = parseTrackType(obj.optString("type", ""));
                if (trackType != type) continue;
                String id = String.valueOf(obj.optInt("id", i));
                String title = obj.optString("title", "");
                String lang = obj.optString("lang", "");
                String name = buildTrackName(title, lang, trackType, id);
                Track item = new Track(type, name, id);
                item.setSelected(obj.optBoolean("selected", false));
                items.add(item);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return items;
    }

    private int parseTrackType(String type) {
        switch (type) {
            case "audio":
                return 1;
            case "video":
                return 2;
            case "sub":
                return 3;
            default:
                return -1;
        }
    }

    private String buildTrackName(String title, String lang, int type, String id) {
        if (!title.isEmpty() && !lang.isEmpty()) return title + " [" + lang + "]";
        if (!title.isEmpty()) return title;
        if (!lang.isEmpty()) return lang;
        return (type == 1 ? "audio" : type == 2 ? "video" : "sub") + " " + id;
    }

    @Override
    public void setDecode(int decode) {
        this.decode = decode;
        if (mpv == null) return;
        // zero-copy mediacodec reuses the vo surface; -copy needs an extra surface
        mpv.setPropertyString("hwdec", decode == HARD ? "mediacodec" : "no");
    }

    @Override
    public int getDecode() {
        return decode;
    }

    @Override
    public View getView() {
        return surfaceView;
    }

    @Override
    public void setResizeMode(int mode) {
        if (mpv == null) return;
        // ExoPlayerImpl passes the scale index straight to media3's PlayerView.setResizeMode(),
        // so the modes are media3's RESIZE_MODE_* constants:
        //   0 FIT, 1 ZOOM, 2 FIXED_WIDTH, 3 FIXED_HEIGHT, 4 FILL
        // Map them onto the equivalent mpv video properties so both engines look the same.
        switch (mode) {
            case 1: // RESIZE_MODE_ZOOM - scale up to fill the surface, crop the overflow
                setProperty("keepaspect", "yes");
                setProperty("video-aspect-override", "no");
                setProperty("panscan", "1.0");
                setProperty("video-zoom", "1.0");
                break;
            case 4: // RESIZE_MODE_FILL - stretch to fill the surface, ignore the aspect ratio
                setProperty("keepaspect", "no");
                setProperty("video-aspect-override", "no");
                setProperty("panscan", "0");
                setProperty("video-zoom", "1.0");
                break;
            default: // RESIZE_MODE_FIT / FIXED_WIDTH / FIXED_HEIGHT - keep the aspect ratio
                setProperty("keepaspect", "yes");
                setProperty("video-aspect-override", "no");
                setProperty("panscan", "0");
                setProperty("video-zoom", "1.0");
                break;
        }
    }

    private void setProperty(String name, String value) {
        if (mpv == null) return;
        try {
            mpv.setPropertyString(name, value);
        } catch (Throwable e1) {
            try {
                mpv.setOptionString(name, value);
            } catch (Throwable e2) {
                Logger.t(TAG).e(e2, "set %s=%s failed", name, value);
            }
        }
    }

    @Override
    public SubtitleView getSubtitleView() {
        // mpv renders subtitles internally via libass
        return null;
    }

    @Override
    public void setDefaultArtwork(Drawable artwork) {
        if (artworkView != null) artworkView.setImageDrawable(artwork);
    }

    @Override
    public boolean isDrmSupported(Drm drm) {
        // mpv/ffmpeg doesn't support Widevine/PlayReady
        return false;
    }

    @Override
    public void setListener(IPlayer.Listener listener) {
        this.listener = listener;
    }

    // ------------------------------------------------------- MPVLib.EventObserver

    @Override
    public void eventProperty(String property) {
        // observeProperty() immediately reports the current value at subscribe time;
        // ignore track-list until a real file is loaded to avoid NPE in VideoActivity.
        if (PROP_TRACK_LIST.equals(property) && fileLoaded) notifyTracksChanged();
    }

    @Override
    public void eventProperty(String property, long value) {
        switch (property) {
            case PROP_WIDTH:
                if (videoWidth != (int) value) {
                    videoWidth = (int) value;
                    notifyVideoSize();
                }
                break;
            case PROP_HEIGHT:
                if (videoHeight != (int) value) {
                    videoHeight = (int) value;
                    notifyVideoSize();
                }
                break;
        }
    }

    @Override
    public void eventProperty(String property, double value) {
        switch (property) {
            case PROP_TIME_POS:
                position = (long) (value * 1000);
                break;
            case PROP_DURATION:
                duration = (long) (value * 1000);
                break;
            case PROP_CACHE_DURATION:
                buffered = position + (long) (value * 1000);
                break;
        }
    }

    @Override
    public void eventProperty(String property, boolean value) {
        switch (property) {
            case PROP_PAUSE:
                paused = value;
                updatePlayingState();
                break;
            case PROP_PAUSED_FOR_CACHE:
                pausedForCache = value;
                updatePlayingState();
                break;
            case PROP_EOF:
                // eof-reached flips back to false when seeking back before the end
                if (value != ended) {
                    ended = value;
                    if (value) notifyState(STATE_ENDED);
                    updatePlayingState();
                }
                break;
            case PROP_CORE_IDLE:
                idle = value;
                if (value) notifyState(STATE_IDLE);
                updatePlayingState();
                break;
            case PROP_LIVE:
                live = value;
                break;
        }
    }

    @Override
    public void eventProperty(String property, String value) {
        // Not used
    }

    @Override
    public void event(int event) {
        if (released) return;
        switch (event) {
            case MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED:
                idle = false;
                ended = false;
                fileLoaded = true;
                loading = false;
                notifyState(STATE_READY);
                notifyTracksChanged();
                applyPendingSubs();
                applyPendingSeek();
                updatePlayingState();
                break;
            case MPVLib.MpvEvent.MPV_EVENT_START_FILE:
                ended = false;
                fileLoaded = false;
                notifyState(STATE_BUFFERING);
                updatePlayingState();
                break;
            case MPVLib.MpvEvent.MPV_EVENT_END_FILE:
                loading = false;
                break;
        }
    }

    @Override
    public void endFile(int reason, int error) {
        if (released) return;
        Logger.t(TAG).d("endFile reason=%d error=%d", reason, error);
        if (reason == MPVLib.MpvEndFileReason.ERROR) {
            // Suppress error if video is actively rendering — the failing URL is likely
            // a dead source tried before the working one. Reporting the error would cause
            // the app to tear down the player while video is still playing.
            if (videoWidth > 0 && videoHeight > 0) {
                Logger.t(TAG).d("suppressing endFile error (video active: %dx%d)", videoWidth, videoHeight);
                return;
            }
            String msg = getErrorMessage(error);
            App.post(() -> {
                if (listener != null) listener.onPlayerError(msg);
            });
        } else if (reason == MPVLib.MpvEndFileReason.EOF) {
            // STATE_ENDED may already have been reported by the eof-reached observer
            if (!ended) {
                ended = true;
                notifyState(STATE_ENDED);
            }
            updatePlayingState();
        }
    }

    /**
     * Map mpv error codes onto the prefixes the app understands, so the page reacts the
     * same way it does with ExoPlayer:
     * <ul>
     * <li>DEC - decoder / output init failed, the app switches to the other decode mode</li>
     * <li>FMT: - unsupported container, the app retries with another format</li>
     * <li>ERR: - everything else</li>
     * </ul>
     */
    private String getErrorMessage(int error) {
        switch (error) {
            case MPV_ERROR_VO_INIT_FAILED:
            case MPV_ERROR_AO_INIT_FAILED:
                return "DEC:MPV Error " + error;
            case MPV_ERROR_UNKNOWN_FORMAT:
            case MPV_ERROR_UNSUPPORTED:
                return "FMT:" + (format == null || format.isEmpty() ? "application/octet-stream" : format);
            default:
                return "ERR:MPV Error " + error;
        }
    }

    // ------------------------------------------------------------------ notify

    private void notifyState(int state) {
        App.post(() -> {
            if (released || listener == null) return;
            listener.onPlaybackStateChanged(state);
        });
    }

    private void notifyPlaying() {
        boolean state = playing;
        App.post(() -> {
            if (released || listener == null) return;
            listener.onIsPlayingChanged(state);
        });
    }

    /**
     * Recompute the playing state and notify the listener when it changes.
     * Mirrors ExoPlayer semantics: not playing while no file is loaded, buffering,
     * paused or ended.
     */
    private void updatePlayingState() {
        // mpv must actually hold a file (core-idle == false) and have it open (fileLoaded),
        // otherwise the player would report "playing" while nothing is being decoded.
        boolean now = fileLoaded && !idle && !paused && !pausedForCache && !ended;
        if (now == playing) return;
        playing = now;
        Logger.t(TAG).d("playing -> %s (loaded=%s paused=%s cache=%s ended=%s idle=%s)",
                now, fileLoaded, paused, pausedForCache, ended, idle);
        notifyPlaying();
    }

    private void notifyVideoSize() {
        App.post(() -> {
            if (released || listener == null) return;
            listener.onVideoSizeChanged(videoWidth, videoHeight);
        });
    }

    private void notifyTracksChanged() {
        // ExoPlayerImpl reports the track list only once per player instance, keep the
        // same behaviour so the page is not refreshed over and over.
        if (initTrack) return;
        initTrack = true;
        App.post(() -> {
            if (released || listener == null) return;
            listener.onTracksChanged();
        });
    }
}
