# ExpiringMap 使用指南

本指南基于仓库源码与 README/CHANGELOG，面向希望在 Java 项目中使用 ExpiringMap 的开发者。

## 项目概览

- 线程安全、零依赖、高性能的 `ConcurrentMap` 实现，可自动过期条目
- 支持创建时间/访问时间两种过期策略
- 支持最大容量淘汰、懒加载、过期监听器
- Java 6+，示例使用 Lambda 以简化说明

仓库与文档：
- GitHub: https://github.com/jhalterman/expiringmap
- Javadoc: https://jodah.net/expiringmap/javadoc/

## 与其他缓存库对比

| 特性 | ExpiringMap | Guava Cache | Caffeine |
|------|-------------|-------------|----------|
| 零依赖 | ✅ | ❌ (Guava 全家桶) | ❌ |
| 包大小 | ~30KB | ~2.7MB | ~500KB |
| 变量过期 | ✅ 原生支持 | ❌ | ❌ |
| 懒加载 | ✅ | ✅ | ✅ |
| 过期策略 | CREATED/ACCESSED | 写入/访问 | 写入/访问 |
| 异步监听器 | ✅ 内置 | 需手动实现 | ✅ |
| 最低 Java 版本 | 6 | 8 | 8 |

**适用场景**：轻量级项目、对依赖敏感的环境（如 Android、嵌入式）、需要变量过期的场景。

## 常见使用场景

### 1) 缓存 Token / Session
```java
ExpiringMap<String, UserSession> sessionCache = ExpiringMap.<String, UserSession>builder()
    .expiration(30, TimeUnit.MINUTES)
    .expirationPolicy(ExpirationPolicy.ACCESSED)  // 访问续期
    .expirationListener((sessionId, session) -> 
        log.info("Session expired: {}", sessionId))
    .build();
```

### 2) 接口限流器 (Rate Limiter)
```java
ExpiringMap<String, AtomicInteger> rateLimiter = ExpiringMap.<String, AtomicInteger>builder()
    .expiration(1, TimeUnit.MINUTES)
    .expirationPolicy(ExpirationPolicy.CREATED)
    .entryLoader(ip -> new AtomicInteger(0))
    .build();

public boolean allowRequest(String ip, int maxRequests) {
    return rateLimiter.get(ip).incrementAndGet() <= maxRequests;
}
```

### 3) 短期防重复提交
```java
ExpiringMap<String, Boolean> submitLock = ExpiringMap.<String, Boolean>builder()
    .expiration(5, TimeUnit.SECONDS)
    .build();

public boolean trySubmit(String requestId) {
    return submitLock.putIfAbsent(requestId, true) == null;
}
```

### 4) 验证码缓存
```java
ExpiringMap<String, String> captchaCache = ExpiringMap.<String, String>builder()
    .expiration(5, TimeUnit.MINUTES)
    .expirationPolicy(ExpirationPolicy.CREATED)
    .maxSize(10000)
    .build();
```

## 依赖引入

Maven：
```xml
<dependency>
  <groupId>net.jodah</groupId>
  <artifactId>expiringmap</artifactId>
  <version>0.5.11</version>
</dependency>
```

Gradle：
```gradle
implementation "net.jodah:expiringmap:0.5.11"
```

> **💡 提示**：建议访问 [Maven Central](https://search.maven.org/artifact/net.jodah/expiringmap) 获取最新稳定版本号。

## 快速开始

```java
import net.jodah.expiringmap.ExpiringMap;
import net.jodah.expiringmap.ExpirationPolicy;
import java.util.concurrent.TimeUnit;

ExpiringMap<String, String> map = ExpiringMap.builder()
    .expiration(30, TimeUnit.SECONDS)
    .expirationPolicy(ExpirationPolicy.CREATED)
    .maxSize(1000)
    .build();

map.put("k1", "v1");
String value = map.get("k1");
```

## 核心概念

### 过期策略 (ExpirationPolicy)
- `CREATED`: 以创建时间为基准过期
- `ACCESSED`: 以最近访问时间为基准过期，`get` 会重置过期时间

### 变量过期 (variableExpiration)
启用后，可对单个条目设置不同的过期时长/策略，但 `put/remove` 复杂度变为 `O(log n)`。

### 最大容量 (maxSize)
达到容量上限后，新增条目会淘汰“最先过期”的条目（取决于过期策略）。

### 懒加载 (EntryLoader/ExpiringEntryLoader)
`get` 时若 key 不存在，可自动加载并写入缓存。

### 过期监听器
过期时可回调处理。同步监听器会阻塞写入；异步监听器在独立线程池执行。

## API 速览与示例

### 1) Builder 构建器方法

常用方法：
- `builder()` / `build()`：创建与构建
- `expiration(duration, unit)`：设置默认过期时长
- `expirationPolicy(policy)`：设置默认过期策略
- `maxSize(int)`：设置最大容量
- `variableExpiration()`：启用变量过期
- `entryLoader(...)` / `expiringEntryLoader(...)`：配置懒加载（互斥）
- `expirationListener(s)` / `asyncExpirationListener(s)`：配置监听器

示例：
```java
ExpiringMap<String, String> map = ExpiringMap.<String, String>builder()
    .expiration(10, TimeUnit.MINUTES)
    .expirationPolicy(ExpirationPolicy.ACCESSED)
    .maxSize(500)
    .variableExpiration()
    .expirationListener((k, v) -> System.out.println("expired: " + k))
    .asyncExpirationListener((k, v) -> System.out.println("async expired: " + k))
    .build();
```

### 2) 基础 Map 操作

常用方法：
- `get(key)`：不存在时若配置了 Loader，会触发加载
- `put/putIfAbsent/replace/remove`：与 `ConcurrentMap` 语义一致
- `containsKey/containsValue/size/isEmpty`
- `entrySet/keySet/values`：返回**快照视图**（拷贝），修改返回集合不会影响原 Map

#### 线程安全说明

ExpiringMap 是**线程安全**的，单个方法调用（如 `put`、`get`、`remove`）是原子操作。但**复合操作**需注意：

```java
// ❌ 非原子：check-then-act 存在竞态条件
if (!map.containsKey("key")) {
    map.put("key", "value");
}

// ✅ 原子操作：使用 putIfAbsent
map.putIfAbsent("key", "value");

// ❌ 非原子：get-then-modify
String old = map.get("key");
map.put("key", old + "-updated");

// ✅ 原子操作：使用 compute 或外部同步
synchronized(map) {
    String old = map.get("key");
    map.put("key", old + "-updated");
}
```

示例：
```java
map.put("a", "1");
map.putIfAbsent("b", "2");
map.replace("b", "2", "3");
map.remove("a");
```

注意：
当默认策略为 `CREATED` 且新旧值相同，`put` 不会重置过期时间；
当策略为 `ACCESSED`，`put/get` 会重置过期时间。

### 3) 过期控制与查询

这些方法需要启用 `variableExpiration()`：
- `put(key, value, policy)`
- `put(key, value, duration, unit)`
- `put(key, value, policy, duration, unit)`
- `setExpiration(key, duration, unit)`
- `setExpirationPolicy(key, policy)`
- `setExpiration(duration, unit)` (更新默认过期时长)

示例：
```java
ExpiringMap<String, String> map = ExpiringMap.<String, String>builder()
    .variableExpiration()
    .build();

map.put("k1", "v1", ExpirationPolicy.ACCESSED, 5, TimeUnit.MINUTES);
map.setExpiration("k1", 1, TimeUnit.MINUTES);
map.setExpirationPolicy("k1", ExpirationPolicy.CREATED);

long defaultMs = map.getExpiration();
long entryMs = map.getExpiration("k1");
long remainingMs = map.getExpectedExpiration("k1");
ExpirationPolicy policy = map.getExpirationPolicy("k1");
```

### 4) 监听器的动态管理

示例：
```java
ExpirationListener<String, String> listener =
    (k, v) -> System.out.println("expired: " + k);

map.addExpirationListener(listener);
map.removeExpirationListener(listener);

map.addAsyncExpirationListener(listener);
map.removeAsyncExpirationListener(listener);
```

### 5) 懒加载示例

使用 `EntryLoader`：
```java
ExpiringMap<String, String> map = ExpiringMap.<String, String>builder()
    .expiration(5, TimeUnit.MINUTES)
    .entryLoader(key -> "value-for-" + key)
    .build();

String v = map.get("key-1"); // 不存在时自动加载
```

使用 `ExpiringEntryLoader`（可返回 `ExpiringValue` 设置独立过期）：
```java
ExpiringMap<String, String> map = ExpiringMap.<String, String>builder()
    .expiringEntryLoader(key ->
        new ExpiringValue<>("value-for-" + key, ExpirationPolicy.CREATED, 30, TimeUnit.SECONDS))
    .build();

String v = map.get("key-2");
```

### 6) 线程工厂（GAE 等场景）

```java
ExpiringMap.setThreadFactory(r -> new Thread(r, "ExpiringMap-Thread"));
ExpiringMap<String, String> map = ExpiringMap.create();
```

## 辅助类型说明

- `EntryLoader<K, V>`：`V load(K key)`，在 `get` 触发加载
- `ExpiringEntryLoader<K, V>`：`ExpiringValue<V> load(K key)`，支持每条目不同过期
- `ExpirationListener<K, V>`：`void expired(K key, V value)`，条目过期时回调
- `ExpiringValue<V>`：可携带值、过期策略、时长与单位

## 注意事项与最佳实践

### 性能相关
- **变量过期会改变复杂度**：启用 `variableExpiration()` 后，`put`/`remove` 从 `O(1)` 变为 `O(log n)`
- **maxSize 淘汰策略**：淘汰"最先过期"的条目，非 LRU
- **entrySet/keySet/values 返回快照**：遍历时不会抛 `ConcurrentModificationException`，但消耗额外内存

### 监听器相关
- **同步监听器会阻塞写操作**：耗时逻辑（如网络请求、数据库操作）务必使用 `asyncExpirationListener`
- **监听器中抛出异常**：同步监听器异常会阻止后续监听器执行，异步监听器异常仅打印日志

### API 语义
- `getExpectedExpiration(key)`：返回"从当前时刻起剩余毫秒数"
- `getExpiration(key)`：返回配置的过期时长（毫秒），不是时间戳
- `EntryLoader` 和 `ExpiringEntryLoader` **互斥**，不能同时配置

### 常见问题 FAQ

**Q: 为什么 `put` 相同值后条目没有续期？**  
A: 当过期策略为 `CREATED` 且新旧值相同时，不会重置过期时间。改用 `ACCESSED` 策略，或调用 `setExpiration(key, ...)` 手动续期。

**Q: 如何在过期前主动刷新缓存？**  
A: 使用 `getExpectedExpiration(key)` 判断剩余时间，或设置较短过期时间 + `ACCESSED` 策略实现自动续期。

**Q: 懒加载时如何处理加载失败？**  
A: `EntryLoader.load()` 可抛出异常，调用方 `get()` 会收到该异常。建议在 loader 内部处理异常，返回默认值或 `null`。

---

## 参考链接

- [GitHub 仓库](https://github.com/jhalterman/expiringmap)
- [Javadoc 文档](https://jodah.net/expiringmap/javadoc/)
- [Maven Central](https://search.maven.org/artifact/net.jodah/expiringmap)
- [CHANGES.md 变更日志](https://github.com/jhalterman/expiringmap/blob/master/CHANGES.md)
