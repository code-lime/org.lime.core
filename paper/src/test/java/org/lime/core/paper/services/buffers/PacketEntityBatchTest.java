package org.lime.core.paper.services.buffers;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.*;
import net.minecraft.network.protocol.game.*;
import org.junit.jupiter.api.Test;
import org.lime.core.common.services.buffers.PacketEntityBatch;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class PacketEntityBatchTest {
    @Test
    void wrongThreadCloseDoesNotCloseEitherSession() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        var events = new CopyOnWriteArrayList<String>();
        var viewer = new Object();
        var batch = new StringBatch<Object>() {
            @Override protected void sendBundle(Object v, List<String> packets) { events.add(String.join(",", packets)); }
        };
        try {
            try (var mainScope = batch.use()) {
                batch.send(viewer, "main");
                executor.submit(() -> {
                    try (var workerScope = batch.use()) {
                        batch.send(viewer, "worker");
                        assertThrows(IllegalStateException.class, mainScope::close);
                        assertTrue(batch.isActive());
                        assertTrue(events.isEmpty());
                    }
                }).get(5, TimeUnit.SECONDS);
                assertTrue(batch.isActive());
                assertEquals(List.of("worker"), events);
            }
            assertEquals(List.of("worker", "main"), events);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void preFlushFailureCleansWorkerSessionForReuse() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        var events = new CopyOnWriteArrayList<String>();
        var viewer = new Object();
        var failure = new IllegalStateException("pre-flush failed");
        var batch = new StringBatch<Object>() {
            @Override protected void sendBundle(Object v, List<String> packets) { events.add(String.join(",", packets)); }
        };
        try {
            executor.submit(() -> {
                assertSame(failure, assertThrows(IllegalStateException.class, () -> {
                    try (var scope = batch.use()) {
                        batch.send(viewer, "discarded", () -> events.add("confirmed"));
                        batch.beforeFlush(new Object(), () -> { throw failure; });
                    }
                }));
                assertFalse(batch.isActive());
                assertTrue(events.isEmpty());
                try (var scope = batch.use()) {
                    batch.send(viewer, "reused");
                }
                assertFalse(batch.isActive());
                assertEquals(List.of("reused"), events);
            }).get(5, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void scopesAndCallbacksAreIsolatedAcrossThreads() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        var opened = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var events = new CopyOnWriteArrayList<String>();
        var viewer = new Object();
        var owner = new Object();
        var batch = new StringBatch<Object>() {
            @Override protected void sendBundle(Object v, List<String> packets) { events.add("bundle:" + String.join(",", packets)); }
            @Override protected void sendDirect(Object v, String packet) { events.add("direct:" + packet); }
        };
        try {
            Future<?> worker = executor.submit(() -> {
                try (var outer = batch.use(); var inner = batch.use()) {
                    batch.beforeFlush(owner, () -> events.add("worker callback"));
                    batch.send(viewer, "worker");
                    opened.countDown();
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) { throw new RuntimeException(e); }
            });
            assertTrue(opened.await(5, TimeUnit.SECONDS));
            batch.send(viewer, "direct");
            try (var outer = batch.use(); var inner = batch.use()) {
                batch.beforeFlush(owner, () -> events.add("main callback"));
                batch.send(viewer, "main");
            }
            assertEquals(List.of("direct:direct", "main callback", "bundle:main"), events);
            release.countDown();
            worker.get(5, TimeUnit.SECONDS);
            assertEquals(List.of("direct:direct", "main callback", "bundle:main", "worker callback", "bundle:worker"), events);
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void flattensNestedBundlesAndPreservesOrderAtTheProtocolLimit() {
        for (int count : new int[]{0, 1, 4096, 4097, 8193}) {
            var sent = new ObjectArrayList<ClientboundBundlePacket>();
            var viewer = new Object();
            var batch = new MinecraftBatch() {
                @Override protected void sendBundle(Object player, List<Packet<? super ClientGamePacketListener>> packets) {
                    sent.add(new ClientboundBundlePacket(packets));
                }
            };
            try (var ignored = batch.use()) {
                if (count == 1)
                    batch.send(viewer, new ClientboundRemoveEntitiesPacket(0));
                else if (count > 1)
                    batch.send(viewer, new ClientboundBundlePacket(List.of(new ClientboundRemoveEntitiesPacket(0),
                            new ClientboundBundlePacket(List.of(new ClientboundRemoveEntitiesPacket(1))))));
                for (int id = 2; id < count; id++)
                    batch.send(viewer, new ClientboundRemoveEntitiesPacket(id));
                assertTrue(sent.isEmpty());
            }

            assertEquals((count + 4095) / 4096, sent.size());
            int id = 0;
            for (int index = 0; index < sent.size(); index++) {
                int size = 0;
                for (var packet : sent.get(index).subPackets()) {
                    var removal = assertInstanceOf(ClientboundRemoveEntitiesPacket.class, packet);
                    var bytes = new FriendlyByteBuf(Unpooled.buffer());
                    try {
                        ClientboundRemoveEntitiesPacket.STREAM_CODEC.encode(bytes, removal);
                        assertEquals(1, bytes.readVarInt());
                        assertEquals(id++, bytes.readVarInt());
                        assertFalse(bytes.isReadable());
                    } finally {
                        bytes.release();
                    }
                    size++;
                }
                assertEquals(Math.min(4096, count - index * 4096), size);
            }
            assertEquals(count, id);
        }
    }

    @Test
    void closesScopeOnUserFailureAndStopsFlushAtTheFirstSendFailure() {
        var sends = new AtomicInteger();
        var confirmations = new AtomicInteger();
        var failure = new IllegalStateException("send failed");
        var userFailure = new IllegalStateException("user failed");
        var viewer = new Object();
        var batch = new MinecraftBatch() {
            @Override protected void sendBundle(Object player, List<Packet<? super ClientGamePacketListener>> packets) {
                if (sends.incrementAndGet() == 2)
                    throw failure;
            }
        };
        assertSame(userFailure, assertThrows(IllegalStateException.class, () -> {
            try (var ignored = batch.use()) {
                batch.send(viewer, new ClientboundRemoveEntitiesPacket(1), confirmations::incrementAndGet);
                throw userFailure;
            }
        }));
        assertEquals(1, sends.get());
        assertEquals(1, confirmations.get());

        assertSame(failure, assertThrows(IllegalStateException.class, () -> {
            try (var ignored = batch.use()) {
                for (int id = 0; id < 4097; id++)
                    batch.send(viewer, new ClientboundRemoveEntitiesPacket(id), confirmations::incrementAndGet);
            }
        }));
        assertEquals(2, sends.get());
        assertEquals(1, confirmations.get());
        try (var ignored = batch.use()) {}
        assertEquals(2, sends.get());
    }

    @Test
    void nestedScopesSendOnlyAtOutermostCloseAndDirectPacketsAreUnchanged() {
        var bundled = new ObjectArrayList<List<String>>();
        var direct = new ObjectArrayList<String>();
        var callbacks = new ObjectArrayList<String>();
        var batch = new StringBatch<Object>() {
            @Override protected void sendBundle(Object viewer, List<String> packets) {
                bundled.add(List.copyOf(packets));
            }
            @Override protected Iterable<? extends String> subPackets(String packet) {
                return packet.equals("bundle") ? List.of("a", "b") : null;
            }
            @Override protected void sendDirect(Object viewer, String packet) { direct.add(packet); }
        };
        var viewer = new Object();
        batch.send(viewer, "bundle", () -> callbacks.add("direct"));
        assertEquals(List.of("bundle"), direct);
        assertEquals(List.of("direct"), callbacks);
        batch.beginBuffer();
        try (var ignored = batch.use()) {
            batch.send(viewer, "bundle", () -> callbacks.add("nested"));
        }
        batch.send(viewer, "c", () -> callbacks.add("outer"));
        assertTrue(bundled.isEmpty());
        assertEquals(List.of("direct"), callbacks);
        batch.endBuffer();
        assertEquals(List.of(List.of("a", "b"), List.of("c")), bundled);
        assertEquals(List.of("direct", "nested", "nested", "outer"), callbacks);
        assertThrows(IllegalStateException.class, batch::endBuffer);
    }

    @Test
    void confirmsOnlySuccessfullySentChunksAndKeepsViewerIdentity() {
        var sends = new ObjectArrayList<List<String>>();
        var confirmed = new ObjectArrayList<String>();
        var first = new String("viewer");
        var second = new String("viewer");
        var batch = new StringBatch<String>() {
            @Override protected void sendBundle(String viewer, List<String> packets) {
                if (packets.contains("failure"))
                    throw new IllegalStateException("send failed");
                sends.add(List.copyOf(packets));
            }
        };
        try (var ignored = batch.use()) {
            batch.send(first, "one");
            batch.send(second, "two");
        }
        assertEquals(2, sends.size());
        assertTrue(sends.contains(List.of("one")));
        assertTrue(sends.contains(List.of("two")));

        assertThrows(IllegalStateException.class, () -> {
            try (var ignored = batch.use()) {
                batch.send(first, "a", () -> confirmed.add("a"));
                batch.send(first, "b", () -> confirmed.add("b"));
                batch.send(first, "failure", () -> confirmed.add("failure"));
                batch.send(first, "c", () -> confirmed.add("c"));
            }
        });
        assertEquals(List.of("a", "b"), confirmed);
        assertFalse(batch.isActive());
    }

    private abstract static class MinecraftBatch extends PacketEntityBatch<Object, Packet<? super ClientGamePacketListener>> {
        @Override protected int packetLimit() { return BundlerInfo.BUNDLE_SIZE_LIMIT; }
        @Override protected Iterable<? extends Packet<? super ClientGamePacketListener>> subPackets(Packet<? super ClientGamePacketListener> packet) {
            return packet instanceof ClientboundBundlePacket bundle ? bundle.subPackets() : null;
        }
        @Override protected void sendDirect(Object viewer, Packet<? super ClientGamePacketListener> packet) { fail("Unexpected direct packet"); }
    }

    private abstract static class StringBatch<Viewer> extends PacketEntityBatch<Viewer, String> {
        @Override protected int packetLimit() { return 2; }
        @Override protected Iterable<? extends String> subPackets(String packet) { return null; }
        @Override protected void sendDirect(Viewer viewer, String packet) { fail("Unexpected direct packet"); }
    }
}
