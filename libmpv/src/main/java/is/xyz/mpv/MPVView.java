package is.xyz.mpv;

import android.content.Context;
import android.util.AttributeSet;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import androidx.annotation.NonNull;

public class MPVView extends SurfaceView implements SurfaceHolder.Callback {

    private SurfaceHolder holder;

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

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        MPVLib.attachSurface(holder.getSurface());
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        MPVLib.detachSurface();
    }
}
