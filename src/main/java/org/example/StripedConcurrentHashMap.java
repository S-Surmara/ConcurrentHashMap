package org.example;

import java.util.concurrent.locks.ReentrantLock;

public class StripedConcurrentHashMap<K, V> {
    private static final int DEFAULT_SEGMENTS = 16;
    private static final int DEFAULT_CAPACITY_PER_SEGMENT = 16;
    private static final float LOAD_FACTOR = 0.75f;

    private final Segment<K, V>[] segments;

    @SuppressWarnings("unchecked")
    public StripedConcurrentHashMap() {
        this(DEFAULT_SEGMENTS);
    }

    @SuppressWarnings("unchecked")
    public StripedConcurrentHashMap(int numSegments) {
        segments = new Segment[numSegments];
        for (int i = 0; i < numSegments; i++) {
            segments[i] = new Segment<>(DEFAULT_CAPACITY_PER_SEGMENT);
        }
    }

    private int hash(K key) {
        int h = key.hashCode();
        // Spread bits to reduce collisions in segment selection
        h ^= (h >>> 20) ^ (h >>> 12) ^ (h >>> 7) ^ (h >>> 4);
        return h;
    }

    private Segment<K, V> segmentFor(K key) {
        int hash = hash(key);
        int segmentIndex = (hash >>> 28) & (segments.length - 1);
        return segments[segmentIndex];
    }

    public V put(K key, V value) {
        return segmentFor(key).put(key, hash(key), value);
    }

    public V get(K key) {
        return segmentFor(key).get(key, hash(key));
    }

    public V remove(K key) {
        return segmentFor(key).remove(key, hash(key));
    }

    public V putIfAbsent(K key, V value) {
        return segmentFor(key).putIfAbsent(key, hash(key), value);
    }

    public int size() {
        // Must lock all segments for accurate count
        int total = 0;

        // Lock all segments in order to prevent deadlock
        for (Segment<K, V> segment : segments) {
            segment.lock.lock();
        }

        try {
            for (Segment<K, V> segment : segments) {
                total += segment.count;
            }
        } finally {
            // Unlock in reverse order (not strictly necessary but good practice)
            for (int i = segments.length - 1; i >= 0; i--) {
                segments[i].lock.unlock();
            }
        }

        return total;
    }

    // Inner Segment class - essentially a small synchronized HashMap
    private static class Segment<K, V> {
        final ReentrantLock lock = new ReentrantLock();
        Node<K, V>[] table;
        int count;

        @SuppressWarnings("unchecked")
        Segment(int capacity) {
            table = new Node[capacity];
            count = 0;
        }

        V put(K key, int hash, V value) {
            lock.lock();
            try {
                int index = hash & (table.length - 1);

                for (Node<K, V> node = table[index]; node != null; node = node.next) {
                    if (node.hash == hash && key.equals(node.key)) {
                        V oldValue = node.value;
                        node.value = value;
                        return oldValue;
                    }
                }

                // Add new node
                table[index] = new Node<>(hash, key, value, table[index]);
                count++;

                // Resize if needed (within segment)
                if (count > table.length * LOAD_FACTOR) {
                    resize();
                }

                return null;
            } finally {
                lock.unlock();
            }
        }

        V get(K key, int hash) {
            lock.lock();
            try {
                int index = hash & (table.length - 1);
                for (Node<K, V> node = table[index]; node != null; node = node.next) {
                    if (node.hash == hash && key.equals(node.key)) {
                        return node.value;
                    }
                }
                return null;
            } finally {
                lock.unlock();
            }
        }

        V remove(K key, int hash) {
            lock.lock();
            try {
                int index = hash & (table.length - 1);
                Node<K, V> prev = null;

                for (Node<K, V> node = table[index]; node != null; prev = node, node = node.next) {
                    if (node.hash == hash && key.equals(node.key)) {
                        if (prev == null) {
                            table[index] = node.next;
                        } else {
                            prev.next = node.next;
                        }
                        count--;
                        return node.value;
                    }
                }
                return null;
            } finally {
                lock.unlock();
            }
        }

        V putIfAbsent(K key, int hash, V value) {
            lock.lock();
            try {
                int index = hash & (table.length - 1);

                for (Node<K, V> node = table[index]; node != null; node = node.next) {
                    if (node.hash == hash && key.equals(node.key)) {
                        return node.value;  // Key exists, return current value
                    }
                }

                // Key doesn't exist, add it
                table[index] = new Node<>(hash, key, value, table[index]);
                count++;

                if (count > table.length * LOAD_FACTOR) {
                    resize();
                }

                return null;
            } finally {
                lock.unlock();
            }
        }

        @SuppressWarnings("unchecked")
        private void resize() {
            Node<K, V>[] oldTable = table;
            int newCapacity = oldTable.length * 2;
            Node<K, V>[] newTable = new Node[newCapacity];

            for (Node<K, V> head : oldTable) {
                for (Node<K, V> node = head; node != null; ) {
                    Node<K, V> next = node.next;
                    int newIndex = node.hash & (newCapacity - 1);
                    node.next = newTable[newIndex];
                    newTable[newIndex] = node;
                    node = next;
                }
            }

            table = newTable;
        }
    }

    private static class Node<K, V> {
        final int hash;
        final K key;
        volatile V value;
        Node<K, V> next;

        Node(int hash, K key, V value, Node<K, V> next) {
            this.hash = hash;
            this.key = key;
            this.value = value;
            this.next = next;
        }
    }
}
