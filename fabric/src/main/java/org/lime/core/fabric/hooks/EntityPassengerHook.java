package org.lime.core.fabric.hooks;

import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.EventFactory;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerPlayer;

public interface EntityPassengerHook {
    Event<EntityPassengerHook> EVENT = EventFactory.createArrayBacked(EntityPassengerHook.class,
            hooks -> (viewer, packet) -> {
                for (EntityPassengerHook hook : hooks)
                    packet = hook.rewrite(viewer, packet);
                return packet;
            });

    Packet<?> rewrite(ServerPlayer viewer, Packet<?> packet);
}
