package org.lime.core.common.services.buffers;

import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Per-pass identity-level cache of the immutable players tracking a chunk. */
public final class PacketEntityTrackingCache<Level, Chunk, Viewer> {
    private final Reference2ObjectOpenHashMap<Level, Map<Chunk, List<Viewer>>> values =
            new Reference2ObjectOpenHashMap<>();

    public @NotNull List<Viewer> get(@NotNull Level level, @NotNull Chunk chunk, @NotNull Supplier<? extends @NotNull List<Viewer>> loader) {
        return values.computeIfAbsent(level, ignored -> new Object2ObjectOpenHashMap<>())
                .computeIfAbsent(chunk, ignored -> loader.get());
    }
}
