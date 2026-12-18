package org.lime.core.fabric.services.buffers;

import com.google.inject.Inject;
import net.minecraft.network.protocol.BundlerInfo;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;
import org.lime.core.common.api.BindService;
import org.lime.core.common.api.Service;
import org.lime.core.common.services.buffers.PacketEntityBatch;

import java.util.List;

@BindService
public class PacketBundle extends PacketEntityBatch<ServerPlayer, Packet<?>> implements Service {
    @Inject MinecraftServer server;

    @Override
    protected int packetLimit() {
        return BundlerInfo.BUNDLE_SIZE_LIMIT;
    }

    @Override
    @SuppressWarnings({"rawtypes", "unchecked"})
    protected void sendBundle(ServerPlayer player, List<Packet<?>> packets) {
        player.connection.send(new ClientboundBundlePacket((Iterable) packets));
    }

    @Override
    protected @Nullable Iterable<? extends Packet<?>> subPackets(Packet<?> packet) {
        return packet instanceof ClientboundBundlePacket bundle ? bundle.subPackets() : null;
    }

    @Override
    protected void sendDirect(ServerPlayer player, Packet<?> packet) {
        player.connection.send(packet);
    }

    @Override
    protected void checkAccess() {
        if (!server.isSameThread())
            throw new IllegalStateException("Packet bundle requires the server thread");
    }
}
