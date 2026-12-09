package is.xyz.mpv;

import android.content.Context;
import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MPVLib {

    static {
        try {
            System.loadLibrary("c++_shared");
        } catch (UnsatisfiedLinkError ignored) {
        }
        try {
            System.loadLibrary("mpv");
        } catch (UnsatisfiedLinkError ignored) {
        }
        try {
            System.loadLibrary("player");
        } catch (UnsatisfiedLinkError ignored) {
        }
    }

    public static native void create(Context context);

    public static native void init();

    public static native void destroy();

    public static native void attachSurface(Surface surface);

    public static native void detachSurface();

    public static native void command(String[] cmd);

    public static native int setOptionString(String name, String value);

    public static native Object getPropertyInt(String property) throws IllegalArgumentException;

    public static native Object getPropertyBoolean(String property) throws IllegalArgumentException;

    public static native Object getPropertyString(String property) throws IllegalArgumentException;

    public static native Object getPropertyDouble(String property) throws IllegalArgumentException;

    public static native void setPropertyInt(String property, int value) throws IllegalArgumentException;

    public static native void setPropertyBoolean(String property, boolean value) throws IllegalArgumentException;

    public static native void setPropertyString(String property, @NonNull String value) throws IllegalArgumentException;

    public static native void setPropertyDouble(String property, double value) throws IllegalArgumentException;

    public static native void observeProperty(String property, int format);

    public static native int setOptionInt(String name, int value);

    public static native int setOptionString2(String name, String value, int flags);

    // Property observation formats
    public static final int MPV_FORMAT_NONE = 0;
    public static final int MPV_FORMAT_STRING = 1;
    public static final int MPV_FORMAT_OSD_STRING = 2;
    public static final int MPV_FORMAT_FLAG = 3;
    public static final int MPV_FORMAT_INT64 = 4;
    public static final int MPV_FORMAT_DOUBLE = 5;

    // Log levels
    public static final int MPV_LOG_LEVEL_NONE = 0;
    public static final int MPV_LOG_LEVEL_FATAL = 10;
    public static final int MPV_LOG_LEVEL_ERROR = 20;
    public static final int MPV_LOG_LEVEL_WARN = 30;
    public static final int MPV_LOG_LEVEL_INFO = 40;
    public static final int MPV_LOG_LEVEL_V = 50;
    public static final int MPV_LOG_LEVEL_DEBUG = 60;
    public static final int MPV_LOG_LEVEL_TRACE = 70;

    // Event observer
    private static final List<EventObserver> observers = new ArrayList<>();

    // Log observer
    private static final List<LogObserver> logObservers = new ArrayList<>();

    public static void addObserver(EventObserver observer) {
        synchronized (observers) {
            observers.add(observer);
        }
    }

    public static void removeObserver(EventObserver observer) {
        synchronized (observers) {
            observers.remove(observer);
        }
    }

    public static void addLogObserver(LogObserver observer) {
        synchronized (logObservers) {
            logObservers.add(observer);
        }
    }

    public static void removeLogObserver(LogObserver observer) {
        synchronized (logObservers) {
            logObservers.remove(observer);
        }
    }

    // mpv event ID constants
    private static final String[] EVENT_NAMES = {
        "none", "shutdown", "log-message", "get-property-reply",
        "set-property-reply", "command-reply", "start-file", "end-file",
        "file-loaded", "tracks-changed", "track-switched", "idle",
        "pause", "unpause", "tick", "script-input-dispatch",
        "client-message", "video-reconfig", "audio-reconfig", "metadata-update",
        "seek", "playback-restart", "property-change", "chapter-change",
        "queue-overflow", "hook"
    };

    // Called from JNI (int event ID variant)
    @SuppressWarnings("unused")
    public static void event(int eventId) {
        String name = (eventId >= 0 && eventId < EVENT_NAMES.length) ? EVENT_NAMES[eventId] : "unknown-" + eventId;
        event(name);
    }

    // Called from JNI
    @SuppressWarnings("unused")
    public static void event(String event) {
        synchronized (observers) {
            for (EventObserver o : observers) o.event(event);
        }
    }

    // Called from JNI
    @SuppressWarnings("unused")
    public static void eventProperty(String property, long value) {
        synchronized (observers) {
            for (EventObserver o : observers) o.eventProperty(property, value);
        }
    }

    // Called from JNI
    @SuppressWarnings("unused")
    public static void eventProperty(String property, boolean value) {
        synchronized (observers) {
            for (EventObserver o : observers) o.eventProperty(property, value);
        }
    }

    // Called from JNI
    @SuppressWarnings("unused")
    public static void eventProperty(String property, double value) {
        synchronized (observers) {
            for (EventObserver o : observers) o.eventProperty(property, value);
        }
    }

    // Called from JNI
    @SuppressWarnings("unused")
    public static void eventProperty(String property, String value) {
        synchronized (observers) {
            for (EventObserver o : observers) o.eventProperty(property, value);
        }
    }

    // Called from JNI
    @SuppressWarnings("unused")
    public static void eventProperty(String property) {
        synchronized (observers) {
            for (EventObserver o : observers) o.eventProperty(property);
        }
    }

    // Called from JNI
    @SuppressWarnings("unused")
    public static void logMessage(String prefix, int level, String text) {
        synchronized (logObservers) {
            for (LogObserver o : logObservers) o.logMessage(prefix, level, text);
        }
    }

    public interface EventObserver {
        void event(@NonNull String eventId);

        void eventProperty(@NonNull String property, long value);

        void eventProperty(@NonNull String property, boolean value);

        void eventProperty(@NonNull String property, double value);

        void eventProperty(@NonNull String property, @NonNull String value);

        void eventProperty(@NonNull String property);
    }

    public interface LogObserver {
        void logMessage(@NonNull String prefix, int level, @NonNull String text);
    }

    // Helper methods
    public static void setLogLevel(int level) {
        setOptionString("msg-level", "all=" + logLevelToString(level));
    }

    private static String logLevelToString(int level) {
        if (level <= MPV_LOG_LEVEL_FATAL) return "fatal";
        if (level <= MPV_LOG_LEVEL_ERROR) return "error";
        if (level <= MPV_LOG_LEVEL_WARN) return "warn";
        if (level <= MPV_LOG_LEVEL_INFO) return "info";
        if (level <= MPV_LOG_LEVEL_V) return "v";
        if (level <= MPV_LOG_LEVEL_DEBUG) return "debug";
        return "trace";
    }
}
