package com.fongmi.android.tv.player.mpv;

import android.content.Context;

import androidx.annotation.NonNull;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.event.ErrorEvent;
import com.fongmi.android.tv.event.PlayerEvent;
import com.orhanobut.logger.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import is.xyz.mpv.MPVLib;

public class MpvPlayer implements MPVLib.EventObserver, MPVLib.LogObserver {

    private static final String TAG = "MpvPlayer";

    private Map<String, String> headers;
    private String tag;
    private String url;

    private int videoWidth;
    private int videoHeight;
    private long duration;
    private long position;
    private float speed;

    private boolean idle;
    private boolean playing;
    private boolean buffering;
    private boolean ended;
    private boolean prepared;
    private boolean hasVideo;
    private boolean hasAudio;
    private boolean hasSub;

    private String pendingUrl;
    private List<Sub> pendingSubs;
    private boolean surfaceReady;
    private int retry;
    private OnPreparedListener onPreparedListener;
    private boolean playbackRestarted;
    private long pendingSeek = -1;

    public MpvPlayer() {
        speed = 1.0f;
        idle = true;
    }

    public void setSurfaceReady(boolean ready) {
        if (!ready && !idle) {
            stop();
        }
        this.surfaceReady = ready;
        if (ready && pendingUrl != null) {
            doLoadFile(pendingUrl, pendingSubs);
            pendingUrl = null;
            pendingSubs = null;
        }
    }

    public interface OnPreparedListener {
        void onPrepared();
    }

    public void setOnPreparedListener(OnPreparedListener listener) {
        this.onPreparedListener = listener;
    }

    public void setTag(String tag) {
        this.tag = tag;
    }

    public void init(Context context) {
        release();
        MPVLib.create(context);
        MPVLib.init();
        MPVLib.addObserver(this);
        MPVLib.addLogObserver(this);
        setDefaultOptions();
        Logger.t(TAG).d("MPV initialized");
    }

    private void setDefaultOptions() {
        MPVLib.setOptionString("hwdec", "no"); // Force software decoding for testing
        MPVLib.setOptionString("vo", "gpu");
        MPVLib.setOptionString("gpu-context", "android");
        MPVLib.setOptionString("ao", "audiotrack");
        MPVLib.setOptionString("input-default-bindings", "no");
        MPVLib.setOptionString("ytdl", "no");
        MPVLib.setOptionString("reset-on-next-file", "pause");
        MPVLib.setOptionString("network-timeout", "60");
        MPVLib.setOptionString("tls-verify", "no");

        int buffer = Setting.getBuffer();
        MPVLib.setOptionString("cache", "yes");
        MPVLib.setOptionString("cache-secs", String.valueOf(10 * buffer));
        MPVLib.setOptionString("demuxer-max-bytes", "500MiB");
        MPVLib.setOptionString("demuxer-max-back-bytes", "50MiB");

        MPVLib.setLogLevel(MPVLib.MPV_LOG_LEVEL_WARN);

        observeProperties();
    }

    private void observeProperties() {
        MPVLib.observeProperty("time-pos", MPVLib.MPV_FORMAT_INT64);
        MPVLib.observeProperty("duration", MPVLib.MPV_FORMAT_INT64);
        MPVLib.observeProperty("pause", MPVLib.MPV_FORMAT_FLAG);
        MPVLib.observeProperty("playback-time", MPVLib.MPV_FORMAT_DOUBLE);
        MPVLib.observeProperty("speed", MPVLib.MPV_FORMAT_DOUBLE);
        MPVLib.observeProperty("track-list", MPVLib.MPV_FORMAT_NONE);
        MPVLib.observeProperty("video-params/w", MPVLib.MPV_FORMAT_INT64);
        MPVLib.observeProperty("video-params/h", MPVLib.MPV_FORMAT_INT64);
    }

    public void setMediaItem(Map<String, String> headers, String url, List<Sub> subs) {
        this.headers = headers;
        this.url = url;
        this.ended = false;
        this.prepared = false;
        this.idle = false;
        this.retry = 0;

        if (headers != null && !headers.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (sb.length() > 0) sb.append(",");
                sb.append(entry.getKey()).append(": ").append(entry.getValue());
            }
            Logger.t(TAG).d("Loading headers: %s", sb.toString());
            MPVLib.setPropertyString("http-header-fields", sb.toString());
        } else {
            MPVLib.setPropertyString("http-header-fields", "");
        }

        if (surfaceReady) {
            doLoadFile(url, subs);
        } else {
            Logger.t(TAG).d("Surface not ready, deferring loadfile");
            this.pendingUrl = url;
            this.pendingSubs = subs;
        }
    }

    private void doLoadFile(String url, List<Sub> subs) {
        List<String> cmd = new ArrayList<>();
        cmd.add("loadfile");
        cmd.add(url);
        cmd.add("replace");
        MPVLib.command(cmd.toArray(new String[0]));

        if (subs != null) {
            for (Sub sub : subs) {
                MPVLib.command(new String[]{"sub-add", sub.getUrl(), "auto", sub.getName()});
            }
        }

        PlayerEvent.prepare(tag);
        Logger.t(TAG).d("Loading url: %s", url);
    }

    public void prepare() {
        MPVLib.setPropertyBoolean("pause", false);
    }

    public void play() {
        if (idle) return;
        MPVLib.setPropertyBoolean("pause", false);
    }

    public void pause() {
        if (idle) return;
        MPVLib.setPropertyBoolean("pause", true);
    }

    public void stop() {
        if (idle) return;
        MPVLib.command(new String[]{"stop"});
        idle = true;
    }

    public void release() {
        MPVLib.removeObserver(this);
        MPVLib.removeLogObserver(this);
        try {
            MPVLib.destroy();
        } catch (Exception e) {
            Logger.t(TAG).e("MPV destroy error: %s", e.getMessage());
        }
        idle = true;
    }

    public void seekTo(long time) {
        if (idle) return;
        if (!playbackRestarted) {
            pendingSeek = time;
            return;
        }
        pendingSeek = -1;
        MPVLib.command(new String[]{"seek", String.valueOf(time / 1000.0), "absolute"});
    }

    public void seek(long time) {
        if (idle) return;
        MPVLib.command(new String[]{"seek", String.valueOf(time / 1000.0), "relative"});
    }

    public float getSpeed() {
        return speed;
    }

    public void setSpeed(float speed) {
        this.speed = speed;
        MPVLib.setPropertyDouble("speed", speed);
    }

    public long getPosition() {
        return position;
    }

    public long getDuration() {
        return duration;
    }

    public int getVideoWidth() {
        return videoWidth;
    }

    public int getVideoHeight() {
        return videoHeight;
    }

    public boolean isPlaying() {
        return playing;
    }

    public boolean isEnded() {
        return ended;
    }

    public boolean isIdle() {
        return idle;
    }

    public boolean isBuffering() {
        return buffering;
    }

    public boolean haveTrack(int type) {
        if (type == 1) return hasVideo;
        if (type == 2) return hasAudio;
        if (type == 3) return hasSub;
        return false;
    }

    public String getUrl() {
        return url;
    }

    public Map<String, String> getHeaders() {
        return headers == null ? new HashMap<>() : headers;
    }

    @Override
    public void event(@NonNull String eventId) {
        Logger.t(TAG).d("Event: %s", eventId);
        switch (eventId) {
            case "start-file":
                buffering = true;
                playbackRestarted = false;
                PlayerEvent.state(tag, 2); // BUFFERING
                break;
            case "file-loaded":
                prepared = true;
                buffering = true;
                PlayerEvent.track(tag);
                PlayerEvent.state(tag, 2); // BUFFERING
                App.post(() -> {
                    MPVLib.setPropertyDouble("speed", speed);
                    MPVLib.setPropertyBoolean("pause", false);
                }, 100);
                break;
            case "playback-restart":
                buffering = false;
                playing = true;
                playbackRestarted = true;
                PlayerEvent.state(tag, 3); // READY
                PlayerEvent.playing(tag);
                if (onPreparedListener != null) onPreparedListener.onPrepared();
                if (pendingSeek >= 0) {
                    long seekTime = pendingSeek;
                    pendingSeek = -1;
                    MPVLib.command(new String[]{"seek", String.valueOf(seekTime / 1000.0), "absolute"});
                }
                break;
            case "end-file":
                ended = true;
                playing = false;
                playbackRestarted = false;
                PlayerEvent.ended(tag);
                PlayerEvent.state(tag, 4); // ENDED
                break;
            case "idle":
                idle = true;
                playbackRestarted = false;
                pendingSeek = -1;
                PlayerEvent.state(tag, 1); // IDLE
                break;
            case "seek":
                buffering = true;
                PlayerEvent.state(tag, 2); // BUFFERING
                break;
        }
    }

    @Override
    public void eventProperty(@NonNull String property, long value) {
        switch (property) {
            case "time-pos":
                position = value * 1000;
                break;
            case "duration":
                duration = value * 1000;
                break;
            case "video-params/w":
                videoWidth = (int) value;
                if (videoWidth > 0 && videoHeight > 0) {
                    PlayerEvent.size(tag);
                }
                break;
            case "video-params/h":
                videoHeight = (int) value;
                if (videoWidth > 0 && videoHeight > 0) {
                    PlayerEvent.size(tag);
                }
                break;
        }
    }

    @Override
    public void eventProperty(@NonNull String property, boolean value) {
        if ("pause".equals(property)) {
            playing = !value;
            if (prepared) {
                PlayerEvent.playing(tag);
            }
        }
    }

    @Override
    public void eventProperty(@NonNull String property, double value) {
        switch (property) {
            case "speed":
                speed = (float) value;
                break;
        }
    }

    @Override
    public void eventProperty(@NonNull String property, @NonNull String value) {
    }

    @Override
    public void eventProperty(@NonNull String property) {
        if ("track-list".equals(property)) {
            updateTrackList();
        }
    }

    private void updateTrackList() {
        try {
            String trackList = (String) MPVLib.getPropertyString("track-list");
            hasVideo = trackList != null && trackList.contains("\"type\":\"video\"");
            hasAudio = trackList != null && trackList.contains("\"type\":\"audio\"");
            hasSub = trackList != null && trackList.contains("\"type\":\"sub\"");
        } catch (Exception e) {
            Logger.t(TAG).e("Track list error: %s", e.getMessage());
        }
    }

    @Override
    public void logMessage(@NonNull String prefix, int level, @NonNull String text) {
        if (level <= MPVLib.MPV_LOG_LEVEL_ERROR) {
            Logger.t(TAG).e("[%s] %s", prefix, text.trim());
            if (text.contains("Failed") || text.contains("Error") || text.contains("error")) {
                if (++retry > 2) {
                    ErrorEvent.extract(tag, text.trim());
                }
            }
        }
    }
}
