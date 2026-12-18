package org.lime.core.fabric.services.buffers;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.lime.core.common.services.buffers.BasePassengerBuffer;

public interface PassengerBuffer extends BasePassengerBuffer<Entity, ServerPlayer> {}
