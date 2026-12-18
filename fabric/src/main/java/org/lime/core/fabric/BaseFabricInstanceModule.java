package org.lime.core.fabric;

//#switch PROPERTIES.versionAdventurePlatform
//#caseofregex ^5\.[0-9]+\.[0-9]+$
import net.kyori.adventure.platform.fabric.FabricAudiences;
import net.kyori.adventure.platform.fabric.FabricServerAudiences;
//#default
//OF//import net.kyori.adventure.platform.modcommon.MinecraftAudiences;
//OF//import net.kyori.adventure.platform.modcommon.MinecraftServerAudiences;
//#endswitch
import com.mojang.authlib.minecraft.MinecraftSessionService;
import com.google.inject.TypeLiteral;
import net.kyori.adventure.platform.AudienceProvider;
import net.minecraft.commands.Commands;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerAdvancementManager;
import net.minecraft.server.ServerScoreboard;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.scores.Scoreboard;
import org.apache.commons.lang3.reflect.TypeUtils;
import org.lime.core.common.BaseInstanceModule;
import org.lime.core.common.services.InstancesUtility;
import org.lime.core.common.services.ScheduleTaskService;
import org.lime.core.common.services.UnsafeMappingsUtility;
import org.lime.core.common.services.buffers.BaseEntityBufferStorage;
import org.lime.core.common.services.buffers.BasePacketEntityBufferStorage;
import org.lime.core.common.services.memories.BaseConnectionStorageService;
import org.lime.core.common.services.skins.BaseSkinsCache;
import org.lime.core.common.utils.Lazy;
import org.lime.core.fabric.commands.NativeCommandConsumerFactory;
import org.lime.core.fabric.services.BungeeApi;
import org.lime.core.fabric.services.ConnectionStorageService;
import org.lime.core.fabric.services.SkinsCache;
import org.lime.core.fabric.services.buffers.EntityBufferStorage;
import org.lime.core.fabric.services.buffers.PacketBundle;
import org.lime.core.fabric.services.buffers.PacketEntityBufferStorage;
import org.lime.core.fabric.services.buffers.PassengerBufferStorage;
import org.lime.core.fabric.utils.RegistryUtils;
import org.lime.core.fabric.utils.adapters.FabricGsonTypeAdapters;

public class BaseFabricInstanceModule
        extends BaseInstanceModule<BaseFabricMod> {
    private final Lazy<NativeCommandConsumerFactory> nativeLazy;

    public BaseFabricInstanceModule(BaseFabricMod instance) {
        super(instance);
        nativeLazy = Lazy.of(() -> new NativeCommandConsumerFactory(instance.server));
    }

    @Override
    protected UnsafeMappingsUtility mappings() {
        //#switch PROPERTIES.versionMinecraft
        //#caseofregex ^1\.(20\.1|21\.[0-9]+)$
        return FabricUnsafeMappingsUtility.instance();
        //#default
        //OF//        return UnsafeMappingsUtility.EMPTY;
        //#endswitch
    }
    @Override
    protected NativeCommandConsumerFactory nativeCommandFactory() {
        return nativeLazy.value();
    }

    @Override
    protected Class<? extends InstancesUtility> instancesUtility() {
        return FabricInstancesUtility.class;
    }
    @Override
    protected Class<? extends FabricGsonTypeAdapters> gsonTypeAdapters() {
        return FabricGsonTypeAdapters.class;
    }

    @Override
    protected void configure() {
        super.configure();

        bind(BaseFabricMod.class).toInstance(instance);

        bind(MinecraftServer.class).toInstance(instance.server);

        //#switch PROPERTIES.versionAdventurePlatform
        //#caseofregex ^5\.[0-9]+\.[0-9]+$
        bindMappedCast(FabricServerAudiences.class, FabricAudiences.class, MinecraftServer.class, FabricServerAudiences::of);
        bindCast(AudienceProvider.class, FabricServerAudiences.class);
        //#default
        //OF//        bindMappedCast(MinecraftServerAudiences.class, MinecraftAudiences.class, MinecraftServer.class, MinecraftServerAudiences::of);
        //OF//        bindCast(AudienceProvider.class, MinecraftServerAudiences.class);
        //#endswitch
        bindMapped(PlayerList.class, MinecraftServer.class, MinecraftServer::getPlayerList);
        bindMappedCast(ServerLevel.class, Level.class, MinecraftServer.class, MinecraftServer::overworld);
        bindMappedCast(ServerScoreboard.class, Scoreboard.class, MinecraftServer.class, MinecraftServer::getScoreboard);
        bindMapped(RegistryAccess.class, MinecraftServer.class, MinecraftServer::registryAccess);
        RegistryUtils.nmsRegistries(instance.server.registryAccess()).forEach(registry -> {
            @SuppressWarnings({"unchecked", "rawtypes"})
            TypeLiteral<Registry<?>> type = (TypeLiteral)TypeLiteral.get(TypeUtils.parameterize(Registry.class, registry.type().getType()));
            bind(type).toInstance(registry.registry());
        });
        bindMapped(Commands.class, MinecraftServer.class, MinecraftServer::getCommands);
        bindMapped(ServerAdvancementManager.class, MinecraftServer.class, MinecraftServer::getAdvancements);
        bindMapped(RecipeManager.class, MinecraftServer.class, MinecraftServer::getRecipeManager);
        bindMapped(ResourceManager.class, MinecraftServer.class, MinecraftServer::getResourceManager);
        bindMapped(StructureTemplateManager.class, MinecraftServer.class, MinecraftServer::getStructureManager);

        //#switch PROPERTIES.versionMinecraft
        //#caseofregex ^1\.(20\.1|21\.[0-8])$
        bindMapped(MinecraftSessionService.class, MinecraftServer.class, MinecraftServer::getSessionService);
        //#default
        //OF//        bindMapped(MinecraftSessionService.class, MinecraftServer.class, v -> v.services().sessionService());
        //#endswitch

        bind(ScheduleTaskService.class).toInstance(instance.scheduleTaskService);
        bind(NativeCommandConsumerFactory.class).toInstance(nativeCommandFactory());

        bindCast(new TypeLiteral<BaseEntityBufferStorage<?,?>>() {}, EntityBufferStorage.class);
        bindCast(new TypeLiteral<BasePacketEntityBufferStorage<?,?>>() {}, PacketEntityBufferStorage.class);
        bindCast(new TypeLiteral<BaseSkinsCache<?,?>>() {}, SkinsCache.class);
        bindCast(BaseConnectionStorageService.class, ConnectionStorageService.class);

        if (!instance.isCore()) {
            bindFromCore(EntityBufferStorage.class);
            bindFromCore(PacketBundle.class);
            bindFromCore(PacketEntityBufferStorage.class);
            bindFromCore(PassengerBufferStorage.class);
            bindFromCore(SkinsCache.class);
            bindFromCore(ConnectionStorageService.class);
            bindFromCore(BungeeApi.class);
        }
    }
}
