package org.lime.core.paper.services.buffers;

import net.minecraft.network.protocol.BundlerInfo;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;
import org.lime.core.common.api.BindService;
import org.lime.core.common.api.Service;
import org.lime.core.common.services.buffers.PacketEntityBatch;

import java.util.List;

@BindService
public class PacketBundle extends PacketEntityBatch<ServerPlayer, Packet<? super ClientGamePacketListener>> implements Service {
    @Override
    protected int packetLimit() {
        return BundlerInfo.BUNDLE_SIZE_LIMIT;
    }

    @Override
    protected void sendBundle(ServerPlayer player, List<Packet<? super ClientGamePacketListener>> packets) {
        player.connection.send(new ClientboundBundlePacket(packets));
    }

    @Override
    protected @Nullable Iterable<? extends Packet<? super ClientGamePacketListener>> subPackets(Packet<? super ClientGamePacketListener> packet) {
        return packet instanceof ClientboundBundlePacket bundle ? bundle.subPackets() : null;
    }

    @Override
    protected void sendDirect(ServerPlayer player, Packet<? super ClientGamePacketListener> packet) {
        player.connection.send(packet);
    }

    @Override
    protected void checkAccess() {
        if (!Bukkit.isPrimaryThread())
            throw new IllegalStateException("Packet bundle must be used on the server thread");
    }

    public void send(Player player, Packet<? super ClientGamePacketListener> packet) {
        send(((CraftPlayer)player).getHandle(), packet);
    }
}
