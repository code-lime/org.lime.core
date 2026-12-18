package org.lime.core.fabric.services.buffers;

import com.google.inject.Inject;
import com.google.inject.Provider;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;
import org.lime.core.common.api.BindService;
import org.lime.core.common.api.Service;
import org.lime.core.common.services.buffers.EntityPassengers;
import org.lime.core.common.utils.Disposable;
import org.lime.core.fabric.hooks.EntityPassengerHook;

import java.util.Collection;
import java.util.List;
import java.util.Set;

@BindService
public class PassengerBufferStorage extends EntityPassengers<Entity, ServerPlayer, ClientboundSetPassengersPacket>
        implements Service {
    @Inject MinecraftServer server;
    @Inject PacketBundle bundle;
    @Inject Provider<PacketEntityBufferStorage> packetEntities;

    @Override
    public Disposable register() {
        EntityPassengerHook.EVENT.register(this::rewrite);
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> disconnect(handler.getPlayer()));
        return Disposable.empty();
    }

    private final class FabricBuffer extends Buffer implements PassengerBuffer {}

    @Override
    public PassengerBuffer create() {
        return registerBuffer(new FabricBuffer());
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private Packet<?> rewrite(ServerPlayer viewer, Packet<?> packet) {
        if (!hasPublishedMounts()) return packet;
        if (packet instanceof ClientboundSetPassengersPacket mount)
            return rewrite(viewer, mount);
        if (!(packet instanceof ClientboundBundlePacket bundle)) return packet;

        List<Packet<? super ClientGamePacketListener>> packets = null;
        int unchanged = 0;
        for (var entry : bundle.subPackets()) {
            Packet<? super ClientGamePacketListener> replacement = entry;
            if (entry instanceof ClientboundSetPassengersPacket mount)
                replacement = rewrite(viewer, mount);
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
        return packets == null ? bundle : new ClientboundBundlePacket((Iterable)packets);
    }

    private ClientboundSetPassengersPacket rewrite(ServerPlayer viewer, ClientboundSetPassengersPacket packet) {
        if (explicit(packet)) return packet;
        int[] original = packet.getPassengers();
        int[] merged = merge(viewer, packet.getVehicle(), original);
        return original == merged ? packet : packet(packet.getVehicle(), merged);
    }

    @Override
    protected void checkAccess() {
        if (!server.isSameThread())
            throw new IllegalStateException("Passenger buffer requires the server thread");
    }

    @Override
    protected boolean valid(Entity entity) {
        return entity.isAlive() && entity.level() instanceof ServerLevel level && server.getLevel(level.dimension()) == level
                && (isPacket(entity) || level.getEntity(entity.getId()) == entity)
                && (!(entity instanceof ServerPlayer player) || player.connection.isAcceptingMessages());
    }

    @Override
    protected boolean sameWorld(Entity first, Entity second) { return first.level() == second.level(); }

    @Override
    protected int id(Entity entity) { return entity.getId(); }

    @Override
    protected @Nullable ServerPlayer player(Entity entity) { return entity instanceof ServerPlayer player ? player : null; }

    @Override
    protected boolean isPacket(Entity entity) { return packetEntities.get().isPacketEntity(entity); }

    @Override
    protected void collectViewers(Entity entity, Set<ServerPlayer> viewers) {
        Collection<ServerPlayer> audience = packetEntities.get().packetViewers(entity);
        if (audience == null)
            audience = PlayerLookup.tracking(entity);
        for (ServerPlayer player : audience)
            if (player.connection.isAcceptingMessages())
                viewers.add(player);
    }

    @Override
    protected List<Entity> nativePassengers(Entity vehicle) { return vehicle.getPassengers(); }

    @Override
    protected PacketBundle batch() { return bundle; }

    @Override
    protected ClientboundSetPassengersPacket packet(int vehicleId, int[] passengers) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buffer.writeVarInt(vehicleId);
            buffer.writeVarIntArray(passengers);
            //#switch PROPERTIES.versionMinecraft
            //#caseof 1.20.1
            return new ClientboundSetPassengersPacket(buffer);
            //#default
            //OF//            return ClientboundSetPassengersPacket.STREAM_CODEC.decode(buffer);
            //#endswitch
        } finally {
            buffer.release();
        }
    }
}
