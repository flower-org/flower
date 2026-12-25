# Apache Ignite 3 as a Flower backend

**Status — design idea.** Every Galera node applies every committed write. Adding
nodes [increases read capacity](https://mariadb.com/products/platform/high-availability-clustering/)
but does little for sustained write capacity. A busy Flower deployment writes on
every claim, checkpoint and release. If those writes saturate one node, adding
another full copy of the same work is unlikely to help.

Ignite 3 can distribute different partitions across different replica groups.
With six machines and three replicas per partition, a well-balanced workload of
single-partition writes would leave each machine applying about half the writes.
With three machines and three replicas, every machine still sees every write.
The opportunity depends on having more machines than replicas and keeping most
work local to a partition. Coordination costs could erase the gain.

**Galera stays primary.** Flower already implements and tests fencing and executor
recovery there. Applications can commit MariaDB business records and checkpoints
in one transaction. Moving only the workflow state would give up that shared
transaction and add a second database to operate. We have yet to demonstrate a
write bottleneck that warrants either cost.

**Scope — Ignite 3 only.** Checked against the 3.1.0 documentation. The links below
follow the published manuals. No part of this proposal has been tested on a
running Ignite 3 cluster. Relative links to Performance.md and flower-cluster
assume a [Poplavok checkout](https://github.com/flower-org/Poplavok) with its submodules.

## When to revisit

In the [second MariaDB quick run](../flower-cluster/docs/benchmark-raw.md), the server
used roughly 0.2–0.4 CPU cores on a busy host. This neither establishes a write
ceiling nor rules out an I/O bottleneck. Revisit Ignite 3 once repeated tests on
a quiet host show that database writes limit the required workload, and cheaper
fixes to acquisition contention, indexing, round trips and concurrency have been
tried. Test [preferred shards](../Performance.md#preferred-shards) on MariaDB
independently of any backend change.

## What must survive a failure?

Consider a Flow that records an order and then schedules fulfillment. If an executor
dies midway through a Step, another executor can resume from the last committed
checkpoint. If the order itself disappears, retrying the Step may be impossible.
The same problem arises if the order survives but the only record of pending
fulfillment disappears.

The deciding question is **what durable record tells us which work remains after
the entire cluster restarts?**

| Backend | Where state lives | Appropriate use |
| --- | --- | --- |
| MariaDB / Galera | Persistent tables with a memory buffer pool | Reference implementation for durable business records and Flow checkpoints |
| Ignite 3 `aipersist` | Disk-backed partitions with data cached in RAM | Candidate for durable workflows whose writes can be distributed across partitions |
| Ignite 3 `aimem` | Volatile tables in RAM | Disposable work or work that can be reconstructed from an independent durable source |

Ignite 3 selects storage through [storage profiles and distribution zones](https://ignite.apache.org/docs/ignite3/latest/administrators-guide/storage/engines/storage-engines).
A deployment can use different profiles for different tables. Keep the authoritative
Flow state, ownership and recovery information under compatible durability guarantees.

### Replication and consistency

Create an explicit [distribution zone](https://ignite.apache.org/docs/ignite3/latest/administrators-guide/storage/distribution-zones)
for Flow state, ownership, due work and executor sessions. The default zone has
only one replica per partition. Specify `REPLICAS 3` or `REPLICAS 5`, place replicas
in separate failure domains and retain the default strong consistency. Verify
the effective zone and storage profile of each table before accepting work.

Rule out `CONSISTENCY MODE 'HIGH AVAILABILITY'` for these tables. If a partition
loses its majority, that mode can treat the missing data as lost and resume
writes. Losing either a checkpoint or its ownership record could permit stale
work to run again. Stop affected operations until a safe majority is available.

### AIPERSIST — the first candidate for business workflows

[Persistent storage](https://ignite.apache.org/docs/ignite3/latest/administrators-guide/storage/engines/aipersist)
allows a hot working set to stay in RAM while retaining data on disk. The experiment
would ask whether adding nodes increases sustained checkpoint throughput enough to
justify the cost of replication, coordination and operating another database.

Check the exact Ignite 3 release and its [Raft configuration](https://ignite.apache.org/docs/ignite3/latest/administrators-guide/config/node-config).
The documented default for `raft.fsync` is `false`. An OS crash can then lose
acknowledged data. Enable log synchronization for the durable comparison and test
crash recovery. A clean restart alone cannot establish power-loss durability.

### AIMEM — a narrower use case

[Volatile storage](https://ignite.apache.org/docs/ignite3/latest/administrators-guide/storage/engines/aimem)
loses its table contents on full cluster shutdown. With three replicas on separate
machines, a single machine failure can leave a live majority. Replication still
cannot recover data once all copies are gone.

A suitable example is rebuilding a search index from durable records. After a total
loss we can enumerate the records again and safely repeat the writes. For an order
workflow, storing the order in MariaDB and the only pending Flow in AIMEM would
leave a recovery gap. One possible design is to commit an outbox entry with the
order, recreate missing work from that entry, and deduplicate effects by order ID.
That adds a recovery protocol whose cost belongs in the comparison.

## What an alternative implementation would need

Keep the Flower programming model. Start with one Flow type and implement the
smallest path through all four components before generalizing the backend.

| Component | Proposed Ignite 3 responsibilities |
| --- | --- |
| Flower Persistence | Store versioned Flow state, status and due time. Reject stale checkpoint versions and support resumption from the last committed state. |
| F-Locker | Claim an unowned Flow resource, advance its ownership generation and return the token. Check the token on every save, release and final delete. |
| Ephemra | Track executor sessions, heartbeats and expiry. Give every rejoining executor a fresh identity. Database server membership alone cannot establish executor liveness. |
| Flower Cluster | Find eligible Flows, reserve capacity, claim and resume them, and recover work after executor loss. Preserve the option to run creators and executors separately. |

Ignite 3 supports [explicit, serializable read-write transactions](https://ignite.apache.org/docs/ignite3/latest/developers-guide/transactions)
across its SQL and Table APIs. Pass the same transaction through every participating
operation. Where a business write and checkpoint must commit together, both need to
participate in that transaction. A separate MariaDB write will not join it automatically.
External side effects still need idempotency or a recovery protocol.

### Acquisition racing with cleanup

In MySQL, F-Locker's `tryLockLeaf` checks the executor lock with a locking read,
then claims the resource and increments its generation in one conditional
`UPDATE ... WHERE resource_id = ? AND lock_id IS NULL`. A zero-row result loses
the claim. On success the executor reads the Flow row `FOR UPDATE` and verifies
its FlowId and RUNNING status before commit. A foreign key ties the resource to
the lock, and cleanup releases resources and deletes the lock in one transaction.

For Ignite 3, test the following protocol using an immutable session identity
that is never reused. Keep the mutable heartbeat in a separate row so a routine
heartbeat write does not contend with every claim.

1. **Acquire.** In the same read-write transaction, read the session row by key,
   reject a missing session, check Flow eligibility and conditionally claim the
   resource. Advance the generation and return the token only after commit.
   Apply the same session check when creating an owned Flow.
2. **Clean up.** In one transaction, delete the session row first to conflict
   with claimants. Recheck the expiry decision against the heartbeat, rolling
   back if the session is still valid. Release all resources still owned by that
   session, advance their generations and remove its heartbeat before commit.
   Heartbeats update existing rows only.
3. **Verify both orders.** If acquisition commits first, cleanup must find and
   release the new claim. If cleanup commits first, a retried claimant must see
   the missing session and fail. Race a paused owner against reassignment and
   verify that its old token cannot save, release or delete the Flow.

This proposal relies on the session read holding its lock through transaction
completion. Verify that behavior with the actual Ignite 3 client, including
rollback and retry. A read-only snapshot outside the claim transaction would
leave the race open.

### What a lost claim costs

Under [Ignite 3's WAIT_DIE policy](https://ignite.apache.org/docs/ignite3/latest/developers-guide/transactions),
an older transaction can wait on a conflicting lock. A newer one is cancelled
and the operation retried with its original timestamp. A claimant can therefore
wait or retry before discovering another owner. Count final lost claims, lock
wait time, internal retries and application retries separately. If the client
hides retries, instrument the server or flag the count as unavailable. The
[2.32 losses per win](../flower-cluster/docs/benchmark-raw.md) observed
with MariaDB and shuffled pages are a comparison workload. Measure the actual
ratio on each backend.

### Flow identity and colocation

MariaDB gives each Flow a never-reused `AUTO_INCREMENT` resource key (`flow_key`)
and enforces uniqueness of the canonical `flow_id` with `uk_flow_id`. These serve
two purposes. Concurrent creators must agree on one Flow, and an old ownership
token must never match a new Flow after the original has been purged.

For Ignite 3, derive `shard = floorMod(hash(flow_id), shard_count)` from the
canonical FlowId. Specify the same byte encoding, hash function and fixed shard
count for all clients. Compute the shard inside the store on every write and
lookup. Accepting a caller-supplied shard would let the same FlowId appear under
two different keys. Changing the mapping requires a coordinated key migration.

Use `PRIMARY KEY (shard, flow_id)` and `COLOCATE BY (shard)` for the checkpoint,
resource and due-work tables in the same zone. Ignite 3 requires every
[colocation column](https://ignite.apache.org/docs/ignite3/latest/administrators-guide/colocation)
to be part of the primary key. The full FlowId distinguishes hash collisions.
Create the checkpoint with an insert that fails on a duplicate key, and create
the resource and any due entry in the same transaction. Two creators of the same
FlowId target the same key without a database-generated ID or a secondary unique
constraint.

After a purge the same primary key can recur. Give each new Flow an immutable
creation UUID generated by the application. Store it with the checkpoint and
resource, and include it in the ownership token alongside FlowId, executor session
and generation. Check it on every fenced write, including release and deletion.
Even if the same session acquires the replacement at the same generation, its
predecessor's token must fail.

A FlowId can be up to 1,024 ASCII characters. Carrying it through primary keys and
both indexes below increases index size and comparison cost relative to a numeric
key. Measure index footprint, memory use and lookup latency with typical and
maximum-length IDs.

### Cross-partition costs

The executor session read can still involve another partition. Two other paths
can reach every partition even with colocated Flow records.

| Operation | Proposed access path | What to measure |
| --- | --- | --- |
| Find due Flows | Maintain a due-work row transactionally for each runnable, unowned Flow. Index `(shard, flow_type, due_at, flow_id)`. Fetch a bounded, ordered range per shard and supported type up to the current time. Merge the earliest candidates across ranges and recheck eligibility on claim. | Verify partition pruning with query plans and runtime counters. Record partitions contacted, rows scanned per claim and p99 pickup latency as shard count grows. |
| Release an expired session | Index resources by `(owner_session, shard, flow_id)`. Find all rows for the expired session after deleting the session row, then release them and restore eligible due entries in the cleanup transaction. | An owner lookup can still reach every partition. Measure participants, lock duration, retries and time to resume work as the dead executor's holdings grow. |

Compare both paths against a single-partition control. A global due scan or a
large cleanup transaction could consume the capacity gained by distributing
writes. Splitting cleanup into batches would require a separate recovery design
that fences the dead session throughout partial cleanup.

## How to decide whether to proceed

1. **Prove identity and recovery first.** Race two creators of the same FlowId.
   Require exactly one committed creation, one checkpoint and one matching resource,
   with no partial writes from the loser. Purge and recreate the FlowId, then
   verify the old token cannot change the replacement even when the session and
   generation match. Race two claimants, stop an executor during acquisition,
   resume a stale owner, lose a database node during commit and restart the whole
   cluster. Check final versions, ownership, orphaned work and duplicate business
   effects. For AIMEM, demonstrate reconstruction from an empty cluster.
2. **Measure the transaction path.** Reproduce Flower's successful claims, lost
   attempts, checkpoint updates and releases without the executor. Sweep concurrency
   and match the observed ratio of losses to wins. Compare single-node MariaDB and
   Ignite 3 first, then Galera and replicated Ignite 3 on comparable hardware. Record
   replica count, synchronization settings and network topology. Report AIMEM
   separately because it offers a different recovery guarantee.
3. **Measure end to end.** Start with four executors and 2,000 simultaneously due
   Flows for continuity. Add staggered arrivals, short and long Steps, and skewed
   shards. Hold scheduling constant across backends before testing shard preferences.
   Repeat at several cluster sizes to see whether adding nodes actually helps.
4. **Report separate rates.** Count finished Flows/s, committed Flower Transitions/s
   and committed database transactions/s. Include failed claims per win, retries,
   p99 checkpoint and resume latency, CPU, memory, network traffic and recovery time.
   A MariaDB run on tmpfs can isolate some storage cost but cannot predict AIMEM
   throughput.

### Decision threshold

The proposed adoption threshold is **at least 1.5× Galera's sustained committed database transactions/s**
for AIPERSIST on six identical machines per backend, with three replicas per
Ignite 3 partition. Halving the average replica write load suggests an idealized
2× gain if applying writes dominates. A 1.5× target captures half the incremental
gain while allowing for distributed coordination. This proposal sets a minimum benefit
for taking on a second backend. Actual throughput remains unmeasured.

Use the same transaction boundaries, workload mix, hardware budget and durability
requirements. Verify acknowledged writes survive the same failure tests before
comparing rates. If the required failure coverage differs, change the replica
count and repeat the comparison. Use at least three alternating pairs and
compare median sustained rates with bounded backlog. Require a corresponding
increase in finished Flows/s without worse p99 checkpoint latency or recovery
time. Extra commits from retries or bookkeeping do not count toward the target.

Consider AIMEM only for workloads with an explicit, tested answer to total state loss.
