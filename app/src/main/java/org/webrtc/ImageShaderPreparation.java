package org.webrtc;

import android.os.SystemClock;
import java.util.function.Supplier;

/** Collects optional image shader compile/link costs only on the renderer thread doing the draw. */
public final class ImageShaderPreparation {
    @FunctionalInterface
    public interface Observer {
        void compiled(long startedNs, long finishedNs, boolean succeeded);
    }

    private static final ThreadLocal<Observer> CURRENT = new ThreadLocal<>();

    private ImageShaderPreparation() {}

    public static Observer swap(Observer observer) {
        Observer previous = CURRENT.get();
        if (observer == null) CURRENT.remove();
        else CURRENT.set(observer);
        return previous;
    }

    static GlShader compile(String vertex, String fragment) {
        Observer observer = CURRENT.get();
        if (observer == null) return new GlShader(vertex, fragment);
        return measure(observer, () -> new GlShader(vertex, fragment));
    }

    static GlShader measure(Supplier<GlShader> compile) {
        Observer observer = CURRENT.get();
        return observer == null ? compile.get() : measure(observer, compile);
    }

    private static GlShader measure(Observer observer, Supplier<GlShader> compile) {
        long started = SystemClock.elapsedRealtimeNanos();
        boolean succeeded = false;
        try {
            GlShader shader = compile.get();
            succeeded = true;
            return shader;
        } finally {
            observer.compiled(started, SystemClock.elapsedRealtimeNanos(), succeeded);
        }
    }
}
