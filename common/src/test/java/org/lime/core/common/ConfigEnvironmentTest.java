package org.lime.core.common;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.inject.Guice;
import com.google.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lime.core.common.api.ConfigAccess;
import org.lime.core.common.api.RequireConfig;
import org.lime.core.common.api.commands.CommandConsumer;
import org.lime.core.common.api.commands.NativeCommandConsumer;
import org.lime.core.common.services.InstancesUtility;
import org.lime.core.common.services.UnsafeMappingsUtility;
import org.lime.core.common.utils.adapters.CommonGsonTypeAdapters;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class ConfigEnvironmentTest {
    private static final Gson GSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .serializeNulls().create();

    @TempDir Path directory;

    static class Settings {
        int minCenterRadius = 10;
        boolean enable = false;
        String message = "default";
        List<Integer> items = List.of(9);
        Map<String, Integer> options = Map.of("old", 7);
        Nested nested = new Nested();
        String neighbor = "unchanged";
        String empty = "default";
        String nullableUrl = null;
        String code = "default";
    }

    static class Nested {
        int port = 80;
        String neighbor = "nested-unchanged";
    }

    static class Consumer {
        @Inject @RequireConfig(path = {"pillars", "game"}, part = {"states", "water-damage"})
        Settings settings;
        @Inject @RequireConfig(path = {"pillars", "game"}, part = {"states", "water-damage"})
        ConfigAccess<Settings> access;
    }

    private static class TestInstance extends BaseInstance<TestInstance> {
        private final Path directory;

        private TestInstance(Path directory) {
            this.directory = directory;
        }

        @Override protected boolean isCore() { return false; }
        @Override public String id() { return "org.lime.env-test"; }
        @Override public String name() { return "test"; }
        @Override public Artifact artifact() { return Artifact.PAPER; }
        @Override public Logger logger() { return LoggerFactory.getLogger(ConfigEnvironmentTest.class); }
        @Override public Stream<Path> jars() { return Stream.empty(); }
        @Override public ClassLoader loader() { return getClass().getClassLoader(); }
        @Override public File dataFolder() { return directory.toFile(); }
        @Override protected BaseInstanceModule<TestInstance> createModule() { return new TestModule(this); }
        @Override protected Iterable<CommandConsumer.BaseRegister> commandRegisters() { return List.of(); }
    }

    private static class TestModule extends BaseInstanceModule<TestInstance> {
        private TestModule(TestInstance instance) {
            super(instance);
        }

        @Override protected UnsafeMappingsUtility mappings() { return null; }
        @Override protected NativeCommandConsumer.Factory<?, ?> nativeCommandFactory() { return null; }
        @Override protected Class<? extends InstancesUtility> instancesUtility() { return null; }
        @Override protected Class<? extends CommonGsonTypeAdapters> gsonTypeAdapters() { return null; }
        @Override protected void configure() {
            bind(Gson.class).toInstance(GSON);
            for (var field : Consumer.class.getDeclaredFields())
                bindConfig(field.getAnnotation(RequireConfig.class), field.getGenericType());
        }
    }

    private Consumer create(TestModule module) {
        return Guice.createInjector(module).getInstance(Consumer.class);
    }

    private Path configFile() { return directory.resolve("pillars/game.json"); }

    private JsonObject storedSettings() throws Exception {
        return JsonParser.parseString(Files.readString(configFile())).getAsJsonObject()
                .getAsJsonObject("states").getAsJsonObject("water-damage");
    }

    private static void assertEnvironment(Settings settings) {
        assertEquals(25, settings.minCenterRadius);
        assertTrue(settings.enable);
        assertEquals("hello world: 1", settings.message);
        assertEquals(List.of(1, 2), settings.items);
        assertEquals(Map.of("a", 5), settings.options);
        assertEquals(1234, settings.nested.port);
        assertEquals("unchanged", settings.neighbor);
        assertEquals("from object", settings.nested.neighbor);
        assertEquals("", settings.empty);
        assertEquals("https://example.test/a?b=1", settings.nullableUrl);
        assertEquals("00042", settings.code);
    }

    @Test
    void acceptsPlainAndQuotedTextForNullValues() throws Exception {
        TestModule module = new TestModule(new TestInstance(directory));
        Path file = directory.resolve("labels.json");
        Files.writeString(file, "{\"message\":null,\"template\":null,\"foo_\":{\"bar\":\"old\"}}");
        JsonObject labels = module.readConfig(file, new String[0], GSON, JsonObject.class);
        assertEquals("[status] ready", labels.get("message").getAsString());
        assertEquals("{name}", labels.get("template").getAsString());
        assertEquals("nested", labels.getAsJsonObject("foo_").get("bar").getAsString());
    }

    @Test
    void appliesParentObjectToWholeFileAndPartAfterMergingDefaults() throws Exception {
        TestModule module = new TestModule(new TestInstance(directory));
        Path file = directory.resolve("shared.json");
        Files.writeString(file, "{\"states\":{\"setup\":{\"port\":123}}}");
        Nested setup = module.readConfig(file, new String[]{"states", "setup"}, GSON, Nested.class);
        JsonObject whole = module.readConfig(file, new String[0], GSON, JsonObject.class);
        assertEquals(9090, setup.port);
        assertEquals(setup.port, whole.getAsJsonObject("states").getAsJsonObject("setup").get("port").getAsInt());
        var stored = JsonParser.parseString(Files.readString(file)).getAsJsonObject()
                .getAsJsonObject("states").getAsJsonObject("setup");
        assertEquals(123, stored.get("port").getAsInt());
        assertEquals("nested-unchanged", stored.get("neighbor").getAsString());
    }

    @Test
    void appliesSpecificOverridesToDefaultsWhenParentOmitsPart() {
        TestModule module = new TestModule(new TestInstance(directory));
        Nested lobby = module.readConfig(directory.resolve("shared.json"), new String[]{"states", "lobby"}, GSON, Nested.class);
        assertEquals(9091, lobby.port);
        assertEquals("nested-unchanged", lobby.neighbor);
    }

    @Test
    void ignoresInvalidEnvironmentInSiblingPart() throws Exception {
        TestModule module = new TestModule(new TestInstance(directory));
        Path file = directory.resolve("sections.json");
        Files.writeString(file, "{\"setup\":{\"port\":123},\"broken\":{\"enable\":false}}");
        Nested setup = module.readConfig(file, new String[]{"setup"}, GSON, Nested.class);
        assertEquals(9001, setup.port);
        var error = assertThrows(IllegalArgumentException.class,
                () -> module.readConfig(file, new String[]{"broken"}, GSON, JsonObject.class));
        assertTrue(error.getMessage().contains("ORG_LIME_ENV_TEST__SECTIONS__BROKEN__ENABLE"));
        assertFalse(error.getMessage().contains("flase"));
    }

    @Test
    void fillsMissingPartWithoutEnvironmentAndKeepsExistingFields() throws Exception {
        TestModule module = new TestModule(new TestInstance(directory));
        Path file = directory.resolve("plain.json");
        Files.writeString(file, "{\"states\":{\"other\":true}}");
        Nested setup = module.readConfig(file, new String[]{"states", "setup"}, GSON, Nested.class);
        assertEquals(80, setup.port);
        var states = JsonParser.parseString(Files.readString(file)).getAsJsonObject().getAsJsonObject("states");
        assertTrue(states.get("other").getAsBoolean());
        assertEquals(GSON.toJsonTree(new Nested()), states.get("setup"));
    }

    @Test
    void rejectsInvalidNumberWithoutExposingValue() {
        TestModule module = new TestModule(new TestInstance(directory));
        var error = assertThrows(IllegalArgumentException.class,
                () -> module.readConfig(directory.resolve("bad-number.json"), new String[0], GSON, Nested.class));
        assertTrue(error.getMessage().contains("ORG_LIME_ENV_TEST__BAD_NUMBER__PORT"));
        assertFalse(error.getMessage().contains("not_a_number"));
    }

    @Test
    void createsDefaultsWithoutWritingEnvironment() throws Exception {
        TestModule module = new TestModule(new TestInstance(directory));
        Consumer consumer = create(module);
        assertEnvironment(consumer.settings);
        assertEnvironment(consumer.access.value());
        assertEquals(GSON.toJsonTree(new Settings()), storedSettings());

        JsonObject whole = module.readConfig(configFile(), new String[0], GSON, JsonObject.class);
        assertEquals(GSON.toJsonTree(consumer.settings), whole.getAsJsonObject("states").get("water-damage"));
    }

    @Test
    void readsExistingFileAndReloadsEnvironmentAfterSave() throws Exception {
        Files.createDirectories(configFile().getParent());
        JsonObject root = new JsonObject();
        JsonObject states = new JsonObject();
        states.add("water-damage", GSON.toJsonTree(new Settings()));
        states.addProperty("other-state", "preserved");
        root.add("states", states);
        root.addProperty("other-root", "preserved");
        String original = GSON.toJson(root);
        Files.writeString(configFile(), original);

        TestModule module = new TestModule(new TestInstance(directory));
        Consumer consumer = create(module);
        assertEquals(25, consumer.access.value().minCenterRadius);
        assertEquals(original, Files.readString(configFile()));

        Settings saved = new Settings();
        saved.minCenterRadius = 17;
        saved.message = "saved";
        saved.nested.port = 456;
        consumer.access.save(saved);
        assertSame(saved, consumer.access.value());
        assertEquals(GSON.toJsonTree(saved), storedSettings());
        JsonObject savedRoot = JsonParser.parseString(Files.readString(configFile())).getAsJsonObject();
        assertEquals("preserved", savedRoot.get("other-root").getAsString());
        assertEquals("preserved", savedRoot.getAsJsonObject("states").get("other-state").getAsString());

        List<Settings> updates = new ArrayList<>();
        try (var ignored = consumer.access.listenUpdating(updates::add)) {
            assertSame(saved, updates.get(0));
            assertEquals(1, module.updateConfigs(List.of("pillars.game+states.water-damage")));
            assertEquals(2, updates.size());
            assertEnvironment(updates.get(1));
            assertSame(updates.get(1), consumer.access.value());
            assertEquals(GSON.toJsonTree(saved), storedSettings());
        }
    }
}
