package org.lime.core.common.services.buffers;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.lime.core.common.utils.Disposable;
import org.lime.core.common.utils.execute.Action0;

/** Server-thread-confined registry and lifecycle for packet entities. */
public abstract class PacketEntityStorage<Entity, Attachment, Cache,
        EntityTracker extends PacketEntityStorage.Tracker<Cache>> implements Disposable {
    private record Entry<Entity, Value>(@NotNull Entity entity, @NotNull Value value) {}

    private final Int2ObjectOpenHashMap<Entry<Entity, Attachment>> pending = new Int2ObjectOpenHashMap<>();
    private final Int2ObjectOpenHashMap<Entry<Entity, EntityTracker>> trackers = new Int2ObjectOpenHashMap<>();
    private boolean closed;

    protected abstract void checkAccess();

    protected abstract int entityId(@NotNull Entity entity);

    protected abstract @NotNull EntityTracker createTracker(@NotNull Entity entity, @NotNull Attachment attachment);

    protected abstract void discardEntity(@NotNull Entity entity);

    protected abstract @NotNull Cache createCache();

    public void attach(@NotNull Entity entity, @NotNull Attachment attachment) {
        checkOpen();
        int id = entityId(entity);
        if (pending.putIfAbsent(id, new Entry<>(entity, attachment)) != null)
            throw duplicate("attachment", id);
    }

    /** Registers the tracker created by an entity spawn and cleans up atomically on failure. */
    public <Type extends Entity> @NotNull Type registerSpawn(@NotNull Type entity, @NotNull Action0 initializer) {
        checkOpen();
        int id = entityId(entity);
        @Nullable EntityTracker tracker = null;
        boolean registered = false;
        try {
            initializer.invoke();
            Attachment attachment = takeAttachment(id, entity);
            if (attachment == null)
                throw new IllegalStateException("Packet entity context not attached");
            tracker = createTracker(entity, attachment);
            if (trackers.putIfAbsent(id, new Entry<>(entity, tracker)) != null)
                throw duplicate("tracker", id);
            registered = true;
            return entity;
        } finally {
            if (!registered) {
                cancelAttachment(id, entity);
                try {
                    if (tracker != null)
                        tracker.close();
                } finally {
                    discardEntity(entity);
                }
            }
        }
    }

    public @Nullable EntityTracker tracker(int id) {
        checkAccess();
        Entry<Entity, EntityTracker> entry = closed ? null : trackers.get(id);
        return entry == null ? null : entry.value();
    }

    public @Nullable EntityTracker tracker(@NotNull Entity entity) {
        checkAccess();
        if (closed)
            return null;
        Entry<Entity, EntityTracker> entry = trackers.get(entityId(entity));
        return entry != null && entry.entity() == entity ? entry.value() : null;
    }

    /** Synchronizes the supplied entities using one fresh cache for the complete pass. */
    public void synchronize(@NotNull Iterable<? extends Entity> entities) {
        checkAccess();
        if (closed)
            return;

        Cache cache = createCache();
        for (Entity entity : entities) {
            Entry<Entity, EntityTracker> entry = trackers.get(entityId(entity));
            if (entry != null && entry.entity() == entity)
                entry.value().synchronize(cache);
        }
    }

    public void remove(@NotNull Entity entity) {
        checkAccess();
        if (closed)
            return;
        int id = entityId(entity);
        cancelAttachment(id, entity);
        Entry<Entity, EntityTracker> entry = trackers.get(id);
        if (entry == null || entry.entity() != entity || !trackers.remove(id, entry))
            return;
        entry.value().close();
    }

    /** Detaches a self-closing tracker without invoking close recursively. */
    public void detach(@NotNull Entity entity, @NotNull EntityTracker tracker) {
        checkAccess();
        if (closed)
            return;
        int id = entityId(entity);
        Entry<Entity, EntityTracker> entry = trackers.get(id);
        if (entry != null && entry.entity() == entity && entry.value() == tracker)
            trackers.remove(id, entry);
    }

    @Override
    public void close() {
        checkAccess();
        if (closed)
            return;
        closed = true;
        pending.clear();

        while (!trackers.isEmpty()) {
            var iterator = trackers.values().iterator();
            EntityTracker tracker = iterator.next().value();
            iterator.remove();
            tracker.close();
        }
    }

    private @Nullable Attachment takeAttachment(int id, @NotNull Entity entity) {
        Entry<Entity, Attachment> entry = pending.get(id);
        return entry != null && entry.entity() == entity && pending.remove(id, entry)
                ? entry.value()
                : null;
    }

    private void cancelAttachment(int id, @NotNull Entity entity) {
        Entry<Entity, Attachment> entry = pending.get(id);
        if (entry != null && entry.entity() == entity)
            pending.remove(id, entry);
    }

    private void checkOpen() {
        checkAccess();
        if (closed)
            throw new IllegalStateException("Packet entity storage is closed");
    }

    private static @NotNull IllegalStateException duplicate(@NotNull String value, int entityId) {
        return new IllegalStateException("Duplicate packet entity " + value + " for id " + entityId);
    }

    public interface Tracker<Cache> extends Disposable {
        void synchronize(@NotNull Cache cache);
    }
}
