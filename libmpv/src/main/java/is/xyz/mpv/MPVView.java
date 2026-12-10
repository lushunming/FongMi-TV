package is.xyz.mpv;

import android.content.Context;
import android.util.AttributeSet;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import androidx.annotation.NonNull;

public class MPVView extends SurfaceView implements SurfaceHolder.Callback {

    public interface SurfaceCallback {
        void onSurfaceReady(boolean ready);
    }

    private SurfaceHolder holder;
    private SurfaceCallback surfaceCallback;

    public MPVView(Context context) {
        super(context);
        init();
    }

    public MPVView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public MPVView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        holder = getHolder();
        holder.addCallback(this);
    }

    public void setSurfaceCallback(SurfaceCallback callback) {
        this.surfaceCallback = callback;
        if (callback != null && holder != null && holder.getSurface() != null && holder.getSurface().isValid()) {
            callback.onSurfaceReady(true);
        }
    }

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        MPVLib.attachSurface(holder.getSurface());
        if (surfaceCallback != null) surfaceCallback.onSurfaceReady(true);
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        if (surfaceCallback != null) surfaceCallback.onSurfaceReady(false);
        MPVLib.detachSurface();
    }
}
