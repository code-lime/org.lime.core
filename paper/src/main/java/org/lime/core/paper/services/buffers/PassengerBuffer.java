package org.lime.core.paper.services.buffers;

import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import net.minecraft.server.level.ServerPlayer;
import org.lime.core.common.services.buffers.BasePassengerBuffer;

public final class PassengerBuffer implements BasePassengerBuffer<Entity, Player> {
    private final BasePassengerBuffer<Entity, ServerPlayer> delegate;

    public PassengerBuffer(BasePassengerBuffer<Entity, ServerPlayer> delegate) {
        this.delegate = delegate;
    }

    @Override public void beginBuffer() { delegate.beginBuffer(); }
    @Override public void endBuffer() { delegate.endBuffer(); }
    @Override public void next(Entity vehicle, Entity passenger) { delegate.next(vehicle, passenger); }
    @Override public boolean isTracking(Player viewer, Entity vehicle, Entity passenger) {
        return delegate.isTracking(((CraftPlayer)viewer).getHandle(), vehicle, passenger);
    }
    @Override public void close() { delegate.close(); }
}
