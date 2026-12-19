package org.lime.core.common.services.buffers;

import org.jetbrains.annotations.Nullable;

import com.google.common.collect.MapMaker;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.Reference2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Owns declarative client-side passenger links without changing native riding state. */
public abstract class EntityPassengers<E, V, P> {
    private final List<Buffer> buffers = new ObjectArrayList<>();
    private final Map<E, Mount> mounts = new Reference2ObjectOpenHashMap<>();
    private final Map<P, Boolean> explicit = new MapMaker().weakKeys().makeMap();
    private Graph current = new Graph();
    private final Map<Integer, Map<V, int[]>> published = new ConcurrentHashMap<>();
    private boolean closed;

    public BasePassengerBuffer<E, V> create() {
        return registerBuffer(new Buffer());
    }

    protected final <B extends Buffer> B registerBuffer(B buffer) {
        checkAccess();
        if (closed) throw new IllegalStateException("Passenger service closed");
        buffers.add(buffer);
        return buffer;
    }

    public void unregister() {
        checkAccess();
        if (closed) return;
        closed = true;
        for (Buffer buffer : buffers) buffer.closed = true;
        buffers.clear();
        current = new Graph();
        flush();
    }

    public void disconnect(V viewer) {
        checkAccess();
        for (Mount mount : mounts.values()) {
            mount.sent.remove(viewer);
            mount.dirty.remove(viewer);
            unpublishEmpty(mount);
        }
    }

    public void unpaired(E entity, V viewer) {
        checkAccess();
        Mount own = mounts.get(entity);
        if (own != null) {
            own.sent.remove(viewer);
            own.dirty.remove(viewer);
            unpublishEmpty(own);
        }
        // Preserve the delivered list so the next pass can resend or remove it.
        int passengerId = id(entity);
        for (Mount mount : mounts.values()) {
            int[] ids = mount.sent.get(viewer);
            if (ids != null && contains(ids, passengerId))
                mount.dirty.add(viewer);
        }
    }

    public boolean managesMount(E entity) {
        if (mounts.containsKey(entity) || current.children.containsKey(entity)) return true;
        for (Buffer buffer : buffers)
            if (buffer.next != null)
                for (Link link : buffer.next)
                    if (link.vehicle == entity) return true;
        return false;
    }

    public boolean hasPublishedMounts() {
        return !published.isEmpty();
    }

    public int[] merge(V viewer, int vehicleId, int[] nativePassengers) {
        Map<V, int[]> audience = published.get(vehicleId);
        return audience == null ? nativePassengers : mergeIds(nativePassengers, audience.get(viewer));
    }

    public boolean explicit(P packet) {
        return explicit.containsKey(packet);
    }

    private void unpublishEmpty(Mount mount) {
        if (!mount.packetVehicle && mount.sent.isEmpty())
            published.remove(mount.id, mount.sent);
    }

    private static boolean contains(int[] array, int value) {
        for (int id : array) if (id == value) return true;
        return false;
    }

    private static int[] mergeIds(int[] nativeIds, int @Nullable [] virtualIds) {
        if (virtualIds == null || virtualIds.length == 0) return nativeIds;
        int[] result = Arrays.copyOf(nativeIds, nativeIds.length + virtualIds.length);
        int size = nativeIds.length;
        for (int id : virtualIds)
            if (!contains(nativeIds, id)) result[size++] = id;
        return size == nativeIds.length ? nativeIds : Arrays.copyOf(result, size);
    }

    private final class Link {
        private final E vehicle, passenger;
        private Link(E vehicle, E passenger) {
            this.vehicle = vehicle;
            this.passenger = passenger;
        }
    }

    private final class Graph {
        private final Map<E, E> parents = new Reference2ObjectOpenHashMap<>();
        private final Map<E, List<E>> children = new Reference2ObjectLinkedOpenHashMap<>();
        private final List<E> order = new ObjectArrayList<>();

        private void add(Link link) {
            if (!linkValid(link)) return;
            E previous = parents.putIfAbsent(link.passenger, link.vehicle);
            if (previous == link.vehicle) return;
            if (previous != null) throw new IllegalArgumentException("Passenger already has a vehicle");
            children.computeIfAbsent(link.vehicle, vehicle -> new ObjectArrayList<>()).add(link.passenger);
        }
    }

    private Graph graph(Buffer replacement, List<Link> proposed) {
        Graph graph = new Graph();
        for (Buffer buffer : buffers)
            for (Link link : buffer == replacement ? proposed : buffer.links)
                graph.add(link);
        for (E entity : graph.children.keySet())
            if (!graph.parents.containsKey(entity)) graph.order.add(entity);
        for (int i = 0; i < graph.order.size(); i++)
            for (E child : graph.children.get(graph.order.get(i)))
                if (graph.children.containsKey(child)) graph.order.add(child);
        if (graph.order.size() != graph.children.size()) throw new IllegalArgumentException("Passenger cycle");
        return graph;
    }

    private boolean linkValid(Link link) {
        return valid(link.vehicle) && valid(link.passenger) && sameWorld(link.vehicle, link.passenger);
    }

    protected class Buffer implements BasePassengerBuffer<E, V> {
        private List<Link> links = new ObjectArrayList<>();
        private @Nullable List<Link> next;
        private boolean closed;

        private void check() {
            checkAccess();
            if (closed) throw new IllegalStateException("Passenger buffer closed");
        }

        @Override public void beginBuffer() {
            check();
            if (next != null) throw new IllegalStateException("Passenger buffer already begun");
            next = new ObjectArrayList<>();
        }

        @Override public void next(E vehicle, E passenger) {
            check();
            if (next == null) throw new IllegalStateException("Passenger buffer not begun");
            Link link = new Link(vehicle, passenger);
            if (!linkValid(link)) throw new IllegalArgumentException("Invalid passenger link");
            next.add(link);
        }

        @Override public void endBuffer() {
            check();
            if (next == null) throw new IllegalStateException("Passenger buffer not begun");
            List<Link> pass = next;
            next = null;
            current = graph(this, pass);
            links = pass;
            flush();
        }

        @Override public boolean isTracking(V viewer, E vehicle, E passenger) {
            checkAccess();
            if (closed) return false;
            Mount mount = mounts.get(vehicle);
            int[] ids = mount == null ? null : mount.sent.get(viewer);
            return ids != null && contains(ids, id(passenger)) && !mount.dirty.contains(viewer);
        }

        @Override public void close() {
            if (closed) return;
            check();
            closed = true;
            next = null;
            links = List.of();
            buffers.remove(this);
            current = graph(null, List.of());
            flush();
        }
    }

    private final class Mount {
        private final E entity;
        private final int id;
        private final boolean packetVehicle;
        private final Map<V, int[]> sent;
        private final Set<V> dirty = new ReferenceOpenHashSet<>();
        private Mount(E entity) {
            this.entity = entity;
            id = id(entity);
            packetVehicle = isPacket(entity);
            sent = packetVehicle ? new Reference2ObjectOpenHashMap<>() : new ConcurrentHashMap<>();
        }
    }

    private Set<V> audience(E entity, Map<E, Set<V>> cache) {
        return cache.computeIfAbsent(entity, value -> {
            Set<V> result = new ReferenceOpenHashSet<>();
            if (valid(value)) {
                collectViewers(value, result);
                V self = player(value);
                if (self != null) result.add(self);
            }
            return result;
        });
    }

    private void flush() {
        try (var ignored = batch().use()) {
            batch().beforeFlush(this, this::synchronize);
        }
    }

    private void synchronize() {
        checkAccess();
        // A declared edge can go stale between the final pass and packet delivery.
        // Rebuild only in that case, using the same filtering as validation.
        for (var entry : current.parents.entrySet()) {
            if (!valid(entry.getKey()) || !valid(entry.getValue()) || !sameWorld(entry.getKey(), entry.getValue())) {
                current = graph(null, List.of());
                break;
            }
        }
        Graph graph = current;
        Map<E, Set<V>> audiences = new Reference2ObjectOpenHashMap<>();
        Map<E, Set<V>> visible = new Reference2ObjectOpenHashMap<>();
        List<E> order = new ObjectArrayList<>(graph.order);
        for (E entity : order) mounts.computeIfAbsent(entity, Mount::new);
        for (Mount mount : mounts.values())
            if (!graph.children.containsKey(mount.entity)) order.add(mount.entity);
        for (E entity : order) {
            Mount mount = mounts.get(entity);
            List<E> passengers = graph.children.getOrDefault(entity, List.of());
            Set<V> audience = audience(entity, audiences);
            Set<V> parent = visible.get(graph.parents.get(entity));
            Set<V> viewers = parent == null ? audience : new ReferenceOpenHashSet<>(audience);
            if (parent != null) viewers.retainAll(parent);
            visible.put(entity, viewers);
            mount.sent.keySet().retainAll(audience);
            mount.dirty.retainAll(audience);
            unpublishEmpty(mount);
            for (V viewer : audience) {
                int[] ids = viewers.contains(viewer)
                        ? passengers.stream().filter(p -> audience(p, audiences).contains(viewer)).mapToInt(this::id).toArray()
                        : new int[0];
                int[] previous = mount.sent.getOrDefault(viewer, new int[0]);
                if (Arrays.equals(previous, ids) && !mount.dirty.contains(viewer))
                    continue;
                int[] nativeIds = mount.packetVehicle ? new int[0]
                        : nativePassengers(entity).stream().mapToInt(this::id).toArray();
                P packet = packet(mount.id, mergeIds(nativeIds, ids));
                if (!mount.packetVehicle) explicit.put(packet, Boolean.TRUE);
                batch().send(viewer, packet, () -> {
                    mount.dirty.remove(viewer);
                    if (ids.length == 0) mount.sent.remove(viewer);
                    else {
                        mount.sent.put(viewer, ids);
                        if (!mount.packetVehicle) published.put(mount.id, mount.sent);
                    }
                    unpublishEmpty(mount);
                    if (ids.length == 0 && mount.sent.isEmpty() && !current.children.containsKey(entity))
                        mounts.remove(entity, mount);
                });
            }
        }
        mounts.values().removeIf(mount -> !graph.children.containsKey(mount.entity)
                && mount.sent.isEmpty());
    }

    protected abstract void checkAccess();
    protected abstract int id(E entity);
    protected abstract boolean valid(E entity);
    protected abstract boolean sameWorld(E first, E second);
    protected abstract @Nullable V player(E entity);
    protected abstract void collectViewers(E entity, Set<V> viewers);
    protected abstract boolean isPacket(E entity);
    protected abstract List<? extends E> nativePassengers(E entity);
    protected abstract PacketEntityBatch<V, ? super P> batch();
    protected abstract P packet(int vehicleId, int[] passengers);
}
