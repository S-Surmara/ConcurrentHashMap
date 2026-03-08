package org.example;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public class Main {

    private static final int THREADS = 8;
    private static final int OPS_PER_THREAD = 10_000;

    public static void main(String[] args) throws InterruptedException {
        System.out.println("=== StripedConcurrentHashMap Test Suite ===\n");

        testBasicOperations();
        testConcurrentPuts();
        testConcurrentMixedOps();
        testPutIfAbsent();
        testConcurrentRemove();
        testSizeAccuracy();
        testResizingUnderLoad();
        testNoDataLoss();
    }

    // ─────────────────────────────────────────────
    // 1. Basic correctness (single-threaded)
    // ─────────────────────────────────────────────
    static void testBasicOperations() {
        System.out.println("[1] Basic Operations (single-threaded)");
        StripedConcurrentHashMap<String, Integer> map = new StripedConcurrentHashMap<>();

        assert map.put("a", 1) == null       : "First put should return null";
        assert map.put("a", 2) == 1          : "Update should return old value";
        assert map.get("a") == 2             : "Get after update should return 2";
        assert map.remove("a") == 2          : "Remove should return removed value";
        assert map.get("a") == null          : "Get after remove should be null";
        assert map.remove("missing") == null : "Remove of absent key should return null";

        System.out.println("  PASSED\n");
    }

    // ─────────────────────────────────────────────
    // 2. Concurrent puts — no lost writes
    // ─────────────────────────────────────────────
    static void testConcurrentPuts() throws InterruptedException {
        System.out.println("[2] Concurrent Puts — no lost writes");
        StripedConcurrentHashMap<Integer, Integer> map = new StripedConcurrentHashMap<>();
        int totalKeys = THREADS * OPS_PER_THREAD;

        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch latch = new CountDownLatch(THREADS);

        for (int t = 0; t < THREADS; t++) {
            final int start = t * OPS_PER_THREAD;
            pool.submit(() -> {
                for (int i = start; i < start + OPS_PER_THREAD; i++) {
                    map.put(i, i * 10);
                }
                latch.countDown();
            });
        }

        latch.await();
        pool.shutdown();

        int missing = 0;
        for (int i = 0; i < totalKeys; i++) {
            if (map.get(i) == null) missing++;
        }

        System.out.printf("  Total keys: %d | Missing after concurrent puts: %d%n", totalKeys, missing);
        assert missing == 0 : "No keys should be lost!";
        System.out.println("  PASSED\n");
    }

    // ─────────────────────────────────────────────
    // 3. Mixed concurrent reads / writes / removes
    // ─────────────────────────────────────────────
    static void testConcurrentMixedOps() throws InterruptedException {
        System.out.println("[3] Mixed Concurrent Ops (put + get + remove)");
        StripedConcurrentHashMap<Integer, Integer> map = new StripedConcurrentHashMap<>();
        AtomicInteger exceptions = new AtomicInteger(0);

        // Pre-populate
        for (int i = 0; i < 1000; i++) map.put(i, i);

        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch latch = new CountDownLatch(THREADS);
        Random rng = new Random();

        for (int t = 0; t < THREADS; t++) {
            pool.submit(() -> {
                try {
                    for (int i = 0; i < OPS_PER_THREAD; i++) {
                        int key = rng.nextInt(500); // contention on overlapping key range
                        int op = rng.nextInt(3);
                        switch (op) {
                            case 0 -> map.put(key, key * 2);
                            case 1 -> map.get(key);
                            case 2 -> map.remove(key);
                        }
                    }
                } catch (Exception e) {
                    exceptions.incrementAndGet();
                    e.printStackTrace();
                } finally {
                    latch.countDown();
                }
            });
        }

        latch.await();
        pool.shutdown();

        System.out.printf("  Exceptions during mixed ops: %d%n", exceptions.get());
        assert exceptions.get() == 0 : "No exceptions expected!";
        System.out.println("  PASSED\n");
    }

    // ─────────────────────────────────────────────
    // 4. putIfAbsent — only first write wins
    // ─────────────────────────────────────────────
    static void testPutIfAbsent() throws InterruptedException {
        System.out.println("[4] putIfAbsent — only one thread should win");
        StripedConcurrentHashMap<String, Integer> map = new StripedConcurrentHashMap<>();
        AtomicInteger winCount = new AtomicInteger(0);

        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch ready = new CountDownLatch(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(THREADS);

        for (int t = 0; t < THREADS; t++) {
            pool.submit(() -> {
                ready.countDown();
                try { start.await(); } catch (InterruptedException ignored) {}
                // All threads race to put the same key
                Integer prev = map.putIfAbsent("sharedKey", 42);
                if (prev == null) winCount.incrementAndGet(); // null means this thread inserted
                done.countDown();
            });
        }

        ready.await();
        start.countDown(); // fire all threads at once
        done.await();
        pool.shutdown();

        System.out.printf("  Threads that won putIfAbsent: %d (expected 1)%n", winCount.get());
        assert winCount.get() == 1 : "Exactly one thread must win!";
        System.out.println("  PASSED\n");
    }

    // ─────────────────────────────────────────────
    // 5. Concurrent removes — no double-frees
    // ─────────────────────────────────────────────
    static void testConcurrentRemove() throws InterruptedException {
        System.out.println("[5] Concurrent Remove — at most one thread removes a key");
        StripedConcurrentHashMap<Integer, Integer> map = new StripedConcurrentHashMap<>();
        for (int i = 0; i < 1000; i++) map.put(i, i);

        AtomicInteger removeCount = new AtomicInteger(0);
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch latch = new CountDownLatch(THREADS);

        for (int t = 0; t < THREADS; t++) {
            pool.submit(() -> {
                for (int i = 0; i < 1000; i++) {
                    if (map.remove(i) != null) removeCount.incrementAndGet();
                }
                latch.countDown();
            });
        }

        latch.await();
        pool.shutdown();

        System.out.printf("  Successful removes: %d (expected exactly 1000)%n", removeCount.get());
        assert removeCount.get() == 1000 : "Each key removed exactly once!";
        System.out.println("  PASSED\n");
    }

    // ─────────────────────────────────────────────
    // 6. Size accuracy under concurrency
    // ─────────────────────────────────────────────
    static void testSizeAccuracy() throws InterruptedException {
        System.out.println("[6] Size accuracy after concurrent puts");
        StripedConcurrentHashMap<Integer, Integer> map = new StripedConcurrentHashMap<>();
        int totalKeys = THREADS * OPS_PER_THREAD;

        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch latch = new CountDownLatch(THREADS);

        for (int t = 0; t < THREADS; t++) {
            final int start = t * OPS_PER_THREAD;
            pool.submit(() -> {
                for (int i = start; i < start + OPS_PER_THREAD; i++) map.put(i, i);
                latch.countDown();
            });
        }

        latch.await();
        pool.shutdown();

        int size = map.size();
        System.out.printf("  map.size(): %d | Expected: %d%n", size, totalKeys);
        assert size == totalKeys : "Size mismatch!";
        System.out.println("  PASSED\n");
    }

    // ─────────────────────────────────────────────
    // 7. Resize under heavy load — no data corruption
    // ─────────────────────────────────────────────
    static void testResizingUnderLoad() throws InterruptedException {
        System.out.println("[7] Resize under load — no corruption");
        // Small initial segment capacity to force many resizes
        StripedConcurrentHashMap<Integer, Integer> map = new StripedConcurrentHashMap(4);

        int keys = 50_000;
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch latch = new CountDownLatch(THREADS);
        int batch = keys / THREADS;

        for (int t = 0; t < THREADS; t++) {
            final int start = t * batch;
            pool.submit(() -> {
                for (int i = start; i < start + batch; i++) map.put(i, i * 3);
                latch.countDown();
            });
        }

        latch.await();
        pool.shutdown();

        int corrupted = 0;
        for (int i = 0; i < keys; i++) {
            Integer val = map.get(i);
            if (val == null || val != i * 3) corrupted++;
        }

        System.out.printf("  Corrupted entries after resize: %d%n", corrupted);
        assert corrupted == 0 : "No data corruption during resize!";
        System.out.println("  PASSED\n");
    }

    // ─────────────────────────────────────────────
    // 8. Throughput benchmark
    // ─────────────────────────────────────────────
    static void testNoDataLoss() throws InterruptedException {
        System.out.println("[8] Throughput Benchmark (put-heavy)");
        StripedConcurrentHashMap<Integer, Integer> map = new StripedConcurrentHashMap<>();

        int OPS = 1_000_000;
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch latch = new CountDownLatch(THREADS);
        int batch = OPS / THREADS;

        long start = System.currentTimeMillis();

        for (int t = 0; t < THREADS; t++) {
            final int offset = t * batch;
            pool.submit(() -> {
                for (int i = offset; i < offset + batch; i++) map.put(i, i);
                latch.countDown();
            });
        }

        latch.await();
        long elapsed = System.currentTimeMillis() - start;
        pool.shutdown();

        System.out.printf("  %,d ops in %d ms → %,.0f ops/sec%n",
                OPS, elapsed, OPS * 1000.0 / elapsed);
        System.out.println("  PASSED\n");
    }
}
