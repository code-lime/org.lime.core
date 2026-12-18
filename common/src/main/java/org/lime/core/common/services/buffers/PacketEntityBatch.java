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

/** Shared, nestable outbound packet buffer for the core. */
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

    private final Reference2ObjectLinkedOpenHashMap<Viewer, Queue<Packet>> packets = new Reference2ObjectLinkedOpenHashMap<>();
    private final Reference2ObjectLinkedOpenHashMap<Object, Action0> beforeFlushActions = new Reference2ObjectLinkedOpenHashMap<>();
    private int depth;
    private boolean flushing;

    protected abstract int packetLimit();
    protected abstract void sendBundle(@NotNull Viewer viewer, @NotNull List<Packet> packets);
    protected abstract @Nullable Iterable<? extends Packet> subPackets(@NotNull Packet packet);
    protected abstract void sendDirect(@NotNull Viewer viewer, @NotNull Packet packet);
    protected abstract void checkAccess();

    public void beginBuffer() {
        checkAccess();
        depth++;
    }

    public void endBuffer() {
        checkAccess();
        if (depth == 0 || (flushing && depth == 1))
            throw new IllegalStateException("Packet buffer is not buffering");
        if (depth > 1) {
            depth--;
            return;
        }
        flushing = true;
        try {
            for (Action0 action : beforeFlushActions.values())
                action.invoke();
            finish();
        } finally {
            packets.clear();
            beforeFlushActions.clear();
            depth = 0;
            flushing = false;
        }
    }

    /** Runs once per owner, after collection and before the outermost buffer sends its packets. */
    public void beforeFlush(@NotNull Object owner, @NotNull Action0 action) {
        checkAccess();
        if (depth == 0 || flushing)
            throw new IllegalStateException("Packet buffer is not collecting before-flush actions");
        beforeFlushActions.put(owner, action);
    }

    public @NotNull Disposable use() {
        beginBuffer();
        return this::endBuffer;
    }

    public boolean isActive() {
        checkAccess();
        return depth > 0;
    }

    public void send(@NotNull Viewer viewer, @NotNull Packet packet) {
        send(viewer, packet, null);
    }

    public void send(@NotNull Viewer viewer, @NotNull Packet packet, @Nullable Action0 afterSuccess) {
        checkAccess();
        if (depth == 0) {
            sendLeaf(viewer, packet, afterSuccess);
        } else {
            forEachLeaf(packet, leaf -> sendLeaf(viewer, leaf, afterSuccess));
        }
    }

    public void sendLeaves(@NotNull Viewer viewer, @NotNull Iterable<? extends Packet> values) {
        checkAccess();
        for (Packet packet : values)
            sendLeaf(viewer, packet, null);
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

    private void sendLeaf(@NotNull Viewer viewer, @NotNull Packet packet, @Nullable Action0 afterSuccess) {
        if (depth > 0) {
            packets.computeIfAbsent(viewer, ignored -> new Queue<>()).add(packet, afterSuccess);
        } else {
            sendDirect(viewer, packet);
            if (afterSuccess != null)
                afterSuccess.invoke();
        }
    }

    private void finish() {
        while (!packets.isEmpty()) {
            Viewer viewer = packets.firstKey();
            Queue<Packet> values = packets.removeFirst();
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
