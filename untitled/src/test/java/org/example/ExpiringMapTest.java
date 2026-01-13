package org.example;

import net.jodah.expiringmap.ExpirationPolicy;
import net.jodah.expiringmap.ExpiringMap;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExpiringMapTest {
    private static void awaitTrue(BooleanSupplier condition, long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(10);
        }
        assertTrue(condition.getAsBoolean(), "condition not met within " + timeoutMillis + "ms");
    }

    @Test
    void expiresAfterDuration() throws Exception {
        ExpiringMap<String, String> map = ExpiringMap.builder()
                .expiration(100, TimeUnit.MILLISECONDS)
                .build();

        map.put("k", "v");
        assertEquals("v", map.get("k"));

        awaitTrue(() -> map.get("k") == null, 500);
    }

    @Test
    void accessPolicyExtendsLifetime() throws Exception {
        ExpiringMap<String, String> map = ExpiringMap.builder()
                .expirationPolicy(ExpirationPolicy.ACCESSED)
                .expiration(120, TimeUnit.MILLISECONDS)
                .build();

        map.put("k", "v");
        Thread.sleep(80);
        assertEquals("v", map.get("k"));

        Thread.sleep(80);
        assertEquals("v", map.get("k"));
    }

    @Test
    void variableExpirationPerEntry() throws Exception {
        ExpiringMap<String, String> map = ExpiringMap.builder()
                .variableExpiration()
                .build();

        map.put("short", "s", ExpirationPolicy.CREATED, 80, TimeUnit.MILLISECONDS);
        map.put("long", "l", ExpirationPolicy.CREATED, 300, TimeUnit.MILLISECONDS);

        awaitTrue(() -> map.get("short") == null, 500);
        assertEquals("l", map.get("long"));
    }

    @Test
    void respectsMaxSizeEviction() {
        ExpiringMap<String, String> map = ExpiringMap.builder()
                .maxSize(2)
                .expiration(1, TimeUnit.DAYS)
                .build();

        map.put("a", "1");
        map.put("b", "2");
        map.put("c", "3");

        assertEquals(2, map.size());
    }

    @Test
    void lazyLoadsEntries() {
        ExpiringMap<String, String> map = ExpiringMap.builder()
                .expiration(1, TimeUnit.MINUTES)
                .entryLoader(key -> "val-" + key)
                .build();

        assertEquals("val-foo", map.get("foo"));
    }

    @Test
    void expirationListenerNotified() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        ExpiringMap<String, String> map = ExpiringMap.builder()
                .expiration(80, TimeUnit.MILLISECONDS)
                .expirationListener((key, value) -> latch.countDown())
                .build();

        map.put("k", "v");

        awaitTrue(() -> latch.getCount() == 0, 500);
    }
}
