package com.fongmi.android.tv.player.exo;

import static androidx.media3.common.Player.COMMAND_SET_SPEED_AND_PITCH;
import static androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON;
import static androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER;

import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.util.EventLogger;
import androidx.media3.ui.DefaultTrackNameProvider;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.SubtitleView;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.player.exo.ErrorMsgProvider;
import com.fongmi.android.tv.BuildConfig;
import com.fongmi.android.tv.bean.Drm;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.player.IPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class ExoPlayerImpl implements IPlayer, Player.Listener {

    private IPlayer.Listener listener;
    private ExoPlayer exoPlayer;
    private PlayerView view;
    private VideoSize size;
    private int decode;
    private boolean initTrack;

    @Override
    public void init(ViewGroup container, int decode) {
        this.decode = decode;
        if (container instanceof PlayerView) {
            this.view = (PlayerView) container;
        } else {
            this.view = new PlayerView(container.getContext());
            // The player view used to come from the layout with @style/Player, which sets
            // use_controller=false and use_artwork=true. A PlayerView created in code uses
            // the defaults (use_controller=true), which shows media3's own control bar on
            // top of the app's one and makes it swallow touch events, so the app gestures
            // (double tap fullscreen, swipe brightness/volume, pinch zoom) stop working.
            this.view.setUseController(false);
            this.view.setUseArtwork(true);
            container.addView(this.view, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        exoPlayer = new ExoPlayer.Builder(view.getContext())
                .setLoadControl(ExoUtil.buildLoadControl())
                .setTrackSelector(ExoUtil.buildTrackSelector())
                .setRenderersFactory(ExoUtil.buildRenderersFactory(decode == HARD ? EXTENSION_RENDERER_MODE_ON : EXTENSION_RENDERER_MODE_PREFER))
                .setMediaSourceFactory(ExoUtil.buildMediaSourceFactory())
                .build();
        if (BuildConfig.DEBUG) exoPlayer.addAnalyticsListener(new EventLogger());
        exoPlayer.setAudioAttributes(AudioAttributes.DEFAULT, true);
        exoPlayer.setHandleAudioBecomingNoisy(true);
        exoPlayer.setPlayWhenReady(true);
        exoPlayer.addListener(this);
        ExoUtil.setSubtitleView(view);
        view.setPlayer(exoPlayer);
    }

    @Override
    public void setMediaItem(Map<String, String> headers, Uri uri, String format, Drm drm, List<Sub> subs) {
        if (exoPlayer != null) exoPlayer.setMediaItem(ExoUtil.getMediaItem(headers, uri, format, drm, subs, decode));
    }

    @Override
    public void clearMediaItems() {
        if (exoPlayer != null) exoPlayer.clearMediaItems();
    }

    @Override
    public void prepare() {
        if (exoPlayer != null) exoPlayer.prepare();
    }

    @Override
    public void play() {
        if (exoPlayer != null) exoPlayer.play();
    }

    @Override
    public void pause() {
        if (exoPlayer != null) exoPlayer.pause();
    }

    @Override
    public void stop() {
        if (exoPlayer != null) exoPlayer.stop();
    }

    @Override
    public void release() {
        if (exoPlayer != null) exoPlayer.release();
        if (view != null) view.setPlayer(null);
        exoPlayer = null;
    }

    @Override
    public void seekTo(long time) {
        if (exoPlayer != null) exoPlayer.seekTo(time);
    }

    @Override
    public void seekToDefaultPosition() {
        if (exoPlayer != null) exoPlayer.seekToDefaultPosition();
    }

    @Override
    public long getPosition() {
        return exoPlayer == null ? C.TIME_UNSET : exoPlayer.getCurrentPosition();
    }

    @Override
    public long getDuration() {
        return exoPlayer == null ? -1 : exoPlayer.getDuration();
    }

    @Override
    public long getBuffered() {
        return exoPlayer == null ? 0 : exoPlayer.getBufferedPosition();
    }

    @Override
    public float getSpeed() {
        return exoPlayer == null ? 1.0f : exoPlayer.getPlaybackParameters().speed;
    }

    @Override
    public void setSpeed(float speed) {
        if (exoPlayer == null || !exoPlayer.isCommandAvailable(COMMAND_SET_SPEED_AND_PITCH)) return;
        exoPlayer.setPlaybackParameters(exoPlayer.getPlaybackParameters().withSpeed(speed));
    }

    @Override
    public boolean isPlaying() {
        return exoPlayer != null && exoPlayer.isPlaying();
    }

    @Override
    public boolean isEnded() {
        return exoPlayer != null && exoPlayer.getPlaybackState() == Player.STATE_ENDED;
    }

    @Override
    public boolean isIdle() {
        return exoPlayer != null && exoPlayer.getPlaybackState() == Player.STATE_IDLE;
    }

    @Override
    public boolean isLive() {
        return getDuration() < java.util.concurrent.TimeUnit.MINUTES.toMillis(1) || (exoPlayer != null && exoPlayer.isCurrentMediaItemLive());
    }

    @Override
    public boolean isVod() {
        return getDuration() > java.util.concurrent.TimeUnit.MINUTES.toMillis(1) && (exoPlayer == null || !exoPlayer.isCurrentMediaItemLive());
    }

    @Override
    public boolean haveTrack(int type) {
        return exoPlayer != null && TrackUtil.count(exoPlayer.getCurrentTracks(), type) > 0;
    }

    @Override
    public int getVideoWidth() {
        return size == null ? 0 : size.width;
    }

    @Override
    public int getVideoHeight() {
        return size == null ? 0 : size.height;
    }

    @Override
    public void setTrack(List<Track> tracks) {
        if (exoPlayer != null && !tracks.isEmpty()) TrackUtil.setTrackSelection(exoPlayer, tracks);
    }

    @Override
    public void resetTrack() {
        if (exoPlayer != null) TrackUtil.reset(exoPlayer);
    }

    @Override
    public List<Track> getTracks(int type) {
        List<Track> items = new ArrayList<>();
        if (exoPlayer == null || view == null) return items;
        DefaultTrackNameProvider provider = new DefaultTrackNameProvider(view.getContext().getResources());
        Tracks tracks = exoPlayer.getCurrentTracks();
        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() != type) continue;
            for (int i = 0; i < group.length; i++) {
                Format format = group.getTrackFormat(i);
                String name = provider.getTrackName(format);
                Track item = new Track(type, name, format.id + format.sampleMimeType);
                item.setSelected(group.isTrackSelected(i));
                items.add(item);
            }
        }
        return items;
    }

    @Override
    public void setDecode(int decode) {
        this.decode = decode;
    }

    @Override
    public int getDecode() {
        return decode;
    }

    @Override
    public View getView() {
        return view;
    }

    @Override
    public void setResizeMode(int mode) {
        if (view != null) view.setResizeMode(mode);
    }

    @Override
    public SubtitleView getSubtitleView() {
        return view != null ? view.getSubtitleView() : null;
    }

    @Override
    public void setDefaultArtwork(Drawable artwork) {
        if (view != null) view.setDefaultArtwork(artwork);
    }

    @Override
    public boolean isDrmSupported(Drm drm) {
        return androidx.media3.exoplayer.drm.FrameworkMediaDrm.isCryptoSchemeSupported(drm.getUUID());
    }

    @Override
    public void setListener(IPlayer.Listener listener) {
        this.listener = listener;
    }

    @Override
    public void onEvents(@NonNull Player player, @NonNull Player.Events events) {
        if (listener == null) return;
        if (!events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_MEDIA_METADATA_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_PARAMETERS_CHANGED, Player.EVENT_PLAYER_ERROR))
            return;
        listener.onPlaybackStateChanged(player.getPlaybackState());
    }

    @Override
    public void onIsPlayingChanged(boolean isPlaying) {
        if (listener != null) listener.onIsPlayingChanged(isPlaying);
    }

    @Override
    public void onPlaybackStateChanged(int state) {
        if (listener != null) listener.onPlaybackStateChanged(state);
    }

    @Override
    public void onVideoSizeChanged(@NonNull VideoSize videoSize) {
        this.size = videoSize;
        if (listener != null) listener.onVideoSizeChanged(videoSize.width, videoSize.height);
    }

    @Override
    public void onTracksChanged(@NonNull Tracks tracks) {
        if (tracks.isEmpty() || initTrack) return;
        if (listener != null) listener.onTracksChanged();
        initTrack = true;
    }

    @Override
    public void onPlayerError(@NonNull PlaybackException e) {
        if (listener == null) return;
        ErrorMsgProvider provider = new ErrorMsgProvider();
        String msg = provider.get(e);
        switch (e.errorCode) {
            case PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW:
                listener.onPlayerError("BLW");
                break;
            case PlaybackException.ERROR_CODE_DECODER_INIT_FAILED:
            case PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED:
            case PlaybackException.ERROR_CODE_DECODING_FAILED:
                listener.onPlayerError("DEC");
                break;
            case PlaybackException.ERROR_CODE_IO_UNSPECIFIED:
            case PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED:
            case PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED:
            case PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED:
            case PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED:
                listener.onPlayerError("FMT:" + ExoUtil.getMimeType(e.errorCode));
                break;
            default:
                listener.onPlayerError("ERR:" + msg);
                break;
        }
    }

    public void resetInitTrack() {
        initTrack = false;
    }
}
