package com.fongmi.android.tv.player;

import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;

import androidx.media3.ui.SubtitleView;

import com.fongmi.android.tv.bean.Drm;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.bean.Track;

import java.util.List;
import java.util.Map;

public interface IPlayer {

    int TYPE_EXO = 0;
    int TYPE_MPV = 1;

    int SOFT = 0;
    int HARD = 1;

    int STATE_IDLE = 1;
    int STATE_BUFFERING = 2;
    int STATE_READY = 3;
    int STATE_ENDED = 4;

    void init(ViewGroup container, int decode);

    void setMediaItem(Map<String, String> headers, Uri uri, String format, Drm drm, List<Sub> subs);

    void clearMediaItems();

    void prepare();

    void play();

    void pause();

    void stop();

    void release();

    void seekTo(long time);

    void seekToDefaultPosition();

    long getPosition();

    long getDuration();

    long getBuffered();

    float getSpeed();

    void setSpeed(float speed);

    boolean isPlaying();

    boolean isEnded();

    boolean isIdle();

    boolean isLive();

    boolean isVod();

    boolean haveTrack(int type);

    int getVideoWidth();

    int getVideoHeight();

    void setTrack(List<Track> tracks);

    void resetTrack();

    List<Track> getTracks(int type);

    void setDecode(int decode);

    int getDecode();

    View getView();

    void setResizeMode(int mode);

    SubtitleView getSubtitleView();

    void setDefaultArtwork(Drawable artwork);

    boolean isDrmSupported(Drm drm);

    void setListener(Listener listener);

    interface Listener {
        void onIsPlayingChanged(boolean isPlaying);

        void onPlaybackStateChanged(int state);

        void onVideoSizeChanged(int width, int height);

        void onTracksChanged();

        void onPlayerError(String error);
    }
}
