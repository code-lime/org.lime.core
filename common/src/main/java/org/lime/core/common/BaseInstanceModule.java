package org.lime.core.common;

import com.google.common.base.CaseFormat;
import com.google.gson.*;
import com.google.inject.*;
import com.google.inject.matcher.Matchers;
import com.google.inject.spi.Elements;
import com.google.inject.spi.TypeEncounter;
import com.google.inject.spi.TypeListener;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.ansi.ANSIComponentSerializer;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.json.JSONComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minecraft.unsafe.GlobalConfigure;
import org.apache.commons.io.FilenameUtils;
import org.apache.commons.lang3.reflect.TypeUtils;
import org.lime.core.common.api.minimessage.TagContextReader;
import org.lime.core.common.api.scope.BaseKeyedScope;
import org.lime.core.common.api.scope.ScopeKey;
import org.lime.core.common.reflection.ClassInfo;
import org.lime.core.common.reflection.ReflectionConstructor;
import org.lime.core.common.services.InstancesUtility;
import org.lime.core.common.services.buffers.EntityBufferFieldFactory;
import org.lime.core.common.services.cooldowns.CooldownFieldFactory;
import org.lime.core.common.services.cooldowns.Cooldowns;
import org.lime.core.common.services.memories.MemoryConnectionFieldFactory;
import org.lime.core.common.utils.Unsafe;
import org.lime.core.common.services.UnsafeMappingsUtility;
import org.lime.core.common.api.*;
import org.lime.core.common.api.commands.NativeCommandConsumer;
import org.lime.core.common.api.impl.ConfigAccessImpl;
import org.lime.core.common.utils.*;
import org.lime.core.common.utils.adapters.CommonGsonTypeAdapters;
import org.lime.core.common.utils.adapters.GsonTypeAdapters;
import org.lime.core.common.utils.execute.*;
import org.lime.core.common.utils.json.builder.Json;
import org.lime.core.common.utils.Lazy;
import org.slf4j.Logger;

import java.io.File;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;

public abstract class BaseInstanceModule<Instance extends BaseInstance<Instance>>
        extends AbstractModule {
    protected final Disposable.Composite compositeDisposable;

    protected final Deque<Class<? extends Service>> services = new ConcurrentLinkedDeque<>();
    protected final Set<Class<?>> bindCache = ConcurrentHashMap.newKeySet();
    protected final ConcurrentHashMap<String, List<ConfigAccessImpl<?>>> configs = new ConcurrentHashMap<>();

    protected final Class<Instance> instanceClass;
    protected final Instance instance;

    private BaseInstanceModule(
            Class<Instance> instanceClass,
            Disposable.Composite compositeDisposable,
            Instance instance) {
        this.instanceClass = instanceClass;
        this.compositeDisposable = compositeDisposable;
        this.instance = instance;
    }
    public BaseInstanceModule(Instance instance) {
        //noinspection unchecked
        this((Class<Instance>) instance.getClass(), instance.compositeDisposable, instance);
    }

    protected abstract UnsafeMappingsUtility mappings();

    protected abstract NativeCommandConsumer.Factory<?,?> nativeCommandFactory();

    private static void addPart(JsonObject root, String[] part, JsonElement value) {
        int length = part.length;
        if (length == 0)
            throw new IllegalArgumentException("Part array is empty");

        JsonObject current = root;
        for (int i = 0; i < length - 1; i++) {
            String name = part[i];
            JsonObject next;
            if (current.has(name)) next = current.getAsJsonObject(name);
            else current.add(name, next = new JsonObject());
            current = next;
        }
        current.add(part[length - 1], value);
    }

    private static String environmentSegment(String value) {
        return value.toUpperCase(Locale.ROOT).replace('.', '_').replace('-', '_');
    }

    private static JsonElement environmentValue(String key, JsonElement value) {
        String raw = System.getenv(key);
        if (raw == null)
            return value;
        if (value instanceof JsonPrimitive primitive && primitive.isString())
            return new JsonPrimitive(raw);

        String text = raw.strip();
        if (value.isJsonNull() && !(text.startsWith("{") && text.endsWith("}"))
                && !(text.startsWith("[") && text.endsWith("]"))
                && !(text.startsWith("\"") && text.endsWith("\"")))
            return new JsonPrimitive(raw);

        JsonElement parsed = JsonParser.parseString(text);
        if (value instanceof JsonPrimitive primitive) {
            if (primitive.isBoolean() && !(parsed instanceof JsonPrimitive p && p.isBoolean()))
                throw new IllegalArgumentException("Expected true or false for " + key);
            if (primitive.isNumber() && !(parsed instanceof JsonPrimitive p && p.isNumber()))
                throw new IllegalArgumentException("Expected a number for " + key);
        }
        return parsed;
    }

    private static JsonElement applyEnvironment(String key, JsonElement value, Set<String> parents) {
        value = environmentValue(key, value);
        if (value instanceof JsonObject object && parents.contains(key))
            object.asMap().replaceAll((name, field) -> applyEnvironment(key + "__" + environmentSegment(name), field, parents));
        return value;
    }

    @SuppressWarnings("unchecked")
    protected <T>T readConfig(
            Path file,
            String[] part,
            Gson gson,
            Type configClass) {
        Class<T> rawConfigClass = (Class<T>)TypeUtils.getRawType(configClass, configClass);
        if (rawConfigClass == null)
            throw new IllegalArgumentException("Not found raw class for config file " + file + " of " + configClass);
        T defaultValue = Arrays.stream(rawConfigClass.getDeclaredFields())
                .filter(v -> v.getName().equals("INSTANCE")
                        && v.getGenericType().equals(configClass)
                        && Modifier.isFinal(v.getModifiers())
                        && Modifier.isStatic(v.getModifiers()))
                .findFirst()
                .map(v -> {
                    try {
                        return rawConfigClass.cast(v.get(null));
                    } catch (IllegalAccessException e) {
                        throw new RuntimeException(e);
                    }
                })
                .orElseGet(() -> {
                    try {
                        return ReflectionConstructor.of(rawConfigClass)
                                .access()
                                .newInstance();
                    } catch (Exception e) {
                        throw new IllegalArgumentException("Error create new instance for config file " + file + " of " + configClass, e);
                    }
                });
        JsonElement defaultJson = gson.toJsonTree(defaultValue, configClass);
        try {
            boolean exists = Files.exists(file);
            JsonElement rootJson = exists ? JsonParser.parseString(Files.readString(file)) : new JsonObject();
            JsonElement section = exists ? rootJson : null;
            for (String name : part) {
                if (section == null)
                    break;
                section = section.getAsJsonObject().get(name);
            }
            var merged = section == null ? Optional.of(defaultJson) : JsonUtils.merge(section, defaultJson);
            if (merged.isPresent()) {
                if (part.length == 0)
                    rootJson = merged.get();
                else
                    addPart(rootJson.getAsJsonObject(), part, merged.get());
                if (!exists)
                    Files.createDirectories(file.getParent());
                Files.writeString(file, Json.format(rootJson));
            }

            String path = instance.dataFolder().toPath().relativize(file).toString().replace(File.separator, "__");
            String key = environmentSegment(instance.id() + "__" + FilenameUtils.removeExtension(path));
            JsonElement value = rootJson;
            for (String name : part) {
                value = environmentValue(key, value == null ? new JsonObject() : value).getAsJsonObject().get(name);
                key += "__" + environmentSegment(name);
            }

            String prefix = key + "__";
            Set<String> parents = new HashSet<>();
            for (String name : System.getenv().keySet()) {
                if (!name.startsWith(prefix))
                    continue;
                for (int i = key.length(); i >= 0; i = name.indexOf("__", i + 1))
                    parents.add(name.substring(0, i));
            }
            return gson.fromJson(applyEnvironment(key, value == null ? defaultJson : value, parents), configClass);
        } catch (IOException e) {
            throw new RuntimeException("Error load config " + file + " of " + configClass, e);
        }
    }
    protected <T>void writeConfig(
            Path file,
            String[] part,
            Gson gson,
            Type configClass,
            T value) {
        try {
            Path parent = file.getParent();
            if (!Files.exists(parent))
                Files.createDirectories(parent);

            String rawValue;
            int partLength = part.length;
            if (partLength == 0) {
                rawValue = Json.format(gson.toJsonTree(value, configClass));
            } else {
                JsonObject rootJson = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
                addPart(rootJson, part, gson.toJsonTree(value, configClass));
                rawValue = Json.format(rootJson);
            }
            Files.writeString(file, rawValue);
        } catch (IOException e) {
            throw new RuntimeException("Error write config " + file + " of " + configClass, e);
        }
    }
    private String getConfigPath(
            RequireConfig config,
            Type configType) {
        String[] path = config.path();
        if (path.length != 0)
            return String.join(File.separator, path) + ".json";

        String typeName = configType.getTypeName();
        int dotIndex = typeName.lastIndexOf('.');
        if (dotIndex >= 0)
            typeName = typeName.substring(dotIndex + 1);
        return CaseFormat.UPPER_CAMEL.to(CaseFormat.LOWER_UNDERSCORE, typeName) + ".json";
    }
    private <T>void bindConfigAccess(
            RequireConfig config,
            Type configType,
            Type configAccessType) {
        final String filePath = getConfigPath(config, configType);
        final String[] part = config.part();
        final String key = Optional.of(config.key())
                .filter(v -> !v.isBlank())
                .orElseGet(() -> String.join(".", config.path()));

        //noinspection unchecked
        TypeLiteral<ConfigAccess<T>> typeLiteral = (TypeLiteral<ConfigAccess<T>>)TypeLiteral.get(configAccessType);

        bind(typeLiteral)
                .annotatedWith(config)
                .toProvider(new Provider<>() {
                    @Inject
                    Gson gson;

                    @Override
                    public ConfigAccess<T> get() {
                        Path configFile = instance.dataFolder()
                                .toPath()
                                .resolve(filePath);
                        ConfigAccessImpl<T> configAccess = new ConfigAccessImpl<>(config.updatable()) {
                            @Override
                            protected T read() {
                                return readConfig(configFile, part, gson, configType);
                            }
                            @Override
                            protected void write(T value) {
                                writeConfig(configFile, part, gson, configType, value);
                            }
                        };
                        configs.computeIfAbsent(key, v -> new ArrayList<>())
                                .add(configAccess);
                        if (part.length > 0)
                            configs.computeIfAbsent(key + "+" + String.join(".", config.part()), v -> new ArrayList<>())
                                    .add(configAccess);
                        return configAccess;
                    }
                })
                .asEagerSingleton();
    }
    protected <T>void bindConfig(
            RequireConfig config,
            Type configType) {
        if (configType instanceof ParameterizedType configParameterizedType
                && configParameterizedType.getRawType().equals(ConfigAccess.class)
                && configParameterizedType.getActualTypeArguments().length == 1) {
            bindConfigAccess(config, configParameterizedType.getActualTypeArguments()[0], configType);
            return;
        }

        final String filePath = getConfigPath(config, configType);
        final String[] part = config.part();

        //noinspection unchecked
        TypeLiteral<T> typeLiteral = (TypeLiteral<T>)TypeLiteral.get(configType);

        bind(typeLiteral)
                .annotatedWith(config)
                .toProvider(new Provider<>() {
                    @Inject
                    Gson gson;

                    @Override
                    public T get() {
                        Path configFile = instance.dataFolder()
                                .toPath()
                                .resolve(filePath);
                        return readConfig(configFile, part, gson, configType);
                    }
                })
                .asEagerSingleton();
    }
    protected <T>void bindCustom(
            Class<T> custom,
            boolean singelton) {
        if (!bindCache.add(custom) || services.contains(custom))
            return;
        for (Require children : custom.getDeclaredAnnotationsByType(Require.class))
            bindCustom(children.value(), false);

        if (Service.class.isAssignableFrom(custom)) {
            //noinspection unchecked
            services.add((Class<? extends Service>) custom);
            singelton = true;
        }
        if (singelton) {
            bind(custom).asEagerSingleton();
        } else {
            bind(custom);
        }

        AnnotationUtils.recursiveAnnotations(RequireConfig.class, custom)
                .distinct()
                .forEach(data -> bindConfig(data.annotation(), data.target()));
    }
    protected <F, T>void bindMapped(Class<T> serviceClass, Class<F> targetClass, Func1<F, T> provider) {
        bind(serviceClass)
                .toProvider(new Provider<>() {
                    @Inject Injector injector;
                    private final Lazy<Provider<F>> targetProvider = Lazy.of(() -> injector.getProvider(targetClass));

                    @Override
                    public T get() {
                        return provider.invoke(targetProvider.value().get());
                    }
                });
    }
    protected <F extends T, T>void bindCast(Class<T> serviceClass, Class<F> targetClass) {
        bind(serviceClass)
                .toProvider(new Provider<>() {
                    @Inject Injector injector;
                    private final Lazy<Provider<F>> targetProvider = Lazy.of(() -> injector.getProvider(targetClass));

                    @Override
                    public T get() {
                        return injector.getInstance(targetClass);
                    }
                });
    }
    protected <F extends T, T>void bindCast(TypeLiteral<T> serviceClass, Class<F> targetClass) {
        bind(serviceClass)
                .toProvider(new Provider<>() {
                    @Inject Injector injector;
                    private final Lazy<Provider<F>> targetProvider = Lazy.of(() -> injector.getProvider(targetClass));

                    @Override
                    public T get() {
                        return injector.getInstance(targetClass);
                    }
                });
    }
    protected <F, T extends TSub, TSub>void bindMappedCast(Class<T> serviceClass, Class<TSub> subClass, Class<F> targetClass, Func1<F, T> provider) {
        bindMapped(serviceClass, targetClass, provider);
        bindCast(subClass, serviceClass);
    }
    protected <TScope extends BaseKeyedScope<Instance, TKey>, TKey>void bindKeyedScope(
            Class<TScope> scopeClass,
            Class<? extends Annotation> annotation,
            TypeLiteral<TKey> key,
            TScope scope) {
        bindScope(annotation, scope);
        bind(key)
                .annotatedWith(ScopeKey.class)
                .toProvider(() -> Objects.requireNonNull(scope.current(), "Invalid key"))
                .in(scope);
        bind(scopeClass).toInstance(scope);
        compositeDisposable.add(scope);
    }

    protected <T>void bindFromCore(Class<T> serviceClass) {
        bind(serviceClass)
                .toProvider(new Provider<>() {
                    @Inject InstancesUtility instances;

                    private final Lazy<Provider<T>> access = Lazy.of(() -> instances.core().injector().getProvider(serviceClass));

                    @Override
                    public T get() {
                        return access.value().get();
                    }
                });
    }

    private final ConcurrentLinkedQueue<FieldFactory> fieldFactories = new ConcurrentLinkedQueue<>();

    protected void bindFieldFactory(FieldFactory fieldFactory) {
        fieldFactories.add(fieldFactory);
    }

    protected MiniMessage.Builder miniMessage() {
        return MiniMessage.builder()
                .editTags(v -> v
                        .resolver(TagResolver.resolver("n", Tag.inserting(Component.text("\n"))))
                        .resolver(TagContextReader.tag("u", ctx -> Tag.inserting(Component.text(ctx.popHexChar("unicode", 1))))));
    }

    protected abstract Class<? extends InstancesUtility> instancesUtility();

    protected abstract Class<? extends CommonGsonTypeAdapters> gsonTypeAdapters();
    protected GsonBuilder configureGson(GsonBuilder builder) {
        return builder;
    }

    protected void executeCore() {
        Unsafe.MAPPINGS = mappings();
        GlobalConfigure.configure();
    }

    @Override
    protected void configure() {
        super.configure();

        bind(UnsafeMappingsUtility.class).toProvider(() -> Unsafe.MAPPINGS).asEagerSingleton();

        bind(Artifact.class).toInstance(instance.artifact());
        bind(InstancesUtility.class).to(instancesUtility()).asEagerSingleton();

        bind(MiniMessage.class).toProvider(() -> miniMessage().build()).asEagerSingleton();
        bind(ANSIComponentSerializer.class).toProvider(ANSIComponentSerializer::ansi).asEagerSingleton();
        bind(GsonComponentSerializer.class).toProvider(GsonComponentSerializer::gson).asEagerSingleton();
        bind(JSONComponentSerializer.class).toProvider(JSONComponentSerializer::json).asEagerSingleton();
        bind(LegacyComponentSerializer.class).toProvider(LegacyComponentSerializer::legacySection).asEagerSingleton();
        bind(PlainTextComponentSerializer.class).toProvider(PlainTextComponentSerializer::plainText).asEagerSingleton();

        bind(GsonTypeAdapters.class).to(gsonTypeAdapters()).asEagerSingleton();
        bind(Logger.class).toInstance(instance.logger());
        bind(Gson.class)
                .toProvider(new Provider<>() {
                    @Inject GsonTypeAdapters gsonTypeAdapters;

                    @Override
                    public Gson get() {
                        GsonBuilder builder = new GsonBuilder()
                                .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
                                .enableComplexMapKeySerialization()
                                .serializeNulls()
                                .disableHtmlEscaping();
                        gsonTypeAdapters.factories().forEach(builder::registerTypeAdapterFactory);
                        return BaseInstanceModule.this.configureGson(builder).create();
                    }
                })
                .asEagerSingleton();

        bind(BaseInstance.class).toInstance(instance);
        bind(instanceClass).toInstance(instance);
        bind(NativeCommandConsumer.Factory.class).toInstance(nativeCommandFactory());

        bind(new TypeLiteral<BaseInstance<?>>() {}).toInstance(instance);
        bind(new TypeLiteral<NativeCommandConsumer.Factory<?,?>>() {}).toInstance(nativeCommandFactory());

        bindFieldFactory(new CooldownFieldFactory());
        bindFieldFactory(new EntityBufferFieldFactory());
        bindFieldFactory(new MemoryConnectionFieldFactory());

        instance
                .findAnnotatedClasses(BindService.class)
                .filter(v -> Optional.ofNullable(v.getDeclaredAnnotation(BindService.class))
                        .map(BindService::enable)
                        .orElse(false))
                .forEach(custom -> {
                    if (!Service.class.isAssignableFrom(custom))
                        throw new IllegalArgumentException("Class '" + custom.getName() + "' annotated as @BindService but not implemented Service");
                    bindCustom(custom, true);
                });

        this.bindListener(Matchers.any(), new TypeListener() {
            @Override
            public <I> void hear(TypeLiteral<I> declareType, TypeEncounter<I> encounter) {
                for (var field : ClassInfo.of(declareType.getRawType()).fields()) {
                    for (var factory : fieldFactories) {
                        if (factory.register(declareType, field, encounter, compositeDisposable))
                            break;
                    }
                }
            }
        });

        if (!instance.isCore()) {
            bindFromCore(Cooldowns.class);
        }
    }

    public Collection<String> configKeys() {
        return configs.keySet();
    }
    public int updateConfigs(Iterable<String> keys) {
        int count = 0;
        for (String key : keys) {
            var configList = configs.get(key);
            if (configList == null)
                continue;
            for (ConfigAccessImpl<?> configAccess : configList) {
                if (configAccess.update())
                    count++;
            }
        }
        return count;
    }
}
