package org.lime.core.common.services.buffers;

import it.unimi.dsi.fastutil.objects.ObjectArrayFIFOQueue;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.Reference2ObjectLinkedOpenHashMap;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.lime.core.common.utils.Disposable;
import org.lime.core.common.utils.execute.Action0;

import java.util.List;
import java.util.function.Consumer;

/** Shared, nestable outbound packet buffer with an independent session per calling thread and no cross-thread ordering guarantee. */
public abstract class PacketEntityBatch<Viewer, Packet> {
    private record Confirmation(int index, Action0 action) {}

    private static final class Queue<Packet> extends ObjectArrayList<Packet> {
        private @Nullable ObjectArrayFIFOQueue<Confirmation> confirmations;

        private void add(Packet packet, @Nullable Action0 afterSuccess) {
            if (afterSuccess != null) {
                if (confirmations == null)
                    confirmations = new ObjectArrayFIFOQueue<>();
                confirmations.enqueue(new Confirmation(size(), afterSuccess));
            }
            add(packet);
        }

        private void confirm(int to) {
            if (confirmations != null)
                while (!confirmations.isEmpty() && confirmations.first().index() < to)
                    confirmations.dequeue().action().invoke();
        }
    }

    private static final class Session<Viewer, Packet> {
        private final Reference2ObjectLinkedOpenHashMap<Viewer, Queue<Packet>> packets = new Reference2ObjectLinkedOpenHashMap<>();
        private final Reference2ObjectLinkedOpenHashMap<Object, Action0> beforeFlushActions = new Reference2ObjectLinkedOpenHashMap<>();
        private int depth;
        private boolean flushing;
    }

    private final ThreadLocal<Session<Viewer, Packet>> sessions = new ThreadLocal<>();

    protected abstract int packetLimit();
    protected abstract void sendBundle(@NotNull Viewer viewer, @NotNull List<Packet> packets);
    protected abstract @Nullable Iterable<? extends Packet> subPackets(@NotNull Packet packet);
    protected abstract void sendDirect(@NotNull Viewer viewer, @NotNull Packet packet);

    /** Opens or nests the buffer on the calling thread. */
    public void beginBuffer() {
        Session<Viewer, Packet> session = sessions.get();
        if (session == null) {
            session = new Session<>();
            sessions.set(session);
        }
        session.depth++;
    }

    /** Closes one buffer level on the calling thread. */
    public void endBuffer() {
        Session<Viewer, Packet> session = sessions.get();
        if (session == null || (session.flushing && session.depth == 1))
            throw new IllegalStateException("Packet buffer is not buffering");
        if (session.depth > 1) {
            session.depth--;
            return;
        }
        session.flushing = true;
        try {
            for (Action0 action : session.beforeFlushActions.values())
                action.invoke();
            finish(session);
        } finally {
            sessions.remove();
        }
    }

    /** Runs once per owner, after collection and before the outermost buffer sends its packets. */
    public void beforeFlush(@NotNull Object owner, @NotNull Action0 action) {
        Session<Viewer, Packet> session = sessions.get();
        if (session == null || session.flushing)
            throw new IllegalStateException("Packet buffer is not collecting before-flush actions");
        session.beforeFlushActions.put(owner, action);
    }

    /** Opens a scope that must be closed exactly once, in LIFO order, on the thread that opened it. */
    public @NotNull Disposable use() {
        beginBuffer();
        Thread owner = Thread.currentThread();
        return () -> {
            if (Thread.currentThread() != owner)
                throw new IllegalStateException("Packet buffer scope must be closed on its opening thread");
            endBuffer();
        };
    }

    public boolean isActive() {
        return sessions.get() != null;
    }

    public void send(@NotNull Viewer viewer, @NotNull Packet packet) {
        send(viewer, packet, null);
    }

    public void send(@NotNull Viewer viewer, @NotNull Packet packet, @Nullable Action0 afterSuccess) {
        Session<Viewer, Packet> session = sessions.get();
        if (session == null) {
            sendDirect(viewer, packet);
            if (afterSuccess != null)
                afterSuccess.invoke();
        } else {
            forEachLeaf(packet, leaf -> session.packets.computeIfAbsent(viewer, ignored -> new Queue<>()).add(leaf, afterSuccess));
        }
    }

    public void sendLeaves(@NotNull Viewer viewer, @NotNull Iterable<? extends Packet> values) {
        Session<Viewer, Packet> session = sessions.get();
        if (session == null) {
            for (Packet packet : values)
                sendDirect(viewer, packet);
        } else {
            for (Packet packet : values)
                session.packets.computeIfAbsent(viewer, ignored -> new Queue<>()).add(packet, null);
        }
    }

    public @NotNull List<Packet> flatten(@NotNull Iterable<? extends Packet> values) {
        List<Packet> flattened = new ObjectArrayList<>();
        for (Packet packet : values)
            forEachLeaf(packet, flattened::add);
        return flattened;
    }

    public void forEachLeaf(@NotNull Packet packet, @NotNull Consumer<? super Packet> action) {
        Iterable<? extends Packet> values = subPackets(packet);
        if (values == null) {
            action.accept(packet);
            return;
        }
        for (Packet value : values)
            forEachLeaf(value, action);
    }

    private void finish(Session<Viewer, Packet> session) {
        while (!session.packets.isEmpty()) {
            Viewer viewer = session.packets.firstKey();
            Queue<Packet> values = session.packets.removeFirst();
            try {
                sendBundles(viewer, values);
            } finally {
                values.confirmations = null;
            }
        }
    }

    private void sendBundles(@NotNull Viewer viewer, @NotNull Queue<Packet> values) {
        int packetLimit = packetLimit();
        if (packetLimit <= 0)
            throw new IllegalArgumentException("Packet limit must be positive");
        for (int from = 0; from < values.size();) {
            int to = from + Math.min(packetLimit, values.size() - from);
            sendBundle(viewer, from == 0 && to == values.size() ? values : values.subList(from, to));
            values.confirm(to);
            from = to;
        }
    }
}
