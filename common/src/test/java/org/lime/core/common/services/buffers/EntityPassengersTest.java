package org.lime.core.common.services.buffers;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class EntityPassengersTest {
    @Test
    void preservesDeclarationOrderAcrossRemountAndRePair() {
        var fixture = new Fixture();
        var viewer = new Viewer();
        var first = new Node(1, true);
        var second = new Node(2, false);
        var a = new Node(3, false);
        var b = new Node(4, true);
        for (Node node : List.of(first, second, a, b)) node.viewers.add(viewer);
        var buffer = fixture.create();
        declare(buffer, first, b, first, a, first, b);
        assertEquals(List.of("1=[4, 3]"), fixture.drain());
        fixture.unpaired(b, viewer);
        declare(buffer, first, b, first, a);
        assertEquals(List.of("1=[4, 3]"), fixture.drain());
        declare(buffer, first, b, second, a);
        assertEquals(List.of("1=[4]", "2=[3]"), fixture.drain());
        fixture.unregister();
        assertEquals(Set.of("1=[]", "2=[]"), Set.copyOf(fixture.drain()));
        assertThrows(IllegalStateException.class, buffer::beginBuffer);
        assertThrows(IllegalStateException.class, fixture::create);
    }

    @Test
    void chainIsRootFirstAndOnlyVisibleWithAllPairings() {
        var fixture = new Fixture();
        var viewer = new Viewer();
        var root = new Node(1, true);
        var middle = new Node(2, true);
        var leaf = new Node(3, false);
        middle.viewers.add(viewer);
        leaf.viewers.add(viewer);
        var buffer = fixture.create();
        declare(buffer, middle, leaf, root, middle);
        assertTrue(fixture.sent.isEmpty());
        root.viewers.add(viewer);
        declare(buffer, middle, leaf, root, middle);
        assertEquals(List.of("1=[2]", "2=[3]"), fixture.drain());
        assertTrue(buffer.isTracking(viewer, middle, leaf));
        declare(buffer, middle, leaf, root, middle);
        assertTrue(fixture.sent.isEmpty());
        middle.viewers.remove(viewer);
        fixture.unpaired(middle, viewer);
        declare(buffer, middle, leaf, root, middle);
        assertEquals(List.of("1=[]"), fixture.drain());
        middle.viewers.add(viewer);
        declare(buffer, middle, leaf, root, middle);
        assertEquals(List.of("1=[2]", "2=[3]"), fixture.drain());
    }

    @Test
    void nativeOverlayChangesOnlyAfterSuccessfulDelivery() {
        var fixture = new Fixture();
        var viewer = new Viewer();
        var root = new Node(1, false);
        var existing = new Node(2, false);
        var leaf = new Node(3, true);
        root.passengers.add(existing);
        root.viewers.add(viewer);
        leaf.viewers.add(viewer);
        var buffer = fixture.create();
        fixture.batch.beginBuffer();
        declare(buffer, root, leaf);
        assertFalse(buffer.isTracking(viewer, root, leaf));
        assertArrayEquals(new int[]{2}, fixture.merge(viewer, 1, new int[]{2}));
        fixture.batch.endBuffer();
        assertEquals(List.of("1=[2, 3]"), fixture.drain());
        assertTrue(buffer.isTracking(viewer, root, leaf));
        assertArrayEquals(new int[]{2, 4, 3}, fixture.merge(viewer, 1, new int[]{2, 4}));
        fixture.batch.beginBuffer();
        declare(buffer);
        assertTrue(buffer.isTracking(viewer, root, leaf));
        assertArrayEquals(new int[]{2, 3}, fixture.merge(viewer, 1, new int[]{2}));
        fixture.batch.endBuffer();
        assertEquals(List.of("1=[2]"), fixture.drain());
        assertArrayEquals(new int[]{2}, fixture.merge(viewer, 1, new int[]{2}));
        assertFalse(fixture.hasPublishedMounts());
    }

    @Test
    void buffersShareLinksAndValidateConflictingParentsAndCycles() {
        var fixture = new Fixture();
        var viewer = new Viewer();
        var root = new Node(1, true);
        var leaf = new Node(2, true);
        root.viewers.add(viewer);
        leaf.viewers.add(viewer);
        var first = fixture.create();
        var second = fixture.create();
        declare(first, root, leaf);
        declare(second, root, leaf);
        assertEquals(List.of("1=[2]"), fixture.drain());
        second.beginBuffer();
        second.next(new Node(3, true), leaf);
        assertThrows(IllegalArgumentException.class, second::endBuffer);
        second.beginBuffer();
        second.next(leaf, root);
        assertThrows(IllegalArgumentException.class, second::endBuffer);
        declare(second, root, leaf);
        first.close();
        assertTrue(second.isTracking(viewer, root, leaf));
        assertTrue(fixture.sent.isEmpty());
        second.close();
        assertEquals(List.of("1=[]"), fixture.drain());
    }

    @Test
    void explicitPacketIdentityAndDisconnectInvalidatePublication() {
        var fixture = new Fixture();
        var viewer = new Viewer();
        var root = new Node(1, false);
        var leaf = new Node(2, true);
        root.viewers.add(viewer);
        leaf.viewers.add(viewer);
        var buffer = fixture.create();
        declare(buffer, root, leaf);
        assertTrue(fixture.explicit(fixture.sent.get(0)));
        assertFalse(fixture.explicit(new Packet("1=[2]")));
        fixture.batch.beginBuffer();
        declare(buffer, root, leaf);
        root.viewers.remove(viewer);
        leaf.viewers.remove(viewer);
        fixture.disconnect(viewer);
        fixture.batch.endBuffer();
        assertEquals(1, fixture.sent.size());
        assertFalse(fixture.hasPublishedMounts());
        assertFalse(buffer.isTracking(viewer, root, leaf));
    }

    @Test
    void nestedBuffersEmitOnlyFinalMountAfterEarlierSpawn() {
        var fixture = new Fixture();
        var viewer = new Viewer();
        var root = new Node(1, true);
        var firstLeaf = new Node(2, true);
        var secondLeaf = new Node(3, true);
        for (Node node : List.of(root, firstLeaf, secondLeaf)) node.viewers.add(viewer);
        var first = fixture.create();
        var second = fixture.create();
        fixture.batch.beginBuffer();
        declare(first, root, firstLeaf);
        declare(second, root, secondLeaf);
        fixture.batch.send(viewer, new Packet("spawn"));
        assertTrue(fixture.sent.isEmpty());
        fixture.batch.endBuffer();
        assertEquals(List.of("spawn", "1=[2, 3]"), fixture.drain());
        assertTrue(first.isTracking(viewer, root, firstLeaf));
        assertTrue(second.isTracking(viewer, root, secondLeaf));
    }

    @Test
    void failedSecondBundleKeepsOnlyFirstVehiclePublished() {
        var fixture = new Fixture();
        var viewer = new Viewer();
        var first = new Node(1, false);
        var second = new Node(2, false);
        var a = new Node(3, true);
        var b = new Node(4, true);
        for (Node node : List.of(first, second, a, b)) node.viewers.add(viewer);
        var buffer = fixture.create();
        fixture.failAfter = 1;
        assertThrows(IllegalStateException.class, () -> declare(buffer, first, a, second, b));
        assertEquals(1, fixture.sent.size());
        assertNotEquals(buffer.isTracking(viewer, first, a), buffer.isTracking(viewer, second, b));
        fixture.failAfter = Integer.MAX_VALUE;
        fixture.drain();
        declare(buffer, first, a, second, b);
        assertEquals(1, fixture.sent.size());
        assertTrue(buffer.isTracking(viewer, first, a));
        assertTrue(buffer.isTracking(viewer, second, b));
    }

    @Test
    void invalidStaleParentDoesNotHideChildAndIsCleanedUp() {
        var fixture = new Fixture();
        var viewer = new Viewer();
        var root = new Node(1, true);
        var middle = new Node(2, true);
        var leaf = new Node(3, true);
        for (Node node : List.of(root, middle, leaf)) node.viewers.add(viewer);
        var upstream = fixture.create();
        var downstream = fixture.create();
        declare(upstream, root, middle);
        declare(downstream, middle, leaf);
        fixture.drain();
        root.valid = false;
        declare(downstream, middle, leaf);
        assertTrue(downstream.isTracking(viewer, middle, leaf));
        upstream.close();
        downstream.close();
        assertFalse(fixture.managesMount(root));
        assertFalse(fixture.managesMount(middle));
        assertFalse(fixture.hasPublishedMounts());
    }

    private static void declare(BasePassengerBuffer<Node, Viewer> buffer, Node... pairs) {
        try (var ignored = buffer.use()) {
            for (int i = 0; i < pairs.length; i += 2)
                buffer.next(pairs[i], pairs[i + 1]);
        }
    }

    private static final class Viewer {}
    private static final class Node {
        final int id;
        final boolean packet;
        final Set<Viewer> viewers = new ReferenceOpenHashSet<>();
        final List<Node> passengers = new ObjectArrayList<>();
        boolean valid = true;
        private Node(int id, boolean packet) { this.id = id; this.packet = packet; }
    }
    private record Packet(String description) {}

    private static final class Fixture extends EntityPassengers<Node, Viewer, Packet> {
        final List<Packet> sent = new ObjectArrayList<>();
        int failAfter = Integer.MAX_VALUE;
        final PacketEntityBatch<Viewer, Packet> batch = new PacketEntityBatch<>() {
            @Override protected int packetLimit() { return 1; }
            @Override protected void sendBundle(Viewer viewer, List<Packet> packets) {
                if (sent.size() >= failAfter) throw new IllegalStateException("delivery failed");
                sent.addAll(packets);
            }
            @Override protected Iterable<? extends Packet> subPackets(Packet packet) { return null; }
            @Override protected void sendDirect(Viewer viewer, Packet packet) { sent.add(packet); }
            @Override protected void checkAccess() {}
        };

        private List<String> drain() {
            var result = sent.stream().map(Packet::description).toList();
            sent.clear();
            return result;
        }
        @Override protected void checkAccess() {}
        @Override protected int id(Node node) { return node.id; }
        @Override protected boolean valid(Node node) { return node.valid; }
        @Override protected boolean sameWorld(Node a, Node b) { return true; }
        @Override protected Viewer player(Node node) { return null; }
        @Override protected void collectViewers(Node node, Set<Viewer> viewers) { viewers.addAll(node.viewers); }
        @Override protected boolean isPacket(Node node) { return node.packet; }
        @Override protected List<Node> nativePassengers(Node node) { return node.passengers; }
        @Override protected PacketEntityBatch<Viewer, Packet> batch() { return batch; }
        @Override protected Packet packet(int vehicleId, int[] passengers) {
            return new Packet(vehicleId + "=" + Arrays.toString(passengers));
        }
    }
}
