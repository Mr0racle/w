# Region Scheduling and Concurrency Improvement Proposals

> Review/proposal document only. This PR changes documentation, not runtime code or configuration.
> These are design proposals based on a static review. Validate each against the latest implementation and in-flight work before coding. The topology-map race described below is a hypothesis, not a confirmed defect.

## Executive summary

The dominant workload problem is a large compact base becoming one connected region and therefore one scheduling bottleneck. The existing region/worker infrastructure and the current optimizations are valuable; the goal is not to replace them or rewrite the mod.

The key design change should be to stop treating **spatial proximity as proof that two areas must share one ticking owner**. Keep the safety guarantees that region ownership currently provides, but distinguish:

- **Topology / safety ownership:** which mutable Minecraft state must be protected from concurrent access.
- **Scheduling partitions:** independently executable pieces of work that can be assigned to different workers when their state and cross-boundary interactions are safe.

A region should become larger only when there is a real shared-state dependency that cannot be handled by ownership routing or a controlled handoff. The merge/split operation itself should be a transaction: quiesce affected work, stage a new topology, transfer ownership, atomically publish one complete version, then resume. Never mutate the live topology piecemeal while workers can still read it.

## Priority 1 — Replace proximity-driven over-merging with dependency-driven ownership

### Current limitation

- `Regionizer` groups active spatial sections and merges nearby active sections according to `mergeRadius`.
- `sectionShift = 0` makes sections chunk-granular, but does not stop adjacent active chunks from merging when the configured merge radius connects them.
- The current load-balancing unit is a connected region. A single large compact base can therefore remain one hot task even when multiple workers are idle.
- Existing sharded entity-storage and foreign-cell rules rely on the current separation/ownership assumptions. Simply lowering `mergeRadius` would invalidate assumptions that need to be redesigned first.

### Proposed model

Do not merge two areas merely because they are neighbours or fall within a geometric radius. Use spatial proximity to identify *possible interactions*, then decide ownership based on the interaction contract:

1. **Local state stays local.** A chunk (or smaller existing safe ownership unit, if supported) has one authoritative ticking owner for its mutable state during a tick epoch.
2. **Cross-boundary reads are explicit.** A read may use an immutable/versioned snapshot or a documented read lease. It must not traverse another worker's live mutable collections without synchronization.
3. **Cross-boundary writes are routed.** A worker must not directly mutate another partition's blocks, entities, block entities, tick queues, or storage. It emits a command to the owning partition's inbox; the owner applies it at a defined phase.
4. **Operations requiring atomic shared state declare that dependency.** If an operation cannot be made safe with a routed command, snapshot, or subsystem-specific protocol, the involved ownership units must temporarily share one execution owner.
5. **Unknown mod behavior remains conservative.** Keep a compatibility fallback for unclassified operations/mod integrations. Do not assume arbitrary mod code is chunk-local.

The resulting merge graph should represent **must-share-owner dependencies**, not simply adjacency of active chunks. Compute connected components of that dependency graph to determine which units truly need one owner. A geometric halo/guard can still be retained for collision/query safety, but it should not automatically force all nearby ticking work into one task.

### Hysteresis and merge policy

- Merge only when a dependency cannot be safely routed or synchronized, or when measured scheduling overhead exceeds the benefit of separation.
- Prefer stable ownership. Add a cooldown/minimum dwell time and asymmetric split/merge thresholds so a boundary does not oscillate between merged and split states every few ticks.
- Keep a conservative fallback: if a cross-boundary operation cannot be classified or routed, temporarily coalesce the affected units and record why. Do not silently allow unsafe parallel access.
- Record a merge reason (shared mutable object, unsupported callback, active transaction, etc.) so profiling can show which rule is preventing parallelism.
- Do not use a single global `mergeRadius` as a proxy for all mod interaction semantics.

This is the most direct route to fixing compact-base underutilization without throwing away the existing optimization work.

## Priority 2 — Make every topology merge/split a transactional publication

This is the concurrency-critical part. Merging and splitting must have the same strict protocol; neither operation may expose a half-updated ownership map.

### Proposed transaction protocol

1. **Plan against a stable version.** Read the currently published immutable topology snapshot and its monotonically increasing `topologyEpoch`. Build a proposed merge/split plan off to the side; do not mutate the active maps while planning.
2. **Identify the complete affected set.** Include every partition whose ownership, entity storage shard, scheduled-tick queue, block-event queue, task queue, or cross-boundary inbox/outbox will change. Expand the set until all ownership-transfer dependencies are covered.
3. **Quiesce only the affected set.** Mark those partitions as `QUIESCING` for the old epoch. Stop dispatching new tick tasks for them, but allow unrelated partitions to continue. Any new cross-boundary command targeting a quiescing partition is queued in its transition inbox, not applied against half-migrated state.
4. **Drain in-flight work.** Wait for all tasks/read leases that can touch the affected state to finish. Drain or explicitly carry over pending handoffs. A timeout must abort/defer the topology transaction; it must never mean “assume idle” and continue with ownership transfer.
5. **Stage migration privately.** Build the new owner map and new topology/index structures in temporary objects. Move or re-key entity/storage shards and transfer pending ticks/events/tasks using deterministic ownership rules. Preserve entity identity and ensure each pending action is transferred exactly once.
6. **Validate before publication.** Check that every active ownership unit has exactly one owner; no mutable shard is owned by two partitions; every queued cross-boundary command has one destination; all migrated queues and indexes are internally consistent; and the planned dependency constraints are satisfied.
7. **Publish atomically.** Publish one immutable topology snapshot with a single atomic-reference swap (or an equivalent synchronization primitive with a documented happens-before guarantee). The snapshot contains the epoch, owner lookup, region/partition membership, and the indexes needed by worker-side ownership checks. Never publish its maps one by one.
8. **Resume on the new epoch.** Tasks carry the epoch they were scheduled against. A task from an old epoch must not start against new ownership; reject/reschedule it. Replay transition-inbox commands through the new owner in a defined order, then mark the new partitions runnable.
9. **Retire old state only after readers are gone.** Keep the old snapshot valid until all readers holding it have completed (or use immutable snapshots whose lifetime is naturally safe). Then reclaim old structures.

### Failure and cancellation rules

- If planning, draining, migration, or validation fails, discard the staged topology and leave the old published topology authoritative.
- Do not partially roll back live maps; there should be nothing to roll back because the active snapshot was never mutated.
- A blocked/slow affected partition delays only that topology transaction, not unrelated region ticks.
- Log transaction epoch, affected partition IDs, wait/drain duration, migration counts, validation failures, and abort reason. This makes rare race reports diagnosable.

### Why this is safer

Workers always read one internally consistent topology version. They cannot observe a new owner map with old shard membership, or vice versa. The quiescence/drain step prevents old-epoch tasks from mutating state after it has moved. Atomic publication alone is not enough: it must be combined with draining old writers and epoch-checking task dispatch.

## Priority 3 — Audit topology readers and close any unsynchronized access

### Observation to verify

Topology changes are coordinated by `LevelRegionIndex`, while region tasks run asynchronously. The reviewed source paths suggest worker-side ownership/storage checks may consult region/shard information while topology changes are being applied.

A potential concern is concurrent access to ordinary mutable maps (including FastUtil-backed maps) if a worker reads them while the main thread mutates them. Catching a runtime exception and treating the lookup as “not busy” does not protect against a stale or inconsistent read that does not throw.

This is a **race hypothesis, not a confirmed bug**. Trace the exact call paths and thread guarantees before concluding that a race exists.

### Proposal

- Inventory every worker-thread read of `Regionizer`, `LevelRegionIndex`, shard ownership, foreign-access statistics, and storage indexes.
- For each structure, document its writer thread, readers, publication mechanism, and whether readers can overlap topology changes.
- Route worker lookups through the immutable published topology view described above, or through an explicitly synchronized read protocol.
- Remove any “catch exception => treat as not busy/safe” fallback where it can turn an inconsistent lookup into permission to access foreign mutable state. Fail closed: defer/route the operation or abort the current work item.
- Add a stress test that repeatedly adds/removes sections and triggers merges/splits while unrelated regions perform ownership and storage lookups.

### Acceptance criteria

- No unsynchronized read/write access to mutable topology maps.
- Every worker task is associated with a topology epoch.
- Tests verify no stale-epoch task can mutate state after ownership transfer.
- Stress tests assert semantic correctness, not merely absence of exceptions: no duplicate owners, foreign shard mutation, lost entities, duplicate/lost scheduled ticks, or lost handoff commands.

## Priority 4 — Introduce scheduling partitions inside a large safe topology component

Dependency-driven ownership may still leave a large component where some operations genuinely share state. Do not immediately turn every chunk into a separate worker task. Instead, evaluate a second-level partitioning model:

- Keep the existing region/topology component as a conservative safety envelope where required.
- Divide its workload into bounded chunk groups or subregions with explicit owners when their state can be isolated.
- Schedule those partitions independently; use a boundary command queue for cross-partition writes and immutable snapshots/read leases for permitted reads.
- Track cross-partition traffic. If a pair of partitions constantly exchanges mutations, coalesce them based on measured cost or a declared must-share-owner dependency.
- Use deterministic tick phases: collect commands, execute local work, publish read snapshots, route/apply boundary commands at defined synchronization points, then advance the epoch. Avoid arbitrary synchronous worker-to-worker calls that can deadlock.
- Ensure an entity is ticked by exactly one owner per tick epoch. Movement across a boundary is a transfer transaction: source stops ticking it, destination accepts it, then ownership changes once.
- Treat block entities, scheduled ticks, block events, entity lifecycle callbacks, and mod callbacks as separate compatibility surfaces; do not assume that block-level independence implies block-entity independence.

This is a staged path to parallelizing compact bases while retaining a safe fallback for tightly coupled machinery.

## Priority 5 — Measure the compact-base case and topology churn

Add a reproducible benchmark with:
- one dense, compact, continuously active base spanning many chunks;
- several workers available, so idle-worker time can be observed;
- a control scenario with similar work distributed among spatially separated bases;
- fixed entity/block/block-entity/tick workloads and warm-up periods;
- per-partition tick time, queue delay, worker utilization, cross-partition command volume, merge reasons, topology-transaction duration, and total server tick duration.

Add regression tests for:
- adjacent active chunks under chunk-granular configuration;
- compact connected bases that should remain split when no must-share-owner dependency exists;
- a deliberately cross-boundary operation that must route or force coalescing;
- merge/split during active unrelated region ticks;
- repeated merge/split cycles and transaction aborts;
- entity movement, scheduled ticks, block events, and storage-shard boundaries;
- stale-epoch tasks and delayed transition-inbox commands.

The existing benchmark scripts appear to emphasize independent/distant areas and may not isolate one compact hot region. Some use RCON and modify game state (gamerules, entities, or forceload state); do not run them against a live world without an explicit disposable-world/reset procedure.

## Preserve existing successful special handling

- **Sable:** retain the existing multithreaded spatial-index and deferred-block-change optimizations. Profile remaining bottlenecks independently; do not replace working special-case handling as part of this work.
- **Create chain conveyors:** the existing inbox/handoff path is a useful subsystem-specific example. It does not imply arbitrary Create contraptions are safe to split. Keep broad Create parallelism out of the first implementation until its state dependencies are mapped.
- **Existing region infrastructure:** do not rebuild the Region/Chunk/Worker architecture. Extend its ownership and topology publication guarantees incrementally.

## Topology-removal cost — measure before optimizing

The region split path appears to recompute connected components after section removals. If a large region loses many sections in one update, repeated traversals could make bulk unload/topology changes expensive. This is a complexity concern inferred from the implementation, not a measured bottleneck.

Instrument removal workloads at increasing region sizes. If repeated traversals are material, batch removals per affected region and recompute connectivity once after the batch, preserving the transactional quiescence/publication guarantees.

## Native-language compute — profile first

A Rust/C++ component may help isolated CPU-heavy algorithms operating on primitive snapshots. It is not a substitute for safe Minecraft state ownership. Do not port the scheduler/regionizer wholesale as a response to region over-merging. First profile, isolate a CPU-bound loop, measure end-to-end gains including marshaling/copy costs, retain a Java fallback, and verify deterministic results.

## Suggested implementation order

1. Specify the interaction/dependency contract and merge reasons; preserve conservative fallback for unknown mod behavior.
2. Implement or verify transactional topology changes: quiesce, drain, stage, validate, atomic publish, resume.
3. Audit every worker-side topology/shard reader and add epoch/stress tests.
4. Add compact-base benchmarks and measure how often/why regions are forced to coalesce.
5. Prototype bounded scheduling partitions and boundary handoffs for demonstrably local workloads.
6. Extend compatibility to selected mod subsystems only after explicit dependency analysis.
7. Consider native acceleration only for separately profiled CPU hotspots.

## Review checklist for maintainers

- [ ] Does proximity still force a merge when no shared mutable-state dependency exists?
- [ ] Is there exactly one authoritative owner for each mutable state unit per tick epoch?
- [ ] Are all topology changes staged and atomically published only after affected old-epoch work drains?
- [ ] Can any worker read a mutable topology map while it is being changed?
- [ ] Do stale tasks and delayed handoffs get rejected/rerouted safely?
- [ ] Can a compact base use multiple scheduling partitions without violating block/entity/mod callback semantics?
- [ ] Are merge reasons, cross-partition traffic, and topology transaction costs observable?
- [ ] Are Sable and existing Create special paths preserved unless measurements justify changes?
