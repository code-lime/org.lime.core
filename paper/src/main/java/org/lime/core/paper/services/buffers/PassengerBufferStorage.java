package org.lime.core.paper.services.buffers;

import com.google.inject.Inject;
import com.google.inject.Provider;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.events.PassengerPacketEvent;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Entity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.Nullable;
import org.lime.core.common.api.BindService;
import org.lime.core.common.api.Service;
import org.lime.core.common.services.buffers.EntityPassengers;

import java.util.Collection;
import java.util.List;
import java.util.Set;

@BindService
public class PassengerBufferStorage implements Service, Listener {
    @Inject PacketBundle bundle;
    @Inject Provider<PacketEntityBufferStorage> packetEntities;
    private final Passengers passengers = new Passengers();

    public PassengerBuffer create() {
        return new PassengerBuffer(passengers.create());
    }

    @Override public void unregister() {
        passengers.unregister();
    }

    @EventHandler
    private void on(PlayerQuitEvent event) {
        passengers.disconnect(((CraftPlayer)event.getPlayer()).getHandle());
    }

    public boolean managesMount(Entity entity) {
        return passengers.managesMount(entity);
    }

    public void unpaired(Entity entity, ServerPlayer viewer) {
        passengers.unpaired(entity, viewer);
    }

    @EventHandler
    private void on(PassengerPacketEvent event) {
        if (!passengers.hasPublishedMounts())
            return;

        if (event.packet() instanceof ClientboundSetPassengersPacket mount) {
            event.packet(rewrite(event.viewer(), mount));
        } else if (event.packet() instanceof ClientboundBundlePacket bundle) {
            List<Packet<? super ClientGamePacketListener>> packets = null;
            int unchanged = 0;
            for (var entry : bundle.subPackets()) {
                Packet<? super ClientGamePacketListener> replacement = entry;
                if (entry instanceof ClientboundSetPassengersPacket mount)
                    replacement = rewrite(event.viewer(), mount);
                if (packets == null) {
                    if (replacement == entry) {
                        unchanged++;
                        continue;
                    }
                    packets = new ObjectArrayList<>();
                    var leading = bundle.subPackets().iterator();
                    for (int i = 0; i < unchanged; i++)
                        packets.add(leading.next());
                }
                packets.add(replacement);
            }
            if (packets != null)
                event.packet(new ClientboundBundlePacket(packets));
        }
    }

    private ClientboundSetPassengersPacket rewrite(ServerPlayer viewer, ClientboundSetPassengersPacket packet) {
        if (passengers.explicit(packet))
            return packet;
        int[] original = packet.getPassengers();
        int[] merged = passengers.merge(viewer, packet.getVehicle(), original);
        return original == merged ? packet : passengers.packet(packet.getVehicle(), merged);
    }

    private final class Passengers extends EntityPassengers<Entity, ServerPlayer, ClientboundSetPassengersPacket> {
        @Override protected void checkAccess() {
            if (!Bukkit.isPrimaryThread())
                throw new IllegalStateException("Passenger buffer must be used on the server thread");
        }

        @Override protected boolean valid(Entity entity) {
            var handle = ((CraftEntity)entity).getHandle();
            return !handle.isRemoved() && handle.level() instanceof ServerLevel level
                    && level.getServer().getLevel(level.dimension()) == level
                    && (entity.isValid() || isPacket(entity))
                    && (!(handle instanceof ServerPlayer player) || player.connection.isAcceptingMessages() && player.isAlive());
        }

        @Override protected boolean sameWorld(Entity first, Entity second) {
            return first.getWorld() == second.getWorld();
        }

        @Override protected int id(Entity entity) {
            return entity.getEntityId();
        }

        @Override protected @Nullable ServerPlayer player(Entity entity) {
            return ((CraftEntity)entity).getHandle() instanceof ServerPlayer player ? player : null;
        }

        @Override protected boolean isPacket(Entity entity) {
            return packetEntities.get().isPacketEntity(entity);
        }

        @Override protected void collectViewers(Entity entity, Set<ServerPlayer> viewers) {
            Collection<ServerPlayer> synthetic = packetEntities.get().packetViewers(entity);
            if (synthetic != null) {
                viewers.addAll(synthetic);
                return;
            }
            var level = (ServerLevel)((CraftEntity)entity).getHandle().level();
            var tracked = level.getChunkSource().chunkMap.entityMap.get(entity.getEntityId());
            if (tracked == null)
                return;
            for (var connection : tracked.seenBy)
                viewers.add(connection.getPlayer());
        }

        @Override protected List<? extends Entity> nativePassengers(Entity vehicle) {
            return vehicle.getPassengers();
        }

        @Override protected PacketBundle batch() {
            return bundle;
        }

        @Override protected ClientboundSetPassengersPacket packet(int vehicleId, int[] passengers) {
            var buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                buffer.writeVarInt(vehicleId);
                buffer.writeVarIntArray(passengers);
                return ClientboundSetPassengersPacket.STREAM_CODEC.decode(buffer);
            } finally {
                buffer.release();
            }
        }

    }
}
