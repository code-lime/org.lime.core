package patch.core;

import io.papermc.paper.plugin.provider.type.spigot.SpigotPluginProvider;
import net.minecraft.paper.java.CacheLibraryLoader;
import net.minecraft.paper.java.OptionSetUtils;
import net.minecraft.paper.java.RawPluginMeta;
import net.minecraft.paper.java.RepositoryLibraryLoader;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.Main;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.events.EntityTrackingRangeEvent;
import net.minecraft.world.entity.events.PassengerPacketEvent;
import net.minecraft.world.entity.events.ShouldEntityBeSavedEvent;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.LibraryLoader;
import org.eclipse.aether.DefaultRepositorySystemSession;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.repository.RemoteRepository;
import org.lime.core.common.utils.execute.Execute;
import org.lime.core.common.utils.execute.Callable;
import org.lime.core.paper.CorePaperPlugin;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.spigotmc.TrackingRange;
import patch.*;
import patch.JarArchiveAuto;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@SuppressWarnings("removal")
public class MutatePatcher extends BasePluginPatcher {
    public static void register() {
        Patcher.addPatcher(new MutatePatcher());
    }

    private MutatePatcher() {
        super(CorePaperPlugin.class);
    }

    private static MethodPatcher mutateCacheLibraryLoader(boolean allowAlreadyPatched) {
        return MethodPatcher.mutate(v -> new ProgressMethodVisitor(v, v) {
            @Override protected List<String> createProgressList() {
                return List.of("Replace.Type", "Replace.Method");
            }

            private final String from = Type.getInternalName(LibraryLoader.class);
            private final String to = Type.getInternalName(CacheLibraryLoader.class);

            private void markAlreadyPatched(String name, String value) {
                if (allowAlreadyPatched && value.equals(to))
                    setProgressDuplicate(name);
            }

            @Override public void visitTypeInsn(int opcode, String type) {
                if (type.equals(from)) {
                    Native.log("Replace '" + from + "' to '" + to + "' by " + OpcodesNames.getName(opcode));
                    type = to;
                    setProgressDuplicate("Replace.Type");
                } else {
                    markAlreadyPatched("Replace.Type", type);
                }
                super.visitTypeInsn(opcode, type);
            }
            @Override public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
                if (owner.equals(from)) {
                    Native.log("Replace '" + from + "' to '" + to + "' in method " + owner + "." + name + descriptor);
                    owner = to;
                    setProgressDuplicate("Replace.Method");
                } else {
                    markAlreadyPatched("Replace.Method", owner);
                }
                super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
            }
        });
    }

    @Override public void patch(JarArchiveAuto archive) {

        archive.patchMethod(MethodFilter.of(SpigotPluginProvider.class, MethodInfo.STATIC_CONSTRUCTOR, false),
                mutateCacheLibraryLoader(false));
        archive
                .patchMethodAllowNoChanges(MethodFilter.of(org.bukkit.plugin.java.JavaPluginLoader.class, MethodInfo.OBJECT_CONSTRUCTOR, false),
                        mutateCacheLibraryLoader(true))
                .patchMethod(MethodFilter.of(Execute.actionEx(Main::main)),
                        MethodPatcher.mutate(v -> new ProgressMethodVisitor(v, v) {
                            @Override protected List<String> createProgressList() {
                                return List.of("Append.OptionSet");
                            }

                            private int index = 0;
                            @Override public void visitLineNumber(int line, Label start) {
                                super.visitLineNumber(line, start);
                                if (index != 0) return;
                                index++;
                                super.visitVarInsn(Opcodes.ALOAD, 0);
                                Native.writeMethod(Execute.action(OptionSetUtils::setOptions), super::visitMethodInsn);
                                setProgress("Append.OptionSet");
                            }
                        }))
                .patchMethod(MethodFilter.of(PlayerList.class, MethodInfo.STATIC_CONSTRUCTOR, false),
                        MethodPatcher.mutate(v -> new ProgressMethodVisitor(v, v) {
                            @Override protected List<String> createProgressList() {
                                return modifyFields.keySet().stream().map(v -> "ModifyField." + v).toList();
                            }

                            private static final Map<String, Callable> modifyFields = Map.of(
                                    "OPLIST_FILE", Execute.func(() -> PlayerList.OPLIST_FILE),
                                    "WHITELIST_FILE", Execute.func(() -> PlayerList.WHITELIST_FILE),
                                    "IPBANLIST_FILE", Execute.func(() -> PlayerList.IPBANLIST_FILE),
                                    "USERBANLIST_FILE", Execute.func(() -> PlayerList.USERBANLIST_FILE)
                            );

                            @Override public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
                                modifyFields.forEach((id, field) -> {
                                    if (Native.isField(field, owner, name, descriptor)) {
                                        Native.writeMethod(Execute.<File, File>func(OptionSetUtils::getUniverseFile), super::visitMethodInsn);
                                        setProgress("ModifyField." + id);
                                    }
                                });
                                super.visitFieldInsn(opcode, owner, name, descriptor);
                            }
                        }));

        String mapAnyAnySignature = signatureType(Type.getInternalName(Map.class), "*", "*");

        archive
                .of(PluginDescriptionFile.class)
                .addInterface(Type.getInternalName(RawPluginMeta.class))
                .addField(Opcodes.ACC_PRIVATE, "rawData", Type.getDescriptor(Map.class), mapAnyAnySignature, null)
                .addMethod(MethodPatcher.mutate(v -> new ProgressMethodVisitor(v, v) {
                    @Override protected List<String> createProgressList() {
                        return List.of("Method.Append");
                    }

                    @Override public void visitCode() {
                        super.visitCode();
                        super.visitIntInsn(Opcodes.ALOAD, 0);
                        super.visitFieldInsn(Opcodes.GETFIELD, Type.getInternalName(PluginDescriptionFile.class), "rawData", Type.getDescriptor(Map.class));
                        super.visitInsn(Opcodes.ARETURN);
                        super.visitMaxs(0, 0);
                        super.visitEnd();

                        setProgress("Method.Append");
                    }
                }), Opcodes.ACC_PUBLIC, "rawData", Type.getMethodDescriptor(Type.getType(Map.class)), signatureMethod(mapAnyAnySignature), new String[0])
                .addMethod(MethodPatcher.mutate(v -> new ProgressMethodVisitor(v, v) {
                    @Override protected List<String> createProgressList() {
                        return List.of("Method.Append");
                    }

                    @Override public void visitCode() {
                        super.visitCode();
                        super.visitIntInsn(Opcodes.ALOAD, 0);
                        super.visitIntInsn(Opcodes.ALOAD, 1);
                        super.visitFieldInsn(Opcodes.PUTFIELD, Type.getInternalName(PluginDescriptionFile.class), "rawData", Type.getDescriptor(Map.class));
                        super.visitInsn(Opcodes.RETURN);
                        super.visitMaxs(0, 0);
                        super.visitEnd();

                        setProgress("Method.Append");
                    }
                }), Opcodes.ACC_PUBLIC, "rawData", Type.getMethodDescriptor(Type.VOID_TYPE, Type.getType(Map.class)), signatureMethod(Type.VOID_TYPE.getDescriptor(), mapAnyAnySignature), new String[0])
                .patchMethod(MethodFilter.of(PluginDescriptionFile.class, "loadMap", false),
                        MethodPatcher.mutate(v -> new ProgressMethodVisitor(v, v) {
                            @Override protected List<String> createProgressList() {
                                return List.of("Method.loadMap");
                            }

                            private int index = 0;
                            @Override public void visitLineNumber(int line, Label start) {
                                super.visitLineNumber(line, start);
                                if (index != 0) return;
                                index++;
                                super.visitVarInsn(Opcodes.ALOAD, 0);
                                super.visitVarInsn(Opcodes.ALOAD, 1);
                                Native.writeMethod(Execute.<RawPluginMeta, Map<?,?>>action(RawPluginMeta::rawData), super::visitMethodInsn);
                                setProgress("Method.loadMap");
                            }
                        }))
                .patch();

        archive
                .patchMethod(MethodFilter.of(Execute.func(Entity::shouldBeSaved)),
                        MethodPatcher.mutate(v -> new ProgressMethodVisitor(v, v) {
                            @Override
                            protected List<String> createProgressList() {
                                return List.of("Event.ShouldEntityBeSavedEvent");
                            }

                            @Override
                            public void visitInsn(int opcode) {
                                if (opcode == Opcodes.IRETURN) {
                                    super.visitVarInsn(Opcodes.ALOAD, 0);
                                    Native.writeMethod(Execute.<Boolean, Entity, Boolean>func(ShouldEntityBeSavedEvent::execute), super::visitMethodInsn);
                                    setProgress("Event.ShouldEntityBeSavedEvent");
                                }

                                super.visitInsn(opcode);
                            }
                        }));
        archive
                .patchMethod(MethodFilter.of(Execute.func(TrackingRange::getEntityTrackingRange)),
                        MethodPatcher.mutate(v -> new ProgressMethodVisitor(v, v) {
                            @Override
                            protected List<String> createProgressList() {
                                return List.of("Event.EntityTrackingRangeEvent");
                            }

                            @Override
                            public void visitInsn(int opcode) {
                                if (opcode == Opcodes.IRETURN) {
                                    super.visitVarInsn(Opcodes.ALOAD, 0);
                                    Native.writeMethod(Execute.<Integer, Entity, Integer>func(EntityTrackingRangeEvent::execute), super::visitMethodInsn);
                                    setProgressDuplicate("Event.EntityTrackingRangeEvent");
                                }
                                super.visitInsn(opcode);
                            }
                        }));

        archive.patchMethod(MethodFilter.of(Connection.class, "sendPacket", false),
                MethodPatcher.mutate(v -> new ProgressMethodVisitor(v, v) {
                    @Override protected List<String> createProgressList() {
                        return List.of("Event.PassengerPacketEvent");
                    }

                    @Override public void visitCode() {
                        super.visitCode();
                        super.visitVarInsn(Opcodes.ALOAD, 0);
                        super.visitVarInsn(Opcodes.ALOAD, 1);
                        Native.writeMethod(Execute.<Connection, Packet<?>, Packet<?>>func(PassengerPacketEvent::execute), super::visitMethodInsn);
                        super.visitVarInsn(Opcodes.ASTORE, 1);
                        setProgress("Event.PassengerPacketEvent");
                    }
                }));

        var libraryLoaderPatcher = archive
                .of(LibraryLoader.class)
                .addInterface(Type.getInternalName(RepositoryLibraryLoader.class))
                .patchMethod(MethodFilter.of(Execute.<LibraryLoader, PluginDescriptionFile, List<Path>, ClassLoader>func(LibraryLoader::createLoader)),
                        MethodPatcher.mutate(v -> new ProgressMethodVisitor(v, v) {
                            @Override
                            protected List<String> createProgressList() {
                                return List.of("Replace.getLibraries");
                            }

                            @Override public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
                                if (Native.isMethod(Execute.func(PluginDescriptionFile::getLibraries), owner, name, descriptor)) {
                                    setProgressDuplicate("Replace.getLibraries");
                                    Native.writeMethod(Execute.func(CacheLibraryLoader::getCustomLibraries), super::visitMethodInsn);
                                } else {
                                    super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
                                }
                            }
                        }));
        addGetter(libraryLoaderPatcher, "repository", RepositorySystem.class);
        addGetter(libraryLoaderPatcher, "session", DefaultRepositorySystemSession.class);
        addGetter(libraryLoaderPatcher, "repositories", List.class, signatureType(Type.getDescriptor(List.class), Type.getDescriptor(RemoteRepository.class)));
        libraryLoaderPatcher.patch();
    }
    private <T>void addGetter(ClassPatcher<T> patcher, String name, Class<?> getClass) {
        addGetter(patcher, name, getClass, Type.getDescriptor(getClass));
    }
    private <T>void addGetter(ClassPatcher<T> patcher, String name, Class<?> getClass, String getSignature) {
        patcher.addMethod(MethodPatcher.mutate(v -> new ProgressMethodVisitor(v, v) {
            @Override protected List<String> createProgressList() {
                return List.of("Method.Append");
            }

            @Override public void visitCode() {
                super.visitCode();
                super.visitIntInsn(Opcodes.ALOAD, 0);
                super.visitFieldInsn(Opcodes.GETFIELD, Type.getInternalName(patcher.tClass()), name, Type.getDescriptor(getClass));
                super.visitInsn(Opcodes.ARETURN);
                super.visitMaxs(0, 0);
                super.visitEnd();

                setProgress("Method.Append");
            }
        }), Opcodes.ACC_PUBLIC, name, Type.getMethodDescriptor(Type.getType(getClass)), signatureMethod(getSignature), new String[0]);
    }
}
