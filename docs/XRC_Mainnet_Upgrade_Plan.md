# XRC Mainnet Upgrade Plan (XDAGJ v1.0.0 Hard Fork)

> [English](XRC_Mainnet_Upgrade_Plan.md) | [中文](XRC_Mainnet_Upgrade_Plan_zh.md)

> This document gives the complete plan for deploying the XRC smart contract layer to the XDAGJ
> mainnet safely: the nature of the upgrade, activation height calculation, runbooks for each
> participant, monitoring and verification, contingency plans and acceptance criteria.
> Protocol details are in [XRC_Smart_Contracts.md](XRC_Smart_Contracts.md).

---

## 1. Nature of the upgrade

| Item | Conclusion |
|---|---|
| Upgrade type | **Consensus-layer hard fork** (activated by main-chain height) |
| Does it modify the block binary format | No. Only the reserved field type `0x0F` is used, but payload block semantics are added |
| Can old nodes keep following the main chain | **No**. After the activation height, old nodes cannot validate payload blocks and will reject main blocks containing XRC transactions |
| Does it create new coins | No. All contract value comes from the XDAG ledger, in a unit bit-for-bit identical to the ledger |
| Can it be rolled back unilaterally | Yes before activation; **no after activation** (contract state is already written to local databases, and a unilateral rollback would fork away from the network) |
| Minimum upgrade version | `v1.0.0` (the version this document corresponds to) |
| Network capability flag | `SMART_CONTRACT` (advertised during the handshake, to make unupgraded nodes easier to spot) |
| Gas model | User gas bids plus a deterministic base fee (floor 100, base-fee part burned); per-main-block aggregate gas limit |

**Conclusion: the whole network must complete the node upgrade before the activation height, otherwise unupgraded nodes will leave the main chain at the activation height.**

---

## 2. Consensus-critical parameters (must be identical across the whole network)

The following parameters enter the transaction validity/execution path; **any node with a different value will diverge in state**:

| Parameter | Mainnet value | Description |
|---|---:|---|
| `xrc.enabled` | `true` | Must be true in the activation release |
| `xrc.activationHeight` | Determined at release time (see §3) | Main chain height |
| `xrc.chainId` | `22596` | Replay protection |
| `xrc.abortHeight` | `-1` | **Must be -1 on mainnet**; only testnet may set it |
| EVM version | `byzantium+constantinople` | Code constant `XrcEngine.EVM_VERSION` |
| Block gas limit | `30,000,000` | Code constant, **not configurable**; aggregate over all contract transactions of a main block |
| Block gas target | `15,000,000` | Code constant; base fee is unchanged at the target |
| Initial base fee | `200` native units/gas | Code constant at activation (about 0.000978 XDAG per 21,000 gas) |
| Base fee change | `12.5%` per block (`1/8`) | Code constant |
| Min / max base fee | `100` / `10,000,000` native units/gas | Code constants; the floor prevents a zero-fee regime |
| Base-fee burn | 100% of the base-fee part | Code constant `BURN_BASE_FEE`; only the tip is paid to the miner |
| Payload gas surcharge | `28,288` gas per payload block | Code constant (`416` bytes × `68` gas/byte) |
| Per-transaction gas cap | `10,000,000` | Code constant, **not configurable** |
| Protocol payload cap | `64` blocks (26 KB) | Code constant, **not configurable** |
| Payload per main block | `256` chunks | Code constant; aggregate over all XRC transactions in one block |
| Payload per sender and block | `128` chunks | Code constant; one sender cannot fill a block with payload data |
| Storage deposit | `100,000` native units/byte | Refundable deposit for net new contract code/storage, held by the protocol |

`xrc.maxGasLimit` / `xrc.maxPayloadChunks` are **local policy** (wallet/API limits), and the code
clamps them to the protocol constants respectively; even if an operator configures them smaller, the
node still validates transactions against the protocol caps, so no consensus divergence arises. The
release configuration should still use `10000000` / `64` uniformly, to make operational comparison easier.

The gas market state (`baseFee`, per-height `baseFee/<height>` and `gasUsed/<height>`) is consensus
state stored in the `CONTRACT` database. The block gas usage and next base fee are mixed into the
state digest at block finish and restored on reorganization. Journals are retained for 256 main
blocks, receipts for 8,192 and gas-market/digest records for 1,024; archive nodes can set
`xrc.archive = true` to keep everything. Nodes should not rely on deeper journal-based rollback.

The wire-protocol version is bumped to **1** (hard-fork boundary). The signed handshake client id
also carries `+xrc.<chainId>.<activationHeight>`; a v1.0.0 node rejects peers whose version,
`SMART_CONTRACT` capability or fork identity does not match, so a node cannot silently sync blocks
it is unable to validate.

Fresh sync does not depend on a single peer staying online for payloads: nodes serve payload
blocks that are still buffered in the relay pool through their normal `BLOCKS_REPLY` stream, and a
payload chain whose transaction never reaches the main chain is reclaimed after 512 blocks.

The release must provide **checksummed configuration files** (for example `xdag-mainnet.conf.sha256`)
and publish them in the upgrade announcement. When a node starts, it is recommended to compare the
values above, returned by `xdag_xrcStatus`, in monitoring.

---

## 3. How the activation height is determined

XDAG main blocks have an average period of about **64 seconds** (`MAIN_CHAIN_PERIOD` corresponds to one
epoch). Therefore:

```
H = H_announce + ceil(announcement window in seconds / 64)
```

Recommended parameters:

| Phase | Window | Description |
|---|---:|---|
| Testnet activation | 3 days after announcement | Allows hotfixes |
| Mainnet code freeze (RC) | 7 days after announcement | Only security fixes accepted |
| Mainnet activation | **21~30 days** after announcement | Gives pools/exchanges enough time |

Example (main-chain height `H0 = 3,000,000` at announcement, 30-day window):

```
30 days = 2,592,000 seconds / 64 ≈ 40,500 main blocks
H = 3,000,000 + 40,500 = 3,040,500
```

Notes:

1. The height must be significantly later than the latest snapshot height (`snapshotHeight`), otherwise
   a new node starting from a snapshot cannot replay contract state. `H ≥ snapshotHeight + 50,000` is
   recommended. Note that the v1.0.0 snapshot tool **does not include** the `CONTRACT` database: do not
   use the old snapshot tool to make a network-wide snapshot after the activation height unless the
   `CONTRACT` directory is copied as well.
2. Once announced, the height **must not be changed**; if a postponement is needed, only a new hard fork
   height can be published, with secondary coordination completed before the original height.
3. Testnet can first set `activationHeight = 0` (already configured); the mainnet release configuration
   contains the final `H`.

---

## 4. Phased implementation plan

### 4.1 Phase 0: code freeze and security review (T-45d ~ T-30d)

- [ ] Freeze the consensus paths of `io.xdag.evm` / `io.xdag.xrc` / `BlockchainImpl`.
- [ ] Re-review the EVM version and the `FeeSchedule` constants (any change is a consensus change).
- [ ] Re-review `XrcEngine` determinism: no system time/random/file/network calls; `TIMESTAMP` comes from the block.
- [ ] Re-review the `unApplyBlock` rollback path and the `unApplyBlock` fee-symmetry fix.
- [ ] Static analysis/fuzzing: payload chain, envelope decoding, RLP address derivation, gas boundaries.
- [ ] Third-party audit (the EVM core comes from a mature ethereumJ fork, but the state layer and the integration layer still need auditing).

### 4.2 Phase 1: testnet (T-30d ~ T-14d)

The testnet configuration (`xdag-testnet.conf`) already enables `activationHeight = 0` by default.

Acceptance cases:

1. After upgrading, two or more testnet nodes (on different machines) have the same state digest;
2. Deploy an ERC-20 (6.4 KB, 16 payload blocks) and call `totalSupply` / `balanceOf`;
3. Build revert transactions and out-of-gas transactions, and confirm that the receipt fails and the state digest does not change;
4. Artificially create a main-chain reorg (disconnect the network and then reconnect), and confirm that contract state rolls back and can be re-executed;
5. Join an old-version node to the testnet and confirm that it stops following after the first XRC transaction (expected behaviour);
6. Start a snapshot node from a pre-activation height and confirm that the `CONTRACT` database is empty and that new transactions execute normally.

### 4.3 Phase 2: mainnet shadow rehearsal (T-14d ~ T-7d)

- Start a private chain in an isolated environment using a mainnet data snapshot, set `activationHeight`
  to the shadow height, replay real transactions and verify:
  - plain transfer behaviour matches mainnet;
  - contract transactions can execute;
  - the state digest is reproducible;
  - journal recovery logic is correct after a node restart (`recoverPendingJournals`).
- Record baselines: gasUsed for deploying a 6.4 KB contract, block propagation latency, growth of the
  `CONTRACT` database.

### 4.4 Phase 3: release candidate (T-7d)

Deliverables:

```
xdagj-1.0.0.jar (or release package)
xdag-mainnet.conf (xrc.enabled=true, activationHeight=H, chainId=22596)
xdag-mainnet.conf.sha256
SHA256SUMS (including jar and configuration)
upgrade notes and rollback notes
```

The release announcement must include: `H`, the estimated UTC time corresponding to `H`, the minimum
version, checksums, upgrade steps and monitoring metrics.

### 4.5 Phase 4: mainnet activation (T-0)

Execute the node runbook in §5. Once the activation height is reached, every main block produced by
miners executes XRC transactions; unupgraded nodes are rejected, which shows up as stalled
synchronisation (more `NO_PARENT` / `ERROR` log entries).

### 4.6 Phase 5: post-activation observation (T+0 ~ T+7d)

- Compare the state digest every 10 minutes (at least 3 independent nodes);
- Spot-check contract transaction receipts;
- Monitor `CONTRACT` database size, write latency and memory;
- Confirm that block production, synchronisation, transaction history and the explorer are normal;
- Keep pre-upgrade snapshots and database backups for at least 30 days.

---

## 5. Node operator runbook

### 5.1 Pre-upgrade checks (T-1d)

```bash
# 1. Record the current version and height
xdag --version
curl -s http://127.0.0.1:10001 -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":1,"method":"xdag_blockNumber","params":[]}'

# 2. Back up
systemctl stop xdag
tar czf xdag-backup-$(date +%F).tgz <storeDir>/rocksdb/xdagdb <rootDir>/wallet
```

### 5.2 Upgrade

```bash
# 3. Replace the binary/release package and verify
sha256sum -c SHA256SUMS

# 4. Update the configuration: confirm the following values (provided by the releaser)
#    xrc.enabled = true
#    xrc.activationHeight = <H>
#    xrc.chainId = 22596
#    xrc.maxGasLimit = 10000000
#    xrc.maxPayloadChunks = 64
#    xrc.abortHeight = -1

# 5. Start
systemctl start xdag
journalctl -u xdag -f
```

The startup log should contain:

```
XRC engine initialised: chainId=22596, activationHeight=<H>, evm=byzantium+constantinople,
stateDigest=0000...0000
XRC smart contracts ... (if disabled, the configuration is wrong)
```

If the `CONTRACT` database is created for the first time, `stateDigest` should be 64 zeros; if the
database already contains data (restart), the digest should keep its previous value.

### 5.3 Verification when the height is reached

```bash
# after height >= H
curl -s http://127.0.0.1:10001 -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":1,"method":"xdag_xrcStatus","params":[]}'
```

Confirm:

- `enabled = true`, `activationHeight = <H>`, `evmVersion = byzantium+constantinople`;
- `lastAppliedHeight` grows with the main chain;
- `stateDigest` matches the announced reference value/other nodes (all zeros before the first transaction).

### 5.4 Troubleshooting

| Symptom | Possible cause | Action |
|---|---|---|
| Log `XRC smart contracts are disabled` | Configuration not enabled/not replaced | Check `xrc.enabled` |
| `activationHeight=-1` | Configuration not updated | Check the release configuration |
| Receiving `NO_PARENT` where the parent block is a payload | Local version too old | Upgrade to v1.0.0+ |
| `stateDigest` differs from other nodes | Inconsistent configuration parameters / an unupgraded node has joined | Compare the §2 parameters; check peer versions |
| `baseFee` differs from other nodes | Different block gas usage / non-XRC node | Compare `xdag_gasPrice` and block heights |
| Contract transactions fail with "block gas limit exceeded" | Miner packed more gas than the block budget | Repack; monitor block gas usage |
| Many `rejected: insufficient balance` | Wallet not building transactions with the new fee | Upgrade the wallet/use `XrcService` |
| `CONTRACT` open failure at startup | Disk/permissions | Check storeDir permissions and disk space |

---

## 6. Miners and mining pools

1. **Upgrade deadline**: must be completed before `H`. A pool node (`enableGenerateBlock=true`) that has
   not upgraded will put XRC transactions received after `H` into the `NO_PARENT` queue, cannot pack
   them into main blocks, and wastes hash power on the old chain.
2. **The Stratum protocol is unchanged**, so mining hardware does not need upgrading; only the pool
   backend does.
3. **Main block production is unchanged**: XRC execution happens during main block application
   (`applyBlock`) and does not change the PoW computation.
4. **Revenue**: contract transaction fees still enter main blocks under the existing rules, and miner
   revenue grows with contract transaction volume.
5. **Gas-aware packing**: the block gas limit is `30,000,000`; pack contract transactions within the
   remaining budget and prefer higher `gasPrice` bids. Transactions that do not fit fail
   deterministically without a gas charge. Monitor `xdag_gasPrice.lastBlockGasUsed`.
6. **Admission and payload policy**: invalid XRC remarks (including forged `XRC1` memos) are rejected,
   XRC transactions must have zero ledger amounts, and unsigned payload blocks are buffered in memory
   only until a valid transaction references them. Miners should not expect payload blocks to be
   persisted before the transaction.
7. **Recommendation**: at main-chain height `H - 1000`, confirm that pool node versions,
   `xdag_xrcStatus` / `xdag_gasPrice` and peer connections are normal; arrange on-call staffing for
   the first 100 main blocks after `H`.

---

## 7. Wallets / exchanges / RPC integrators

### 7.1 Wallets

- Plain transfers: no changes needed.
- Contract deployment/calls:
  - Use `XrcService` (Java) or build them yourself following §3/§4/§6 of
    [XRC_Smart_Contracts.md](XRC_Smart_Contracts.md);
  - nonce = the account's current `txQuantity + 1`;
  - fee: there is no flat ledger fee; bid `gasPrice >= baseFee` and pay `gasUsed × gasPrice`;
  - contract address = `keccak256(rlp(sender, txNonce))[12:]` (note XDAG's nonce semantics, see spec §7);
  - amount unit = native units (1 XDAG = 2^32), see spec §5;
  - use `xdag_gasPrice` to obtain `baseFee` / `suggestedGasPrice` / the block gas limit.
- Transaction confirmation: submit the payload chain first (tail→head), then the transaction block;
  after it is referenced by a main block, query the execution result with `xdag_getXrcReceipt`.

### 7.2 Exchanges / custodians

- Upgrade the node and the RPC client;
- Do not treat "the transaction is on chain" as "the contract call succeeded": you must check the
  receipt's `success` field;
- A contract deposit address is an ordinary XDAG address (Base58); depositing to a contract address is
  equivalent to transferring to the contract, and whether the funds are credited is determined by the
  contract logic;
- Withdrawals still use ordinary XDAG transactions and are unaffected by XRC.

### 7.3 Explorers / data platforms

- New displays: payload blocks (magic `XDAGXRC1`), XRC transactions, contract creations, receipts, logs;
- Show contract addresses in Base58, and also provide the `0x` form for EVM tooling;
- It is recommended to index the receipt table (prefix `0x03`) of the `CONTRACT` database.

---

## 8. Activation day checklist

### T-30d
- [ ] Announce the upgrade height `H`, version, checksums and upgrade window
- [ ] Testnet completes all acceptance in §4.2
- [ ] Publish node/pool/wallet upgrade guides

### T-14d
- [ ] Count unupgraded nodes (missing `SMART_CONTRACT` capability)
- [ ] Shadow rehearsal completed with baselines recorded
- [ ] Exchanges/wallets confirm their upgrade plans

### T-7d
- [ ] Publish the RC and configuration checksums
- [ ] Announce `H` and the estimated time again
- [ ] Prepare the rollback package (v0.8.5 binary + pre-upgrade database backup)

### T-1d
- [ ] All core nodes/pools upgraded
- [ ] Monitoring dashboards ready (height, version, digest, error logs, CONTRACT database size)
- [ ] On-call schedule confirmed

### T-0 (height reached)
- [ ] Observe whether the first main block containing XRC transactions is accepted by the whole network
- [ ] Compare `stateDigest` on 3 or more nodes
- [ ] Verify that `xdag_getXrcReceipt` returns success
- [ ] Observe whether `NO_PARENT` / `ERROR` logs rise abnormally

### T+1h / T+1d / T+7d
- [ ] Digest stays consistent
- [ ] Contract transaction throughput/latency normal
- [ ] No order-of-magnitude rollback/reorg anomalies
- [ ] Publish the upgrade retrospective report

---

## 9. Monitoring and verification

### 9.1 Key metrics

| Metric | Source | Alert threshold |
|---|---|---|
| Node version / capability | Handshake information | A peer without `SMART_CONTRACT` appears after mainnet `H` |
| `xdag_xrcStatus.stateDigest` | RPC | Differs from other nodes |
| `xdag_gasPrice.baseFee` | RPC | Differs from other nodes |
| `lastBlockGasUsed` / block gas limit | RPC | Persistently above the target / frequent "block gas limit exceeded" failures |
| Difference between `lastAppliedHeight` and main-chain height | RPC | > 10 main blocks |
| `CONTRACT` database size/write latency | System monitoring | Sudden growth or write latency > 500ms |
| XRC failure rate (receipt.success=false) | Receipt sampling/indexing | Persistently > 30% |
| `NO_PARENT` / `ERROR` logs | Logs | Persistently rising after activation |

### 9.2 State digest comparison script (example)

```bash
for url in http://node1:10001 http://node2:10001 http://node3:10001; do
  curl -s "$url" -H 'Content-Type: application/json' \
    -d '{"jsonrpc":"2.0","id":1,"method":"xdag_xrcStatus","params":[]}' \
  | jq -r '.result.stateDigest + "  " + (.result.lastAppliedHeight|tostring) + "  " + "'"$url"'"'
done | sort
```

Base-fee comparison:

```bash
for url in http://node1:10001 http://node2:10001 http://node3:10001; do
  curl -s "$url" -H 'Content-Type: application/json' \
    -d '{"jsonrpc":"2.0","id":1,"method":"xdag_gasPrice","params":[]}' \
  | jq -r '(.result.baseFee|tostring) + "  " + (.result.blockGasLimit|tostring) + "  " + "'"$url"'"'
done | sort
```

All lines should be completely identical except for the URL. If a divergence is found:

1. Immediately stop the node from producing blocks/serving RPC;
2. Compare the §2 consensus parameters and the binary checksums;
3. Restore from a backup at the most recent consistent height and replay blocks;
4. If recovery is impossible, preserve the scene (database, logs) and report it.

---

## 10. Rollback and contingency

### 10.1 Before activation (`height < H`)

- You can revert to v0.8.5 at any time: set `xrc.enabled=false` or use the old binary directly;
- The old database has no `CONTRACT` database, so reverting has no side effects.

### 10.2 After activation (`height >= H`)

- **A single-node rollback is forbidden**: contract state is already written to the local database, and
  a rollback would make the node's state diverge from the network;
- Correct approach:
  1. If what was found is an **implementation bug but the consensus rules are acceptable**: publish a
     fixed version and coordinate a new hard fork height;
  2. If what was found is a **security vulnerability**: freeze contract-related RPC (without stopping
     block production), publish an emergency patch, and let the community decide whether to apply a
     state correction at a new `activationHeight + Δ`;
  3. `xrc.abortHeight` **is not a rollback tool**: it only makes the node that sets it stop executing
     contracts, causing divergence from other nodes. The mainnet configuration must keep `-1`; only
     testnet uses it with explicit coordination.
- Database recovery: the `CONTRACT` database can be restored from a backup and then the blocks after
  the activation height replayed; the `ADDRESS` and `BLOCK` databases must be restored at the same
  time, otherwise the journal pre-images and the balances will be inconsistent.

### 10.3 Compatibility issues found after release

- Old nodes being unable to follow the new chain is **expected behaviour**, not a failure;
- If many nodes have not upgraded, the activation height should be postponed (publish a new `H'`)
  rather than rolling back upgraded nodes.

---

## 11. Compatibility matrix

| Component | v0.8.5 (old) | v1.0.0 (new) |
|---|---|---|
| Block sync (before activation) | ✅ | ✅ |
| Block sync (after activation) | ❌ stops at `H-1` | ✅ |
| Plain transfers | ✅ | ✅ |
| XRC deploy/call | ❌ | ✅ |
| Existing `xdag_*` RPC methods | ✅ | ✅ |
| RPC `xdag_xrc*` / `xdag_*Contract*` | ❌ (method not found) | ✅ |
| CLI `xrc` | ❌ | ✅ |
| Snapshot nodes | ✅ | ✅ (activation height > snapshot height) |
| Transaction history/Explorer | ✅ | ✅ (must upgrade to display contracts) |

---

## 12. Acceptance criteria

The mainnet upgrade is considered successful if and only if:

1. **10,000 consecutive main blocks** after `H` are produced and synchronised normally by upgraded nodes;
2. The `stateDigest` of ≥ 3 independent operators is completely identical at every sampling point;
3. At least **100 real contract transactions** (deploy + call) are completed, with a receipt success rate
   in line with expectations;
4. After a main-chain reorg (if one occurs), contract state rolls back correctly and can be re-executed;
5. There is no XRC-caused main-chain stall, ledger balance anomaly or state divergence;
6. Exchange/wallet contract transaction queries and crediting work normally.

---

## 13. Mainnet configuration template

```hocon
# ---- XRC smart contracts (consensus critical, do not tune) ----
xrc.enabled = true
xrc.activationHeight = <H>       # see §3; set and announce at release time
xrc.chainId = 22596
xrc.maxGasLimit = 10000000
xrc.maxPayloadChunks = 64
xrc.abortHeight = -1
```

Testnet / devnet:

```hocon
xrc.enabled = true
xrc.activationHeight = 0
xrc.chainId = 22597   # testnet; devnet uses 22598
xrc.maxGasLimit = 10000000
xrc.maxPayloadChunks = 64
xrc.abortHeight = -1
```

---

## 14. Contacts and responsibilities

- Protocol questions: XDAGJ developers (xdagj@xdag.io)
- Security vulnerabilities: do not discuss them publicly; email the address above privately
- Upgrade coordination: mining pool, exchange and explorer operators jointly confirm the §8 checklist
