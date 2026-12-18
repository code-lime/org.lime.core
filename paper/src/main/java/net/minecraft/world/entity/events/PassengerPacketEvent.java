package net.minecraft.world.entity.events;

import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

/** Fired for mount and bundle packets before the connection hands them to its encoder. */
public class PassengerPacketEvent extends Event {
    private static final HandlerList HANDLER_LIST = new HandlerList();

    private final ServerPlayer viewer;
    private Packet<?> packet;

    public PassengerPacketEvent(ServerPlayer viewer, Packet<?> packet) {
        super(!Bukkit.isPrimaryThread());
        this.viewer = viewer;
        this.packet = packet;
    }

    public static Packet<?> execute(Connection connection, Packet<?> packet) {
        if (!(packet instanceof ClientboundSetPassengersPacket || packet instanceof ClientboundBundlePacket)
                || !(connection.getPacketListener() instanceof ServerGamePacketListenerImpl game))
            return packet;

        var event = new PassengerPacketEvent(game.getPlayer(), packet);
        Bukkit.getPluginManager().callEvent(event);
        return event.packet;
    }

    public ServerPlayer viewer() {
        return viewer;
    }

    public Packet<?> packet() {
        return packet;
    }

    public void packet(Packet<?> packet) {
        this.packet = packet;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLER_LIST;
    }

    public static HandlerList getHandlerList() {
        return HANDLER_LIST;
    }
}
