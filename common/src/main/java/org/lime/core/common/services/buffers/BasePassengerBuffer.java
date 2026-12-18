package org.lime.core.common.services.buffers;

import org.lime.core.common.utils.Disposable;

/** Each pass replaces this buffer's links. The outermost packet bundle publishes the combined result. */
public interface BasePassengerBuffer<E, V> extends Disposable {
    void beginBuffer();
    void endBuffer();
    void next(E vehicle, E passenger);

    /** Checks the published link across buffers, not pending declarations. Closed buffers return false. */
    boolean isTracking(V viewer, E vehicle, E passenger);

    default Disposable use() {
        beginBuffer();
        return this::endBuffer;
    }
}
