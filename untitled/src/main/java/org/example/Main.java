package org.example;

import net.jodah.expiringmap.ExpirationPolicy;
import net.jodah.expiringmap.ExpiringMap;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class Main {
    public static void main(String[] args) throws Exception {
        basicExpirationDemo();
        accessedPolicyDemo();
        variableExpirationDemo();
        lazyLoadingDemo();
        listenerDemo();
    }

    private static void basicExpirationDemo() throws Exception {
        ExpiringMap<String, String> map = ExpiringMap.builder()
                .expiration(150, TimeUnit.MILLISECONDS)
                .build();

        map.put("k", "v");
        System.out.println("basic: initial=" + map.get("k"));
        Thread.sleep(250);
        System.out.println("basic: after-expire=" + map.get("k"));
    }

    private static void accessedPolicyDemo() throws Exception {
        ExpiringMap<String, String> map = ExpiringMap.builder()
                .expirationPolicy(ExpirationPolicy.ACCESSED)
                .expiration(120, TimeUnit.MILLISECONDS)
                .build();

        map.put("k", "v");
        Thread.sleep(80);
        System.out.println("accessed: refresh-1=" + map.get("k"));
        Thread.sleep(80);
        System.out.println("accessed: refresh-2=" + map.get("k"));
    }

    private static void variableExpirationDemo() throws Exception {
        ExpiringMap<String, String> map = ExpiringMap.builder()
                .variableExpiration()
                .build();

        map.put("short", "s", ExpirationPolicy.CREATED, 100, TimeUnit.MILLISECONDS);
        map.put("long", "l", ExpirationPolicy.CREATED, 400, TimeUnit.MILLISECONDS);
        Thread.sleep(180);
        System.out.println("variable: short=" + map.get("short") + ", long=" + map.get("long"));
    }

    private static void lazyLoadingDemo() {
        ExpiringMap<String, String> map = ExpiringMap.builder()
                .expiration(1, TimeUnit.MINUTES)
                .entryLoader(key -> "val-" + key)
                .build();

        System.out.println("loader: " + map.get("foo"));
    }

    private static void listenerDemo() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        ExpiringMap<String, String> map = ExpiringMap.builder()
                .expiration(100, TimeUnit.MILLISECONDS)
                .expirationListener((key, value) -> {
                    System.out.println("listener: expired " + key + "=" + value);
                    latch.countDown();
                })
                .build();

        map.put("k", "v");
        latch.await(500, TimeUnit.MILLISECONDS);
    }
}
