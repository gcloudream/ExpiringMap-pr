# 针对 ExpiringMap 已公开问题的修复与优化指南

下面分别针对 ExpiringMap 项目中的四个公开问题（#93、#91、#90、#89），提供详尽的修复与优化建议，包括问题背景和期望行为、涉及的源码模块、可能的修复思路、测试方案，以及如何组织提交 Pull Request。

## 问题 #93：超长过期时间失效（Integer.MAX_VALUE 导致过期机制异常）

**背景及目标：** 用户尝试通过将过期时间设置为 `Integer.MAX_VALUE`（极大的值）来实现“永不过期”的效果，但发现这会导致 ExpiringMap 不能正确过期其它条目。举例来说，在一个测试中，用户将键 `"test1"` 的过期时间设为 `Integer.MAX_VALUE` 分钟（意在永不过期），同时插入了另外两个过期时间较短的键 (`"foo"` 10秒，`"foo1"` 15秒)；期望30秒后这两个短生命周期键应已过期被移除。然而测试结果显示，当使用 `Integer.MAX_VALUE` 分钟或类似极端值（如 1,000,000 天）时，短生命周期的键并未如期过期。这说明当前实现无法正确处理超长的过期时长。目标行为是：**允许超长（近似无限）的过期时间而不影响其他键的正常过期**，或者提供明确的“永不过期”支持，让设置超长过期时间的键可被视为永不过期，同时确保其它键按各自TTL正常过期。

 

**涉及的源码模块：** 主要涉及 `ExpiringMap.java` 中管理过期调度的部分，以及与过期时间计算相关的逻辑。ExpiringMap 使用单独的线程追踪条目过期（如Javadoc所述），可能通过优先队列或调度器维护即将过期的键。当开启可变过期（variableExpiration）时，插入/移除的复杂度为 O(log n)——暗示内部可能使用了 **按过期时间排序的数据结构**（如 `DelayQueue` 或 `TreeMap`）来管理各条目的过期时间。因此，相关代码包括：插入新条目时安排过期事件、维护下一个过期时间点的逻辑，可能还有 `ExpirationPolicy` 相关判断等。此外，如果存在将`Integer.MAX_VALUE`转换为毫秒等操作，要检查是否存在**整数溢出**或调度器对超长延迟的限制。

 

**建议的修复思路：**

- **支持显式的“永不过期”设定：** 考虑提供一个明确的方法来表示永不过期。例如，可以引入新的过期策略或特殊值表示“不过期”。一种做法是在 `ExpirationPolicy` 枚举中增加 `NONE`（无过期）策略，或在 `ExpiringMap.Builder` 中增加如 `neverExpire()` 的配置方法。当键使用“不过期”策略时，不为其调度任何过期任务。这样避免用户用极端大数值来模拟永不过期。中用户明确想要“never expire”，因此直接支持这一需求是最佳优化。实现上，需要修改插入逻辑：如果检测到过期时长被设置为特殊标识（例如传入 `Long.MAX_VALUE` 或新策略），则**不将该条目加入过期队列**，并在内部将其过期时间视为无限大。
- **修正调度算法处理超长TTL：** 无论是否提供显式永不过期支持，都应保证调度线程正确处理非常大的过期时间值。目前问题表现是超长TTL条目使其他条目的过期调度失效，这可能是由于调度线程总是等待**最早**过期的条目时间，但当一个条目的过期时间极大而被错误地当作“最早”处理时，线程可能在等待一个过长的时间间隔，导致更早实际过期的其它条目得不到及时处理。因此，需要检查**安排下一个过期事件**的逻辑：当插入一个新的条目时，如果其过期时间比当前调度的下一个过期事件更远，不应影响已有较近期限条目的触发。如果当前实现没有动态调整下一个过期时间任务，那么应修改为：**每次插入/更新条目时，重新计算最近将过期的时间点**，或者使用支持多任务的调度结构（如 `DelayQueue`）自动按到期时间触发。在这种机制下，即使存在一个遥远的过期时间，近期的过期任务也不会被阻塞。
- **防止数据类型溢出：** 检查过期时间的计算是否使用了足够范围的类型。例如，将分钟/天转换为毫秒时，可能溢出32位整数。应使用 `long` 存储计算结果，并在调度时确保延迟值不超出支持范围。如果发现使用`Integer`存储毫秒，必须改为`Long`。`TimeUnit`转换本身返回`long`毫秒，但若中间用了`int`，需要修正。根据反馈，即使用100万分钟(≈2年)能正常工作，但100万天(≈2739年)失败，这提示可能存在**上限**处理不当。应通过单元测试验证各种大TTL值，确保不再出现异常。

**测试方案：** 针对修复后行为，设计以下测试用例：

- **短TTL与超长TTL混合过期测试：** 创建一个启用了可变过期的ExpiringMap，插入一个键A（TTL=极大值，如 `Long.MAX_VALUE` 毫秒或使用“永不过期”配置）、再插入键B（TTL=5秒）和键C（TTL=10秒）。线程休眠例如15秒后，断言键B和键C应当已经过期被移除，而键A仍然存在。如果修复正确，即使存在一个超长TTL的键，短TTL键也会按时过期。
- **极端TTL不影响性能测试：** 插入大量普通TTL条目，以及少数几个使用超长TTL（或“永不”过期）的条目，观察过期线程能够按时清理短TTL条目，同时确认超长TTL条目在测试时段内保持存在。并监测性能，确保没有显著延迟。
- **溢出边界测试：** 若引入“永不过期”标记值，测试使用该标记能否正确保持条目不过期。同时测试将TTL设为非常大的数（例如接近 `Long.MAX_VALUE` 毫秒）不会引发异常或提前过期。可以模拟把过期时间设为 64位长整型最大值减去当前时间，再验证在一个较短时间内键依然存在。

**Pull Request 组织：** 建议将本问题的修改单独提交一个PR，便于维护者review。PR描述中应清晰引用 Issue #93，并解释所做改动（例如：“修复超长过期时间导致的过期失效问题，支持配置永不过期键”）。提交时包括新增的单元测试证明问题已解决。注意保持代码风格一致，尤其是在 ExpiringMap.java 中可能需要添加新的常量或判断逻辑。由于这是对核心过期机制的改动，在PR说明中需强调对其他功能无副作用，并请维护者关注可能的长期调度对系统资源的影响。分离此修复的改动，使其与其他问题（#91/#90/#89）的修复隔离，有助于快速通过审核并关闭该问题。

## 问题 #91：缓存惊群提前失效策略（添加概率性提前过期以减少缓存惊群）

**背景及目标：** “缓存惊群”是指大量缓存条目同时过期时，引发大量请求并发击穿缓存、直接请求后端的现象，也称为雪崩效应或 thundering herd problem。当许多实例或线程在同一时间检测到缓存失效，就会同时重建缓存，给系统造成瞬时巨大压力。Issue #91 建议为 ExpiringMap **增加“概率性提前过期”功能**，通过在实际TTL到期之前，随机让部分请求触发缓存刷新或失效，从而**打散热点键的过期集中性**。目标行为是：**ExpiringMap提供一种可选机制，在键接近过期时以一定概率提前过期（或刷新），并/或对过期时间添加随机抖动（jitter）**，以减少大量键同时失效造成的压力。

 

**涉及的源码模块：** 这属于ExpiringMap的新特性，可能需要修改或扩展以下部分：

- **ExpirationPolicy相关逻辑：** 目前 ExpiringMap 提供 CREATED 和 ACCESSED 两种过期策略。可能需要增加新的过期策略，或在现有策略基础上引入**概率过期的判断**。例如，可以考虑新增一个 ExpirationPolicy 类型（如 `ExpirationPolicy.PROBABILISTIC`）用于启用概率性提前过期。也可能通过 ExpiringMap 内部在每次 `get()` 或 `put()` 时，根据配置进行概率计算。
- **ExpiringMap.Builder：** 需要接口让用户开启此功能并调节参数。例如可以新增 `builder` 方法如 `.enableProbabilisticExpiration(double beta, double jitterPercent)` 等，用于配置概率公式中的参数（beta值等）以及过期时间抖动范围。这样 Builder 构建时可以设置好是否开启该功能以及参数。
- **过期处理线程/方法：** 如果实现概率提前过期，需要在条目被访问或加载时进行判断。ExpiringMap 在读取时（如 `get()` 方法）会根据策略决定是否重置过期时间（ACCESSED策略），因此此处也是插入概率逻辑的潜在位置：当策略启用了概率过期且条目临近其TTL尾声，可能**直接将其判定为过期**（从而触发加载新值或返回空）。实现上，这可能需要ExpiringMap在内部记录每个条目的插入时间或上次刷新时间，以计算已存活时间占TTL的比例。EntryLoader/ExpiringEntryLoader 相关模块也涉及——ExpiringMap支持“懒加载”，因此概率提前过期往往和主动刷新缓存关联。如果有 EntryLoader，则可以在概率条件满足时**提前移除该键**，使随后的 `get` 调用触发 loader 加载新值。
- **过期时间设置部分：** 另一种减少惊群的方法是 TTL **抖动**(Jitter)。源码中涉及 TTL 的设置（如 `ExpirationMap.Builder.expiration(long, TimeUnit)` 及 `put(key, value, duration, unit)`）需要考虑加入随机抖动。实现上，可以在每次计算具体过期时间时，引入一个随机偏移。例如用户设定TTL=600秒，可以在内部将每个键的TTL随机调整±10%等。这需要修改 ExpiringMap.put 和 ExpiringMap.setExpiration 等方法，在设置过期时间时应用抖动参数。

**建议的修复思路：**

- **TTL抖动（Jitter）实现：** 这是相对简单且有效的防惊群手段。在构造ExpiringMap时允许配置一个抖动比率或范围，然后在每次赋予条目过期时间时，乘以(1 ± 随机百分比)。的描述表明，通过将TTL随机上下浮动一部分（例如±10%），能使不同条目或不同实例上的同一条目错开过期时间，从而避免完全同步。。实现上，可以在 ExpiringMap.put(key, val, TTL)时，根据配置的 jitter参数计算实际TTL：例如 `actualTTL = baseTTL * (1 + randomUniform(-jitter, +jitter))`。需要确保实际TTL非负且至少保底1毫秒，以免出现0或负数。若用户未配置 jitter，则按照原TTL。
- **概率提前过期（Early Refresh）实现：** 这是核心且稍复杂的部分。可采用学术论文中的**概率公式**：例如每次访问时，按条目已存活时间占TTL比例计算一个概率 $P$，该概率随时间增加而上升。当随机数小于该概率时，触发提前过期。常见公式：$P = ((当前时间 - 缓存插入时间) / TTL)^{\beta}$，$\beta$在1~2之间用于调节增长曲线。当条目刚插入时 $P$ 很小，接近过期时 $P$ 接近1。例如，当消耗80% TTL时可设5%概率，95% TTL时40%概率。实现步骤：
  1. **参数配置：** 在 Builder 中允许设置 $\beta$ 值（默认1.5等）和启用概率刷新的开关。
  2. **存储元数据：** 为每个条目存储其**创建时间**（或最后刷新时间）。ExpiringMap可能已有此数据用于计算剩余TTL，可以利用或添加字段。
  3. **访问判断：** 修改 `ExpiringMap.get(Object key)` 方法，对于存在的条目且启用了概率过期策略的，计算已存在时长与TTL之比，算出概率值。如果 `Math.random() < P`，则认为该条目需要提前过期。实现上，可以**移除该条目**并触发其过期监听或重新加载：
     - 如果配置了 `EntryLoader`/`ExpiringEntryLoader`，可考虑直接同步调用 loader 更新值，然后返回新值（相当于提前刷新）。或者简单地先移除，让下一次正常的get调用通过 loader 获取新值。
     - 如果没有配置加载器，则提前过期意味着把条目删掉，让调用者得到 null，从而由业务层决定如何处理（可能导致一次缓存未命中从源获取，这正是期望的，把压力分散开）。
  4. **重置过期计时：** 当提前过期发生时，如果是通过移除条目处理，则后续可能由 loader 填充新值，新值TTL重新开始计时。
     此实现需要仔细处理线程安全，确保概率判断和条目移除的原子性。可以利用ExpiringMap内部的锁或 ConcurrentMap 原子操作来完成。另外，**控制提前过期频度**也重要：例如每个具体条目在一次TTL周期内最多被提前刷新一次，避免高并发下多次重复刷新同一条目。可引入一个标志防止在极短时间内对同一键重复概率过期（例如将键的下一次刷新时间限制在TTL的某个范围内）。
- **逐步实现与可选启用：** 由于该功能改变默认缓存行为，应当默认**关闭**，仅在用户配置时启用。可以将 TTL 抖动和概率提前刷新作为独立可选项实现：例如用户可以选择仅开启TTL随机抖动，或同时启用概率提前过期。内部实现可以解耦两者：抖动发生在设置TTL时一次性完成；概率刷新发生在每次访问。组合使用时效果叠加。

**测试方案：**

- **模拟惊群场景测试：** 构造一个场景：大量键具有相同TTL并同时过期。例如生成100个键，TTL都设为5秒（启用variableExpiration）。开启概率提前过期和/或抖动后，将它们插入Map。使用多线程并发在这些键上执行访问操作，并在TTL附近时间观察过期行为。期望结果：键的过期事件不再**全部集中**在5秒整这一刻，而是提前和延后分散开。一种测试验证方法是记录每个键实际过期（或被移除）的时间点，检查这些时间分布是否比未启用策略时更为分散。例如可断言：并非所有键都在同一时间被移除，而是在TTL前后若干秒内逐步过期。还可以统计在TTL达到之前就过期的键比例，以验证概率生效（应在配置概率下有一定比例键提前过期）。
- **热点键并发刷新测试：** 对于概率提前刷新，需要验证同一个键在高并发访问下不会引发多次冗余刷新。测试方法：设置一个键TTL较长（如60秒），启用概率提前过期（例如β=1.5）。模拟多线程高频访问该键，当达到如TTL的90%时概率较高，此时可能触发提前过期。应验证：仅有**一次**过期事件发生，且在过期后该键要么通过 loader 重新加载新值，要么为空。如果有 loader，可以在 loader 方法里增加计数，确保虽然有多个线程并发等待，但 loader 只被触发一次（这需要ExpiringMap对loader可能已有相应的单线程加载保障，如果没有，则可能出现并发多次加载，这可考虑通过ComputeIfAbsent或同步来实现）。
- **抖动效果测试：** 设置较短TTL（比如1秒）并配置显著的抖动范围（例如±50%）。插入一批键，多次运行实验，测量每个键实际过期的时间差异。预期每次运行相同TTL的键会在不同毫秒偏差上过期，而不是总是精确1秒。可以断言这些键的寿命并不全相等，而是在设定范围内随机分布。
- **正确性测试：** 验证无论启用与否，新特性不影响原有正确性。当概率过期和抖动关闭时，ExpiringMap行为应与之前一致。开启后，缓存命中率、过期通知等也要符合预期。例如测试 expirationListener 在概率过期时仍被调用一次，每个键最终都会得到一次过期通知（或刷新）且没有遗漏。

**Pull Request 组织：** 由于此改动属于新功能开发，PR应尽量**模块化**、**文档齐全**：

- 可以将TTL抖动和概率提前过期拆成两个PR，分别解决。也可根据维护者意见合并。如果拆分，先提交TTL抖动的PR（相对简单、容易接受），再提交概率过期PR。在PR描述中清楚说明此功能的目的和用法，最好链接Issue #91以及相关参考资料（比如缓存惊群问题的论文或博客）以证明方案合理性。
- PR需包含充分的单元测试证明新功能有效。由于涉及概率行为，测试要设计为**稳定验证**（比如通过统计多次运行结果或降低随机因素测试）。可以在注释中解释测试思路。
- 更新README或Javadoc：为新加入的Builder选项、ExpirationPolicy（如果添加的话）编写文档说明用法和默认行为。确保用户了解如何启用该特性，以及它如何影响过期监听和加载行为。
- 代码实现上注意保持与原架构风格一致。例如ExpiringMap可能有全局线程池用于过期通知和单线程过期处理，确保新逻辑融入其中且线程安全。引入随机数时使用线程安全的 `ThreadLocalRandom` 等，以免性能瓶颈。
  提交PR后，积极响应维护者可能的反馈，例如对算法参数的调节建议，确保最终方案被项目接受并合并。

## 问题 #90：重复过期通知（maxSize 限制下键被驱逐触发两次过期回调）

**背景及目标：** ExpiringMap允许设置最大容量（maxSize）。当插入条目超过此容量时，最老的条目会被立即移除以腾出空间。Issue #90 报告称：当 Map 达到 maxSize 时，“第一个键会收到两次过期回调”。也就是说，被容量淘汰（evict）的条目，其过期监听器被调用了两次。**期望行为**是：无论何种过期移除原因（超时过期或容量淘汰），每个被移除的条目应只触发一次过期事件回调。

 

**涉及的源码模块：** 相关代码在 `ExpiringMap.java` 中处理**容量满时移除**的部分，以及**过期通知**部分。ExpiringMap.Builder里有 `maxSize(int maxSize)` 的配置，实现上ExpiringMap内部应在每次 `put()` 时检查当前大小，如果超过 maxSize，就选择一个条目移除。查看CSDN博客中的示例可知：“添加第1001个 entry 时，会导致第1个马上过期（即使没到过期时间）”。这表明内部机制是**按插入顺序**淘汰最老的（类似FIFO）默认行为（除非项目实现了LRU淘汰，但从描述看应是按插入顺序）。在代码中，可能存在一个队列或链表维护条目顺序。容量淘汰时，ExpiringMap很可能调用了和超时过期相同的清除逻辑，比如调用过期监听器。因此涉及模块包括：

- 维护条目插入顺序或LRU顺序的数据结构（可能是 `LinkedHashMap` 或类似定制结构）。
- 在 `put()` 方法中检查并驱逐最老条目的逻辑。例如可能有类似 `if(size > maxSize) expireFirstEntry();` 这样的代码。
- `ExpirationListener` 通知机制：ExpiringMap支持同步和异步过期监听，内部实现可能通过一个静态线程池或直接调用。如果容量淘汰使用了相同的代码路径来触发监听，那需要关注避免重复调用。
- 过期调度结构：超时过期的条目也会在全局过期队列/线程中触发通知。如果容量淘汰时**没有**将该条目从过期队列移除，就会导致稍后超时线程再次尝试过期它，从而产生**第二次通知**。这一点很关键，应验证移除条目时是否同步取消了其定时过期任务。

**建议的修复思路：**

- **取消过期任务避免二次通知：** 核心在于防止同一条目被通知两次。推测当前问题原因是：当条目因达到maxSize被移除时，ExpiringMap调用了过期监听（一次通知），但**未从过期调度队列中移除**该条目的记录，导致稍后它原本设定的TTL时间到时，过期线程再次触发一次通知。为解决此问题，必须在驱逐条目时同步更新过期机制：如果ExpiringMap维护了一个 TimerTask 或 DelayQueue 元素来定时清理该条目，需要在手动移除时**取消或移除**对应的定时任务。举例来说，如果使用 `DelayQueue` 存放带过期时间的条目，则应调用 `delayQueue.remove(entry)` 或将该 entry 标记为已过期跳过处理。若使用其他结构，则要确保不会再次处理已移除的键。可以在条目对象中增加一个状态位，例如 `expired = true`，在过期线程要处理它时检测发现已处理过则跳过通知。总之，**保证过期线程不再对已人工移除的条目执行过期操作**。
- **调整过期监听调用逻辑：** 检查容量淘汰过程中如何调用 ExpirationListener。目前可能是调用与正常过期相同的方法。如果改进取消调度后，可避免二次触发。但仍需注意避免**手动移除**和**超时移除**各自调用监听一次的叠加。如果可能的话，也可以在驱逐时选择**不直接调用监听器**，而让过期线程接管通知职责（但这样驱逐的条目会等待TTL超时再通知，不符合预期，因为用户希望知道它被驱逐了）。更好的方案是驱逐时立即通知一次，并**阻止稍后重复通知**。因此可以在驱逐时调用监听后，将该条目从调度中移除。
- **验证监听器实现是否导致双通知：** 排查 ExpiringMap对监听器的实现：同步监听直接在移除时调用；异步监听可能提交到线程池。要确保无论同步异步，以上取消调度策略都应用。若异步监听有自身队列，也要避免将相同事件放入两次。
- **维护条目顺序的数据结构**：如果ExpiringMap用 `LinkedHashMap` (accessOrder=false) 来维护插入顺序实现FIFO淘汰，那么在 removeEldestEntry 时可以利用其方法。同时需要将其与内部过期数据同步更新。可以考虑在ExpiringMap内部封装一个统一的 `removeEntry(key, RemovalCause)` 方法，既处理Map数据结构删除，又处理取消过期调度和通知监听，一次调用解决干净，以减少遗漏。

**测试方案：**

- **容量淘汰通知测试：** 构建一个 ExpiringMap，设置 maxSize 为一个小值（比如3），并注册一个过期监听器用于记录收到的通知事件。依次放入4个不同键（超过容量）。此时第一个插入的键应被立即移除。验证监听器收到的过期通知中包含该被淘汰的键且**只有一条**。随后等待第一个键原本的过期时间（如果它本来有TTL）再过去一些时间，确认监听器**没有**再次收到关于这个键的通知。这样可以确认修复成功（之前错误情况下会收到两次）。
- **容量淘汰结合TTL测试：** 考虑一种情况：被淘汰的键本身TTL可能还很长，但因为容量原因被提前移除。测试应覆盖该键本来也许永远不会超时过期或者TTL设为某值。检查淘汰发生后，无论TTL未到，监听只触发一次。例如：设Map maxSize=2，默认TTL=60秒，插入键1、键2（满），然后插入键3导致键1淘汰。应立即收到键1的过期通知1次。等待60秒后，也不应再有键1的通知。
- **多键淘汰次序测试：** 连续插入超出容量多次，确保每次淘汰的键各自只通知一次，没有遗漏或重复。比如maxSize=2，插入A,B,C,D四个键，会依次淘汰A和B。应分别各收到一次A的过期通知和一次B的通知，没有多余次数。
- **线程安全测试：** 虽然容量淘汰一般在单线程插入场景，但也可模拟多线程同时插入的情况，确保不会因为竞态导致多次通知。同一时刻两个线程各插入一个元素，当总大小超限时，应当仍然只淘汰一个最老键且通知一次（这需要ExpiringMap本身的并发控制保证，同步测试可以验证没有不一致行为）。

**Pull Request 组织：** 这个修复应相对独立，建议单独提交PR引用 Issue #90。PR中解释问题产生的原因和解决方案，例如：“修复maxSize触发的条目过期通知重复调用；现在容量淘汰的条目会从过期调度中移除，保证过期监听器仅调用一次。” 确保包含相应的测试。由于此改动涉及过期通知和容量管理两方面，要在PR说明中让维护者放心：此更改不会影响正常TTL过期流程。可能的话，在代码中添加简要注释说明取消调度/防重复通知的逻辑。通过清晰的叙述和完备的测试，让项目维护者容易理解改动的重要性和正确性，从而顺利接受合并。

## 问题 #89：更新条目过期时间不生效（对同一键重新设置较短TTL无效）

**背景及目标：** ExpiringMap 支持可变过期时间（需要在构建时调用 `.variableExpiration()` 开启），并提供方法在插入时或通过 `setExpiration` 来调整某个键的过期时间。然而Issue #89指出：尝试更新同一键的值和过期时间时，新设的更短过期时间未生效，条目仍按旧的较长时间过期。例如，第一次放入键X，TTL=60秒；随后再次放入**同一键X**（可能是新值）并设置TTL=5秒，但实际观察到该键仍然存活了60秒才过期，而不是5秒。这表明更新操作没有正确重置该键的过期计时。目标行为是：**当键已存在且被更新时，其过期时间应当按照新提供的TTL重新计算并生效**，无论TTL变长还是变短，都应覆盖之前的设定。

 

**涉及的源码模块：** 主要涉及 ExpiringMap 的以下部分：

- **`ExpiringMap.put(K, V, ExpirationPolicy, long duration, TimeUnit unit)`:** 该方法的重载允许在放入键值的同时指定过期策略和时间。需要检查当键已存在时，此方法内部如何处理过期时间参数——当前问题暗示可能**忽略了**新的过期参数或者未正确应用。ExpiringMap.put通常会区分键是否已存在（可能通过 `ConcurrentMap.replace` 或先 `remove` 再 `put`）。如果键存在，可能只更新了值而没有重置过期调度。
- **`ExpiringMap.setExpiration(K key, long duration, TimeUnit unit)`:** 从博客示例看到，ExpiringMap 提供 `setExpiration` 方法用于单独更新某个现有键的TTL。variableExpiration模式下才能使用它（否则会抛异常）。这个方法应当重置指定键的过期计时。如果Issue #89的复现中使用的是 setExpiration，也可能该方法未发挥作用。但根据描述“尝试更新expiry map的value和expiry time…过期仍按之前60s而非5s”，更可能是通过**再次调用put并传新TTL**的方式。两种途径最终效果类似，都需要修改ExpiringMap内部**条目更新逻辑**。
- **内部条目结构及调度：** ExpiringMap很可能对每个条目维护一个过期时间戳或延迟任务。当条目TTL变化时，需要**取消先前任务并调度新任务**。涉及内部数据结构例如前述的 `DelayQueue` 或SortedMap。如果以前存在的条目在队列中的顺序未更新，就会导致按照旧TTL触发过期。
- **ExpirationPolicy影响：** CREATED策略意味着每次创建或更新键都应重置过期计时，而ACCESSED策略是访问时重置。如果使用CREATED策略，那么再次put本身应算一次“更新”触发TTL重置。但显然当前实现未做到这一点。需要确认 ExpiringMap 在 `put` 同键时，是否有调用类似 `resetExpiration(key)` 的逻辑。如果没有，则需要在更新时手动调用。

**建议的修复思路：**

- **统一更新逻辑：** 确保所有更新路径都调用一个统一方法来更新过期时间。例如，可以将 `setExpiration` 的实现和 `put`(存在键)的逻辑合并，避免重复代码和不一致。理想方案是在ExpiringMap内部实现一个私有方法 `updateEntryExpiration(Entry<K,V> entry, long newDuration)`，负责取消旧任务并设置新过期时间，然后在 `put`（键存在）和 `setExpiration` 中共同调用。
- **取消旧过期任务：** 当键存在且过期任务尚未触发，需要**移除或取消**旧的调度任务。可能的方法：如果使用DelayQueue，可以从队列中移除旧的延迟项；如果使用ScheduledExecutor，则可以持有任务的Future然后cancel；或者将Entry的过期时间字段直接更新，并调整其在排序结构中的位置（比如在TreeMap中remove再put）。对于具体实现，应该在ExpiringMap保存必要的信息来完成取消：例如每个entry对象可能含有对调度任务或过期时间节点的引用。
- **重新调度新过期任务：** 计算新的过期时间戳（当前时间 + 新duration），然后将该entry重新加入过期队列/结构。若新的过期时间比原先早，需要确保过期线程**及时感知**这个更近的时间。可以像Issue #93讨论的那样，检查当前下一个过期任务，如果新的任务时间更近，则考虑唤醒或调整线程等待时间。很多实现通过队列已天然支持这一点。
- **ExpirationPolicy的处理：** 虽然CREATED策略下一次put本应重置过期，但实际中允许在put调用中传不同ExpirationPolicy。为简单起见，可规定**二次put使用的ExpirationPolicy参数应该覆盖旧值**。所以实现需更新entry的 expirationPolicy 字段为新值（否则可能出现策略不符）。测试中用户两次put都用了CREATED策略，所以策略未变。但如果策略改变也应应用。
- **考虑TTL变长的情况：** 不仅TTL变短要处理，变长也需要。比如首PUT 5秒，二次PUT变为60秒，如果不取消旧任务，之前5秒的任务会过早移除条目。所以无论变长变短，都必须取消旧过期计划，使用新TTL重新计时。
- **修复 variableExpiration 模式下重复put异常：** 需要确认ExpiringMap在未开启variableExpiration时重复put不同TTL时会抛异常。在variableExpiration开启的情况下才允许，所以 Issue #89场景应已开启该模式（否则用户第二次改TTL会直接异常而不是静默失败）。因此，确保 variableExpiration = true 时流程正确执行，无需处理 variableExpiration=false（那种情况下改变TTL是不允许的）。

**测试方案：**

- **TTL缩短更新测试：** 构造ExpiringMap（variableExpiration=true），插入键`K`，TTL=60秒；等待一段时间（如2秒），然后再次调用 `map.put(K, newValue, ExpirationPolicy.CREATED, 5, TimeUnit.SECONDS)` 来更新值和缩短TTL。之后等待大约5秒后的时间点检查：键`K`应该已经过期不存在于Map。此前存在的问题会导致它依然存在直到原60秒到期。修复后应按新TTL过期。
- **TTL延长更新测试：** 插入键`M`，TTL=5秒；迅速再次调用 `put(M, value2, CREATED, 60秒)` 延长TTL。在5秒出头时检查，键`M`应**仍在**（因为TTL被延长到60秒）。再等待满60秒（从初始插入算起大约60秒，而非仍是5秒）后应过期。此验证确保延长TTL生效，没有因为原来的5秒任务触发而提前删除。
- **setExpiration方法测试：** 除了通过put更新TTL，也应测试直接调用 `map.setExpiration(K, 新TTL)`。例如键N初始TTL 30秒，过了10秒后调用`setExpiration(N, 30, TimeUnit.SECONDS)`重新设为30秒，从现在开始计时。然后总共40秒左右后检查键仍存在（说明延长成功）。再测试缩短情况：键P TTL 30秒，立即`setExpiration(P, 5秒)`缩短，应在5秒后过期。这样覆盖 setExpiration 的效果。
- **重复更新多次测试：** 对同一键连续多次调整TTL，确保每次都以最后一次为准。例如键Q初始TTL 10秒，立刻改为20秒，再立刻改为2秒，则应2秒后过期（中间改动都被最后覆盖）。监听器如果有的话，也应只收到一次过期通知。
- **与ExpirationPolicy.ACCESSED配合测试：** variableExpiration 也允许策略为 ACCESSED（访问重置TTL）。测试场景：键R TTL10秒，策略ACCESSED。放入Map，等待5秒后调用 `map.put(R, newValue, ACCESSED, 5秒)` （既更换值也更换策略和TTL）。预期：策略改为ACCESSED，新TTL5秒应从put时开始算且访问会重置。但因已更换值，我们主要看TTL是否按5秒过期而非旧的10秒。同时在此过程中进行一次 map.get(R)访问，看是否重置过期（因为策略变成ACCESSED）。确保逻辑在策略和TTL都改变时也正确。

**Pull Request 组织：** 在PR中引用 Issue #89，解释问题：“variableExpiration 模式下更新同一键TTL无效”的成因和解决方案。重点说明**新的实现将在键更新时重置过期计时**，符合用户期望。PR应包含上述测试用例，以证明无论 TTL 缩短或延长，行为都符合预期且修复旧有bug。注意在代码修改时兼顾性能，频繁更新TTL的场景应尽量优化（比如避免全局锁开销，如果内部用ConcurrentHashMap，可以利用其原子操作）。在PR评论中，指出类似问题在其他issue中也有人提及（如Issue #77 “Put the same key with different ttl”可能相关），表明此修复具有通用价值。提交时确保通过所有现有测试。最后，在PR描述中附上对维护者的说明：由于这一改动改变了ExpiringMap某些操作的行为（但应是修正Bug），请他们重点关注是否有向后兼容影响。例如，一些使用ExpiringMap的代码可能假设重复put不会改变TTL（虽然这是不合理假设），但通知维护者以获取确认。通过清晰的沟通和完善的验证，增加PR被迅速接受的概率。

 

**参考来源：** 问题描述及代码片段来自 ExpiringMap 项目 GitHub issues 和相关资料：

- Issue #93 提供的测试代码和说明
- Issue #91 建议引入概率性提前过期及参考的缓存雪崩论文
- Issue #90 标题描述了重复回调问题
- Issue #89 标题描述了更新TTL不生效的问题
- ExpiringMap 官方文档和社区示例用于理解现有行为

引用

![img](https://www.google.com/s2/favicons?domain=https://github.com&sz=32)

Setting Integer.MAX_VALUE as duration create problems on the map ? · Issue #93 · jhalterman/expiringmap · GitHub

https://github.com/jhalterman/expiringmap/issues/93

![img](https://www.google.com/s2/favicons?domain=https://github.com&sz=32)

Setting Integer.MAX_VALUE as duration create problems on the map ? · Issue #93 · jhalterman/expiringmap · GitHub

https://github.com/jhalterman/expiringmap/issues/93

![img](https://www.google.com/s2/favicons?domain=https://github.com&sz=32)

Setting Integer.MAX_VALUE as duration create problems on the map ? · Issue #93 · jhalterman/expiringmap · GitHub

https://github.com/jhalterman/expiringmap/issues/93

![img](https://www.google.com/s2/favicons?domain=https://jodah.net&sz=32)

ExpiringMap (ExpiringMap 0.5.12-SNAPSHOT API)

https://jodah.net/expiringmap/javadoc/net/jodah/expiringmap/ExpiringMap.html

![img](https://www.google.com/s2/favicons?domain=https://jodah.net&sz=32)

ExpiringMap (ExpiringMap 0.5.12-SNAPSHOT API)

https://jodah.net/expiringmap/javadoc/net/jodah/expiringmap/ExpiringMap.html

![img](https://www.google.com/s2/favicons?domain=https://github.com&sz=32)

Setting Integer.MAX_VALUE as duration create problems on the map ? · Issue #93 · jhalterman/expiringmap · GitHub

https://github.com/jhalterman/expiringmap/issues/93

![img](https://www.google.com/s2/favicons?domain=https://github.com&sz=32)

Setting Integer.MAX_VALUE as duration create problems on the map ? · Issue #93 · jhalterman/expiringmap · GitHub

https://github.com/jhalterman/expiringmap/issues/93

![img](https://www.google.com/s2/favicons?domain=https://www.systemoverflow.com&sz=32)

Probabilistic Early Refresh and TTL Jitter | Cache Stampede Problem - System Overflow

https://www.systemoverflow.com/learn/caching/cache-stampede/probabilistic-early-refresh-and-ttl-jitter

![img](https://www.google.com/s2/favicons?domain=https://www.systemoverflow.com&sz=32)

Probabilistic Early Refresh and TTL Jitter | Cache Stampede Problem - System Overflow

https://www.systemoverflow.com/learn/caching/cache-stampede/probabilistic-early-refresh-and-ttl-jitter

![img](https://www.google.com/s2/favicons?domain=https://github.com&sz=32)

Adding probabilistic early expiration to reduce cache stampede · Issue #91 · jhalterman/expiringmap · GitHub

https://github.com/jhalterman/expiringmap/issues/91

![img](https://www.google.com/s2/favicons?domain=https://github.com&sz=32)

Adding probabilistic early expiration to reduce cache stampede · Issue #91 · jhalterman/expiringmap · GitHub

https://github.com/jhalterman/expiringmap/issues/91

![img](https://www.google.com/s2/favicons?domain=https://javadoc.io&sz=32)

ExpiringMap.ExpirationPolicy (ExpiringMap 0.4.1 API) - javadoc.io

https://javadoc.io/doc/net.jodah/expiringmap/0.4.1/net/jodah/expiringmap/ExpiringMap.ExpirationPolicy.html

![img](https://www.google.com/s2/favicons?domain=https://www.systemoverflow.com&sz=32)

Probabilistic Early Refresh and TTL Jitter | Cache Stampede Problem - System Overflow

https://www.systemoverflow.com/learn/caching/cache-stampede/probabilistic-early-refresh-and-ttl-jitter

![img](https://www.google.com/s2/favicons?domain=https://www.systemoverflow.com&sz=32)

Probabilistic Early Refresh and TTL Jitter | Cache Stampede Problem - System Overflow

https://www.systemoverflow.com/learn/caching/cache-stampede/probabilistic-early-refresh-and-ttl-jitter

![img](https://www.google.com/s2/favicons?domain=https://www.systemoverflow.com&sz=32)

Probabilistic Early Refresh and TTL Jitter | Cache Stampede Problem - System Overflow

https://www.systemoverflow.com/learn/caching/cache-stampede/probabilistic-early-refresh-and-ttl-jitter

![img](https://www.google.com/s2/favicons?domain=https://www.systemoverflow.com&sz=32)

Probabilistic Early Refresh and TTL Jitter | Cache Stampede Problem - System Overflow

https://www.systemoverflow.com/learn/caching/cache-stampede/probabilistic-early-refresh-and-ttl-jitter

![img](https://www.google.com/s2/favicons?domain=https://www.systemoverflow.com&sz=32)

Probabilistic Early Refresh and TTL Jitter | Cache Stampede Problem - System Overflow

https://www.systemoverflow.com/learn/caching/cache-stampede/probabilistic-early-refresh-and-ttl-jitter

![img](https://www.google.com/s2/favicons?domain=https://www.systemoverflow.com&sz=32)

Probabilistic Early Refresh and TTL Jitter | Cache Stampede Problem - System Overflow

https://www.systemoverflow.com/learn/caching/cache-stampede/probabilistic-early-refresh-and-ttl-jitter

![img](https://www.google.com/s2/favicons?domain=https://www.systemoverflow.com&sz=32)

Probabilistic Early Refresh and TTL Jitter | Cache Stampede Problem - System Overflow

https://www.systemoverflow.com/learn/caching/cache-stampede/probabilistic-early-refresh-and-ttl-jitter

![img](https://www.google.com/s2/favicons?domain=https://jodah.net&sz=32)

ExpiringMap (ExpiringMap 0.5.12-SNAPSHOT API)

https://jodah.net/expiringmap/javadoc/net/jodah/expiringmap/ExpiringMap.html

![img](https://www.google.com/s2/favicons?domain=https://blog.csdn.net&sz=32)

ExpiringMap的使用_net.jodah.expiringmap-CSDN博客

https://blog.csdn.net/shy_1762538422/article/details/113885806

![img](https://www.google.com/s2/favicons?domain=https://github.com&sz=32)

GitHub · Where software is built

https://github.com/jhalterman/expiringmap/issues

![img](https://www.google.com/s2/favicons?domain=https://jodah.net&sz=32)

ExpiringMap.Builder (ExpiringMap 0.5.12-SNAPSHOT API)

https://jodah.net/expiringmap/javadoc/net/jodah/expiringmap/ExpiringMap.Builder.html

![img](https://www.google.com/s2/favicons?domain=https://jodah.net&sz=32)

ExpiringMap (ExpiringMap 0.5.12-SNAPSHOT API)

https://jodah.net/expiringmap/javadoc/net/jodah/expiringmap/ExpiringMap.html

![img](https://www.google.com/s2/favicons?domain=https://blog.csdn.net&sz=32)

ExpiringMap的使用_net.jodah.expiringmap-CSDN博客

https://blog.csdn.net/shy_1762538422/article/details/113885806

![img](https://www.google.com/s2/favicons?domain=https://github.com&sz=32)

GitHub · Where software is built

https://github.com/jhalterman/expiringmap/issues

![img](https://www.google.com/s2/favicons?domain=https://blog.csdn.net&sz=32)

ExpiringMap的使用_net.jodah.expiringmap-CSDN博客

https://blog.csdn.net/shy_1762538422/article/details/113885806

![img](https://www.google.com/s2/favicons?domain=https://blog.csdn.net&sz=32)

ExpiringMap的使用_net.jodah.expiringmap-CSDN博客

https://blog.csdn.net/shy_1762538422/article/details/113885806

![img](https://www.google.com/s2/favicons?domain=https://github.com&sz=32)

Setting Integer.MAX_VALUE as duration create problems on the map ? · Issue #93 · jhalterman/expiringmap · GitHub

https://github.com/jhalterman/expiringmap/issues/93

![img](https://www.google.com/s2/favicons?domain=https://github.com&sz=32)

GitHub · Where software is built

https://github.com/jhalterman/expiringmap/issues

全部来源