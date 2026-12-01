# Region Scheduling and Concurrency Improvement Proposals

> Review document only. This PR does not change runtime code or configuration.
> The items below are proposals from a read-only source review. Confirm each against the current implementation and reproduce performance/concurrency concerns before implementing them.

## Executive summary

The most important limitation for compact, dense bases is not the absence of region/worker infrastructure. The project already has regionization, region ownership, asynchronous region tasks, topology updates, and load balancing. The current scheduling unit is still a connected region, however, so a large compact base can remain one hot task while other workers have little useful work.

The safest path is to strengthen the ownership and topology model first, measure the compact-base case, and only then consider splitting a single connected region into independently scheduled pieces. Moving the scheduler wholesale to Rust/C++ is unlikely to solve the underlying ownership problem.

## Priority 1 — Define safe chunk-level ownership before enabling adjacent-chunk parallelism

### Observation

- `Regionizer` groups active spatial sections and merges nearby active sections according to `mergeRadius`.
- With `sectionShift = 0`, a section can correspond to one chunk, but this alone does not make adjacent chunks independent: the production configuration currently enforces a minimum merge radius of 2.
- Existing storage/ownership paths rely on spatial separation between independently ticking regions. In particular, sharded entity storage and foreign-cell access assumptions must be revisited if neighbouring chunks can be assigned to different workers.

### Proposal

Design an explicit ownership contract for chunk-granular execution. Before changing the merge policy, document which operations are:
1. strictly chunk-local;
2. allowed to read neighbouring chunks;
3. allowed to mutate neighbouring chunks;
4. required to be routed to an owning worker or serialized through a handoff.

Then prototype chunk-level scheduling behind an experimental configuration. Keep a conservative fallback that merges chunks whenever an operation cannot be safely isolated.

### Acceptance criteria

- No two workers can concurrently mutate the same owned state.
- Cross-chunk writes have a defined owner/handoff protocol.
- Entity movement, block changes, scheduled ticks, block events, and storage iteration remain correct at region boundaries.
- Tests cover adjacent active chunks, compact connected bases, entity movement across boundaries, and simultaneous boundary updates.

**Important:** Do not treat lowering `mergeRadius` or setting `sectionShift = 0` as a complete fix. The storage and ownership assumptions need to match the new scheduling granularity.

## Priority 2 — Audit topology publication and concurrent readers

### Observation to verify

Topology changes are coordinated by `LevelRegionIndex`, while region tasks run asynchronously. The source paths reviewed suggest that topology/index structures may be mutated during topology updates while some worker-side access checks can consult region/shard information.

A potential concern is concurrent access to ordinary mutable maps (including FastUtil-backed maps) if a worker can read them while the main thread changes topology. Catching a runtime exception and treating the lookup as “not busy” would not protect against a stale or inconsistent read that does not throw.

This is a **race hypothesis, not a confirmed bug**. The exact call paths and thread guarantees should be verified before changing implementation.

### Proposal

- Trace every worker-thread read of regionizer, region-index, shard-ownership, and foreign-access structures.
- Record which thread owns each map and what synchronization/publication guarantee protects each read.
- Add a stress test that repeatedly adds/removes sections and triggers merges/splits while unrelated regions continue ticking.
- If concurrent reads are legitimate, consider publishing immutable topology snapshots (or an equivalent versioned read view) atomically, so workers see one internally consistent topology version.
- If snapshots are not appropriate, establish and document a synchronization/barrier contract that covers every reader, not only the regions directly affected by a topology change.

### Acceptance criteria

- No unsynchronized read/write access to mutable topology maps.
- Stress tests run topology changes concurrently with worker-side ownership and storage lookups.
- Tests assert both safety (no exceptions/corruption) and semantic correctness (no foreign shard access or lost ownership transitions).

## Priority 3 — Measure and, if confirmed, batch topology removals

### Observation

The region split path appears to recompute connected components after section removals. If a large region loses many sections in one update, repeating a full connectivity traversal for each removal could make mass unload/topology changes disproportionately expensive.

This is a complexity concern inferred from the implementation; its real-world impact has not yet been benchmarked.

### Proposal

Instrument topology updates and benchmark removal workloads at increasing region sizes. If repeated traversals are material, batch removals per affected region and recompute connected components once after the batch, while preserving the existing idle-region/topology-blocking guarantees.

### Acceptance criteria

- Benchmark records sections processed, connected-component traversals, topology-update duration, and affected region size.
- Batched and current implementations produce identical region connectivity and ownership results in tests.
- No regression in incremental single-section updates.

## Priority 4 — Add a compact-base benchmark and targeted regression tests

### Coverage gap

The existing benchmark scripts appear to emphasize independent/distant areas. That is useful for measuring scaling across separate regions, but it does not isolate the key workload where a large compact base is merged into one hot region.

Some existing scripts use RCON and modify game state (for example, gamerules, entities, or forceload state). They should not be run against a live world without an explicit test-world/reset procedure.

### Proposal

Add a reproducible benchmark scenario with:
- one dense, compact, continuously active base spanning many chunks;
- several workers available, so idle-worker time can be observed;
- a control scenario with the same approximate work distributed among spatially separated bases;
- fixed entity/block/tick workloads and warm-up periods;
- per-region tick time, queue delay, worker utilization, topology-update time, and total server tick duration.

Add regression tests for:
- chunk-granular section configuration with adjacent chunks;
- large connected-region split/removal;
- repeated merge/split cycles;
- ownership at chunk and storage-shard boundaries;
- topology changes while unrelated region tasks continue.

The benchmark should run only in a disposable, automatically reset test world, never against a user's normal world.

## Priority 5 — Consider splitting a hot region only after the ownership contract exists

### Observation

The current load-balancing model schedules regions; a hot connected region remains one task. Grouping light regions or assigning a heavy region its own task cannot distribute one compact base across multiple workers.

### Proposal

After Priorities 1–4, evaluate a second-stage design that subdivides a hot region into independently owned chunk groups or subregions. This should be a separate scheduling concept from the current connected-region topology, with explicit rules for:
- boundary reads and writes;
- entity transfer and ticking;
- scheduled ticks and block events;
- block/entity lifecycle callbacks;
- cross-partition operations and synchronization;
- safe fallback/temporary coalescing when a workload crosses too many boundaries.

Do not attempt to parallelize arbitrary Create machinery in the first iteration. A large Create contraption can have cross-chunk state and tightly coupled updates. Start with demonstrably local workloads, then investigate whether specific Create subsystems can use explicit handoff/synchronization protocols.

## Preserve existing successful special handling

- **Sable:** retain the existing multithreaded spatial-index and deferred-block-change optimizations. Profile their remaining bottlenecks independently; do not replace working special-case handling as part of a general rewrite.
- **Create chain conveyors:** the existing inbox/handoff path is a useful example of a subsystem-specific cross-region protocol. It should not be assumed to solve arbitrary contraption-wide parallelism.
- **Existing region infrastructure:** this proposal does not suggest rebuilding the Region/Chunk/Worker architecture. The work is about validating and extending its current ownership and scheduling boundaries.

## Native-language compute: profile first, isolate second

A Rust/C++ component may help for CPU-heavy algorithms that can operate on compact primitive data (for example, path/geometry calculations or other measured hot loops). It is not a substitute for safe Minecraft state ownership, and moving the scheduler/regionizer wholesale across an FFI boundary would add complexity around object access, data copies, lifetime, and thread affinity.

Before introducing a native module:
1. profile a representative server workload;
2. identify a self-contained CPU-bound hotspot;
3. define a primitive input/output boundary that does not expose live Minecraft objects;
4. benchmark end-to-end gains including marshaling/copy costs;
5. retain a Java fallback and verify deterministic results.

## Suggested implementation order

1. Map and document thread ownership/publication guarantees (Priority 2).
2. Build the compact-base benchmark and concurrency regression tests (Priority 4).
3. Measure topology-removal costs and batch only if the data supports it (Priority 3).
4. Specify and prototype safe chunk-level ownership (Priority 1).
5. Evaluate hot-region subdivision and selected subsystem integrations (Priority 5).
6. Consider native acceleration only for profiled, isolated hotspots.

## Review checklist for maintainers

- [ ] Confirm the observations against the latest implementation and any in-flight changes.
- [ ] Confirm or dismiss the topology-map race hypothesis with concrete call paths.
- [ ] Validate that the benchmark scenario represents the compact-base workload.
- [ ] Review the chunk-level ownership contract before changing merge/split policy.
- [ ] Keep this work incremental; do not replace already-working Sable/Create special handling without measurements.
