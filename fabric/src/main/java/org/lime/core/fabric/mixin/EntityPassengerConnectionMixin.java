package org.lime.core.fabric.mixin;

import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.lime.core.fabric.hooks.EntityPassengerHook;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(Connection.class)
public abstract class EntityPassengerConnectionMixin {
    @ModifyVariable(method = "sendPacket", at = @At("HEAD"), argsOnly = true)
    private Packet<?> lime$mergePassengers(Packet<?> packet) {
        if (!(packet instanceof ClientboundSetPassengersPacket || packet instanceof ClientboundBundlePacket)
                || !(((Connection)(Object)this).getPacketListener() instanceof ServerGamePacketListenerImpl listener))
            return packet;

        return EntityPassengerHook.EVENT.invoker().rewrite(listener.getPlayer(), packet);
    }
}
