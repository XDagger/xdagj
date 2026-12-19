# XRC Smart Contract Specification (XDAGJ v1.0.0)

> [English](XRC_Smart_Contracts.md) | [中文](XRC_Smart_Contracts_zh.md)

> XRC = **XDAG Request Contract**. It is the deterministic EVM smart contract layer that XDAGJ
> introduces while keeping the 512-byte block format and the PoW/DAG consensus unchanged. This
> document describes the protocol format, execution semantics, state model, RPC/CLI interfaces and limitations.

- Code location: `io.xdag.xrc` (contract layer), `io.xdag.evm` (EVM core), `io.xdag.config.spec.XrcSpec` (configuration)
- Unit/integration tests: `src/test/java/io/xdag/xrc`, `src/test/java/io/xdag/evm`
- State database: RocksDB `CONTRACT` (alongside the block, address and transaction history databases)

---

## 1. Design goals and constraints

XDAGJ blocks are **fixed at 512 bytes / 16 fields of 32 bytes**, and the field types are described by
the 16 4-bit nibbles in the block header. Therefore, unlike Ethereum, a transaction cannot carry
calldata of arbitrary length. The design goals of XRC:

1. **Do not change the existing block binary format**: the new field type only uses the long-reserved
   `XDAG_FIELD_RESERVE6 (0x0F)`, which old nodes ignore when parsing.
2. **Deterministic execution**: all nodes must reach exactly the same state for the same contract
   transaction; execution must not depend on local time, the network, random numbers or gas price.
3. **Rollback-capable**: XDAG is a DAG + PoW main chain, and the main chain may reorganise (reorg).
   Contract state must unwind precisely with `unWindMain`.
4. **Reuse XDAG's account and signature model**: no new signature algorithm is introduced; a contract
   transaction is still a valid XDAG account transaction, and the XDAG block signature authorises the transaction.
5. **Exact value units**: no floating-point/decimal conversion, so balance precision is never lost.

---

## 2. Overall structure

```
                        ┌────────────────────────────┐
                        │  Main Block (PoW, 512B)    │
                        │  refs: … txBlock …         │
                        └─────────────┬──────────────┘
                                      │ applyBlock()
                                      ▼
                        ┌────────────────────────────┐
                        │  XRC Transaction Block     │  ← normal account transaction block (1 INPUT + 1 change OUTPUT)
                        │  REMARK = XRC1 | op | hash │
                        │  refs: payload head        │
                        └─────────────┬──────────────┘
                                      │ chained reference
                                      ▼
      ┌──────────────┐   next   ┌──────────────┐   next   ┌──────────────┐
      │ payload #0   │ ───────► │ payload #1   │ ───────► │ payload #N   │
      │ 416B payload │          │ 416B payload │          │ 416B payload │
      └──────────────┘          └──────────────┘          └──────────────┘
                                      │
                                      ▼
                        ┌────────────────────────────┐
                        │  XrcEngine (deterministic) │
                        │  EVM + contract state       │
                        └────────────────────────────┘
```

- **Transaction block**: an ordinary XDAG account-model transaction (`XDAG_FIELD_INPUT` + nonce); the
  input amount is only used to pay the fee, while the transfer/call value lives in the envelope and is
  moved by the EVM during execution, so that the amount is rolled back together on revert.
- **Payload blocks**: they carry the signed contract envelope (init code / calldata) and are chained
  together through zero-amount block references. The transaction block only needs to reference the
  chain head, so contract size is not limited by the block's 16 fields.
- **State**: contract accounts (nonce + code), 32-byte storage slots, receipts (with logs) and
  per-transaction undo journals are all stored in a separate `CONTRACT` RocksDB; balances still live
  in the native XDAG `ADDRESS` database.

---

## 3. Envelope (XrcEnvelope)

The envelope is the single authoritative description of a contract operation, encoded as a fixed-size
big-endian header followed by variable-length data:

| Offset | Length | Field | Description |
|---:|---:|---|---|
| 0 | 1 | version | Fixed `1` |
| 1 | 1 | op | `1 = CREATE`, `2 = CALL` |
| 2 | 2 | chainId | Mainnet `22596` / testnet `22597` / devnet `22598` |
| 4 | 8 | nonce | Must equal the transaction block's `XDAG_FIELD_TRANSACTION_NONCE` |
| 12 | 8 | gasLimit | Computation budget, `21,000 ~ 10,000,000` |
| 20 | 8 | gasPrice | Bid in native units per gas; must be positive and at least the base fee of the including block |
| 28 | 8 | value | XDAG transferred with the call, unit see §5 |
| 36 | 20 | sender | Must equal the 20-byte form of the transaction block's INPUT address |
| 56 | 20 | to | Target contract for CALL; must be all zeros for CREATE |
| 76 | 4 | dataLen | Length of `data` |
| 80 | n | data | CREATE: init code; CALL: ABI calldata |

- `envelopeHash = keccak256(envelopeBytes)`
- Maximum envelope length: `64 × 416 = 26,624` bytes (including the 80-byte header), i.e. a single
  transaction can carry at most about 26 KB of init code / calldata.
- The envelope itself is **not signed separately**. The chain of trust is as follows:

  1. The transaction block's `REMARK` field stores the first 24 bytes of `envelopeHash`;
  2. The XDAG block signature covers the whole block body (including `REMARK`);
  3. The block's INPUT address must equal the envelope `sender`, and XDAG's `verifyBlockSignature`
     proves that the signer holds the private key for that address;
  4. The raw 512 bytes of the payload blocks participate in the block hash, and the transaction block
     anchors them into the DAG through block references.

  Therefore tampering with the payload changes the envelope hash and breaks the `REMARK` commitment;
  substituting the sender breaks the correspondence between the INPUT address and the signer.

## 4. REMARK submission format

The `REMARK` (32 bytes) of a transaction block has the following format:

| Offset | Length | Content |
|---:|---:|---|
| 0 | 4 | ASCII `XRC1` |
| 4 | 1 | Envelope version (1) |
| 5 | 1 | op (1=CREATE, 2=CALL) |
| 6 | 2 | Number of blocks in the payload chain (big-endian) |
| 8 | 24 | `envelopeHash[0..24]` |

A REMARK that does not start with `XRC1` is an ordinary XDAG remark and is ignored by the XRC layer.

## 5. Value units and gas

### 5.1 Value units

The native balance of the XDAG ledger is a **fixed-point number**: whole XDAG shifted left by 32 bits,
with the low 32 bits being the binary fraction. All EVM values in XRC (`msg.value`, `BALANCE`,
`CALL{value:}`, `SELFDESTRUCT`) use the same unit:

```
1 XDAG = 2^32 = 4,294,967,296 value units
```

This makes contract balances and ledger balances **bit-for-bit identical**, with no decimal conversion
error. `valueNative` / `balanceNative` in RPC are the decimal strings of that unit. The `decimals` of
tokens such as ERC-20 are defined by the contract itself and are unrelated to the XDAG value unit.

### 5.2 Gas market

XRC has **no legacy minimum gas fee** and users bid `gasPrice` freely, but the protocol enforces a
base-fee floor of 100 native units/gas. A contract transaction pays `gasUsed × gasPrice`; the base-fee
part is burned and only the tip above the base fee is paid to the main block miner. The base fee is
fixed for one main block and adjusted from the aggregate gas used by that block.

Protocol constants (code constants, not configurable):

| Constant | Value | Meaning |
|---|---:|---|
| `BLOCK_GAS_LIMIT` | 30,000,000 | aggregate gas limit of all contract transactions in one main block |
| `BLOCK_GAS_TARGET` | 15,000,000 | target usage (50%); the base fee is unchanged at the target |
| `INITIAL_BASE_FEE` | 200 native units/gas | base fee at activation (about 0.000978 XDAG per 21,000 gas) |
| `MIN_BASE_FEE` | 100 native units/gas | floor that prevents the market from decaying to zero |
| `MAX_BASE_FEE` | 10,000,000 | protocol ceiling |
| `BASE_FEE_CHANGE_DENOMINATOR` | 8 | the base fee changes by at most 12.5% per block |
| `MAX_GAS_PRICE` | 1,000,000,000 | maximum bid per gas |
| `PAYLOAD_GAS_PER_BYTE` | 68 gas/byte | payload data is priced like non-zero calldata |
| `PAYLOAD_BLOCK_GAS` | 28,288 gas per payload block | 416 payload bytes × 68 gas |
| `DEFAULT_MAX_GAS_LIMIT` | 10,000,000 | per-transaction gas limit |

Base fee adjustment (per main block, after all contract transactions have been applied):

```
target = 15,000,000
if gasUsed == target: next = baseFee
if gasUsed > target:  next = baseFee + max(1, baseFee * (gasUsed - target) / target / 8)
if gasUsed < target:  next = baseFee - max(1, baseFee * (target - gasUsed) / target / 8)
next = clamp(next, MIN_BASE_FEE, 10,000,000)
```

The base fee used by block `H` is fixed when the block starts and persisted with the gas usage of
the block. A main-chain reorganization restores the preceding value. The base-fee part of every
payment is burned; only the tip above the base fee is paid to the miner (EIP-1559 style). A block
without a coinbase burns the whole fee.

Inclusion and settlement rules:

- the transaction must be fully admitted: a valid payload chain, envelope hash, version, chain ID,
  sender and nonce; an invalid XRC remark is rejected and cannot fall back to a free ledger transfer;
- all ledger INPUT/OUTPUT amounts must be zero; contract value is carried only by the envelope and is
  rolled back with the EVM frame on failure;
- `gasPrice` must be positive and at least the base fee of the main block that applies the
  transaction;
- the transaction gas limit must fit into the remaining aggregate block gas budget; the sum of the
  gas used by all contract transactions of a main block must not exceed 30,000,000;
- the intrinsic cost is the EVM base cost (21,000 for a call, 53,000 for a create) plus the 80-byte
  envelope header (4/68 gas per byte), calldata (4 gas per zero byte, 68 gas per non-zero byte),
  payload bytes at 68 gas/byte, and top-level calldata memory expansion; the gas limit must cover it;
- at execution start the sender must hold `value + gasLimit × gasPrice`; the executor escrows the
  maximum gas cost and refunds the unused gas at the bid price. Of the consumed
  `gasUsed × gasPrice`, the base-fee part is burned and the tip is paid to the main block coinbase;
- on revert or out-of-gas the contract state and value transfer are rolled back, but the consumed
  gas is still paid (Ethereum semantics);
- a bid below the base fee, an aggregate block-gas overflow, an insufficient intrinsic gas limit or
  an insufficient balance makes the transaction fail without a gas charge (the miner included a
  transaction that could not be executed);
- unused gas is refunded at the bid price; the base-fee part of the consumed gas is burned;
- plain XDAG transfers keep the flat legacy ledger fee of 0.1 XDAG and are not part of the gas
  market.

Fee examples at a base fee of 200 native units per gas (ignoring the ±12.5% adjustment):

| Gas used | Fee in native units | Fee in XDAG |
|---:|---:|---:|
| 21,000 | 4,200,000 | 0.000978 |
| 200,000 | 40,000,000 | 0.00931 |
| 1,000,000 | 200,000,000 | 0.0466 |
| 10,000,000 | 2,000,000,000 | 0.4657 |

## 6. Payload block format

Field layout (512 bytes):

| Field | Content |
|---:|---|
| 0 | Header: `"XDAGXRC1"`(8) + type mask(8, LE) + timestamp(8, LE) + metadata(8) |
| 1..13 | 416-byte payload |
| 14 | Reference to the successor payload block (`XDAG_FIELD_OUT`, amount 0); empty at the chain tail |
| 15 | Unused (all zeros, `XDAG_FIELD_NONCE`) |

Metadata, 8 bytes: `version(1) | op(1) | chunkIndex(2, BE) | chunkCount(2, BE) | reserved(2)`.

Type mask: field 0 = network header type (mainnet `0x01`, testnet/devnet `0x08`), fields 1..13 = `0x0F`
(`XDAG_FIELD_RESERVE6`), field 14 = `0x03` (when a successor exists) or `0x0F`, field 15 = `0x00`.

**Timestamps must decrease strictly**: XDAG block validation requires a referenced block's time to be
earlier than that of the referrer, so the chain head has the largest timestamp and each subsequent
block along the chain is 1 less. Chain head timestamp = transaction block timestamp − 1.

**Synchronisation**: payload blocks are kept in a bounded in-memory pool and are **not** written to
`BlockStore` or relayed until a valid transaction references the chain. Buffered payloads are served
to peers by hash; on transaction connection the chain is promoted to the block store. This prevents
unsigned data from occupying persistent storage or relay bandwidth for free. The transaction block
references the chain head; other nodes that discover the missing parent while syncing the transaction
pull the chain through the standard `NO_PARENT` flow.

## 7. Contract address

```
contractAddress20 = keccak256(rlp([sender20, txNonce]))[12:]
```

- Uses the same RLP rules as Ethereum `CREATE`, which makes tooling reuse easy.
- **Note the nonce semantics**: XDAG increments the account nonce to the transaction nonce before
  executing the transaction, so the transaction block nonce itself is used here (the first transaction
  has `nonce = 1`), rather than Ethereum's "nonce before sending". For example,
  `sender = 0x6ac7...dbf0, txNonce = 0` yields `0xcd234a47...cd8d` (consistent with the known Ethereum
  vector); XRC's first contract deployment uses `txNonce = 1`, and the address corresponds to the result
  of that vector with nonce=1.
- `CREATE2` uses the standard `keccak256(0xff ++ sender ++ salt ++ keccak256(initCode))[12:]`.
- External representation: a contract address is a 20-byte XDAG address using the same Base58Check
  encoding as ordinary addresses; RPC/CLI also accept the `0x` hexadecimal 20-byte form.

### 7.1 Address scheme and ecrecover

- XDAG account addresses are 20-byte `sha256hash160(compressed public key)` values, displayed in
  Base58Check. They are not Ethereum keccak addresses.
- Contract addresses use the Ethereum `CREATE`/`CREATE2` rules above, so the same 20-byte space
  hosts both XDAG account addresses and keccak-derived contract addresses.
- The `ecrecover` precompile (`0x01`) follows Ethereum: it returns
  `keccak256(uncompressed public key)[12:]`, requires the upper 31 bytes of `v` to be zero and
  accepts only `v = 27/28`; otherwise it returns empty data. It therefore does **not** return the
  XDAG account address. Contracts must not use `ecrecover` to authorize XDAG accounts: the XDAG
  block signature is the authorization layer.
- `msg.sender`, `tx.origin` and `address` values are the 20-byte addresses carried by the
  envelope, so they are XDAG account/contract addresses as described here.

## 8. Execution semantics

1. The transaction block is referenced by a main block (directly or indirectly through a link block),
   and `BlockchainImpl.applyBlock` completes: INPUT deduction, OUTPUT crediting, nonce update and the
   `BI_APPLIED` flag.
2. `XrcEngine.apply(txBlock, mainBlock, blockContext)` is then called:
   - main block height `< activationHeight` → not executed (handled as an ordinary XDAG transfer);
   - parse the REMARK, rebuild the payload chain, validate hash/version/chain ID/sender/nonce/gas cap;
   - check the gas bid against the block base fee and the transaction gas limit against the remaining
     aggregate block gas budget;
   - execute the EVM with `XrcRepository` (a journaling implementation of the EVM `Repository`):
     - `CREATE`: execute the init code and store the returned runtime code in the contract account;
     - `CALL`: load the target code and execute it, supporting internal CALL/CREATE/DELEGATECALL/CREATE2;
   - success: persist contract state, storage, the EVM balance delta (including the gas fee paid to
     the main block coinbase) and the undo journal together, write the receipt, update the state digest;
   - failure (revert / out-of-gas): write no contract state, but persist the consumed gas payment and
     a failed receipt; an ineligible transaction (bid below the base fee, block gas overflow,
     intrinsic-cost or balance failure) fails without a gas charge.
3. Main chain reorg: `unApplyBlock` calls `XrcEngine.revert(txBlock)` for applied XRC transactions.
   For a transaction with state changes it restores the pre-image of every modified key, the
   balances and the state digest in reverse journal order, and deletes the receipt. A failed
   transaction with no state change only deletes its receipt; other blocks carry no journal and
   are ignored.
4. Idempotency: the same transaction block is executed only once on a main chain (guarded by
   `BI_MAIN_REF`); after a reorg, re-applying it executes it again.

### 8.1 State layout (`CONTRACT` database)

| Prefix | Key | Value |
|---|---|---|
| `0x01` | `addr20` | `nonce(8) + codeLen + code` |
| `0x02` | `addr20 + slot32` | 32-byte storage value |
| `0x03` | `txHash32` | receipt (success/failure, gasUsed, gasPrice, feePaid, feeBurned, minerFee, returnData, logs, error) |
| `0x04` | `txHash32` | undo journal (pre-image of every modified key + balance pre-image + old and new state digest) |
| `0x06` | `height + txHash32` | journal height index, used to prune beyond the 256-block reorg window |
| `0x07` | `height + txHash32` | receipt height index, used to prune receipts after 8,192 main blocks |
| `0x05` | name | metadata such as `stateDigest` / `lastHeight` / `currentBaseFee` / `baseFee/<height>` / `gasUsed/<height>` / `gasDigest/<height>` / `storageDepositPool` |
| `0x08` | `head32` | promoted payload chain: transaction hash, chunk count, registration height and reference count (removed once applied) |

Contract balances are not in this database: all balances are read and written through `AddressStore` in
**raw native units** (`getBalanceRaw` / `setBalanceRaw`), sharing the same balances as the XDAG ledger.

### 8.2 State digest

After every successful transaction:

```
newDigest = sha256(oldDigest || txHash
    || sorted(keyLen || key || valueLen || value) ...          # contract state
    || "balance" || count(4) || sorted(addrLen || addr || valueLen || value) ...  # balance deltas
    || "receipt" || receiptLen(4) || receipt)                 # receipt incl. return data and logs
```

Every section is length-prefixed (a deleted key uses `valueLen = -1`) so two different states
cannot share a digest. Balance deltas and receipts are mixed in on purpose: the digest must change
when two nodes have identical accounts/storage but different balances or receipts.

At main-block finish the gas-market result is appended as well:

```
newDigest = sha256(oldDigest || "gas" || height(8) || gasUsed(8) || baseFee(8) || nextBaseFee(8))
```

The initial digest is 32 zero bytes. It is not the state root in the block header and does not
participate in PoW consensus, but it serves as a **cross-node consistency audit** (returned by
`xdag_xrcStatus`) and is restored exactly during a reorg. A full Merkle-Patricia state root is a work
item for a later version.

### 8.3 Execution environment

| EVM environment variable | Value |
|---|---|
| `NUMBER` | Outer main block height |
| `TIMESTAMP` | Outer main block time (converted to Unix seconds) |
| `COINBASE` | Outer main block coinbase address (20 bytes) |
| `DIFFICULTY` | Outer main block difficulty (truncated to 127 bits) |
| `GASLIMIT` | Aggregate main-block gas limit (`30,000,000`) |
| `CHAINID` (if supported) | `xrc.chainId` |
| `BLOCKHASH` | Queried by main chain height; out of range returns 0 |

The EVM specification is fixed to **Byzantium + Constantinople extensions** (`CREATE2`, `SHL/SHR/SAR`,
EIP-1283 net metering), declared as constants in `XrcEngine.EVM_VERSION`. Any change must go through a
protocol upgrade.

### 8.4 Admission and fail-stop

Before a transaction can enter the chain, the node checks:

1. the remark/envelope version, operation, hash commitment, chain id and payload size;
2. `gasLimit >= intrinsicGas(envelope, chunkCount)` and `gasLimit <= 10,000,000`;
3. envelope sender == the single INPUT address and envelope nonce == the transaction nonce;
4. the block's own signatures cover the account input, checked before the `NO_PARENT` path so
   unsigned junk is rejected instead of triggering a `GET_BLOCK`;
5. sender balance >= `value + gasLimit * gasPrice`, and `gasPrice >= baseFee` at execution.

Payload blocks are not written to the block store while they arrive; they stay in the bounded
payload pool and are persisted when a valid transaction references the chain. Promotion is atomic:
all chunks must be available before any are written, and the transaction block is not stored unless
its complete chain was persisted. The pool is bounded in blocks, bytes and pins, gives every peer a
quota, and pins chains referenced by a transaction the node already knows for 60 seconds. One main
block may include at most 256 payload chunks and a single sender at most 128 chunks. Promoted chains
are tracked until their transaction is applied; a chain whose transaction block is no longer
available is reclaimed together with its payload blocks after 512 blocks, while a chain whose
transaction is still stored stops being tracked but keeps its data.

If contract state can no longer be trusted (a missing undo journal for a successful or fee-paying
transaction, a missing gas digest, an unrecoverable journal, missing payload data at apply time, a
missing referenced block during apply, or a failed rollback/commit), the engine writes a persistent
`stateCorrupted` marker, rejects block import, stops block production, disables the XRC RPC methods,
and refuses to start again until the node is resynced from a clean snapshot. Ordinary blocks, payload
blocks and failed transactions that made no state change carry no journal and are ignored during
unwind.

### 8.5 State growth, storage deposits and archive mode

Contract state is paid for when it is created: a transaction is charged a refundable deposit of
`100,000` native units per net new byte of code or storage (32 bytes per new slot), and the same
amount is refunded when a slot is cleared or code shrinks. Deposits are held by the protocol under
the `storageDepositPool` metadata key. The charge is capped by the balance that remains after the
gas payment, so it can never make an already executed transaction fail.

Retention on a non-archive node: receipts for 8,192 main blocks, undo journals for the 256-block
reorg window, gas-market records and state digests for 1,024 blocks. `xrc.archive = true` disables
all pruning for archive and explorer nodes.

## 9. Activation and compatibility

- Configuration items (`xdag-*.conf`):

```hocon
xrc.enabled = true
xrc.activationHeight = 3500000   # main chain height; -1 means never activate
xrc.chainId = 22596
xrc.maxGasLimit = 10000000
xrc.maxPayloadChunks = 64
xrc.abortHeight = -1             # testnet emergency brake only
xrc.archive = false              # keep all history (archive/explorer nodes)
```

The protocol hard caps are code constants: a per-transaction gas cap of `10,000,000`, an aggregate
main-block gas limit of `30,000,000`, a payload chain of at most `64` blocks (26 KB), and the base-fee
parameters described in §5.2. `xrc.maxGasLimit` / `xrc.maxPayloadChunks` only affect how this node's
wallet/API builds and estimates; validation always uses the protocol caps, so an operator lowering
these two values cannot cause a consensus divergence.

- Contracts execute when the main block height `height >= activationHeight`; before that, everything is
  handled as a plain transfer.
- `XrcService` checks `nextMainHeight >= activationHeight` before building a transaction, to avoid
  publishing XRC transactions before activation.
- Old nodes (without XRC) cannot validate payload blocks (they have no defensive handling for
  "unsigned blocks") and will reject main blocks containing XRC transactions after the activation
  height. This is an **intentional hard fork boundary**: all miners/nodes must upgrade before the
  activation height, otherwise they stop on the old chain. See
  [XRC_Mainnet_Upgrade_Plan](XRC_Mainnet_Upgrade_Plan.md).
- Snapshot boot: a snapshot package contains the `BLOCKS`, `ADDRESS` and `CONTRACT` directories
  plus a `manifest.properties` written last. Startup refuses a partial snapshot (no manifest), a
  snapshot whose height differs from the configured snapshot height, and a `CONTRACT` database
  whose `lastHeight` differs from the snapshot height. The snapshot height is persisted in the
  INDEX database, so later starts are checked against persisted state, not only against the
  configuration.
- Network capability negotiation: nodes with XRC enabled additionally advertise the `SMART_CONTRACT`
  capability during the handshake, which makes it easy for monitoring and operations to identify nodes
  that have not been upgraded.

## 10. RPC interfaces

All interfaces are JSON-RPC 2.0 POST with the method prefix `xdag_`.

| Method | Parameters | Description |
|---|---|---|
| `xdag_xrcStatus` | – | Activation height, chainId, EVM version, base fee, block gas limit/target, last block gas used, payload cap, state digest |
| `xdag_gasPrice` | – | Current base fee, suggested gas price, minimum base fee, burn flag, block gas limit/target, last block gas used |
| `xdag_getContractCode` | `address` | Deployed bytecode (hex) |
| `xdag_getContractStorage` | `address`, `slot`, `[blockTag]` | Storage slot value (32-byte hex) |
| `xdag_getContractAccount` | `address`, `[blockTag]` | nonce, codeSize, exists, balance in native units |
| `xdag_callContract` | `from`, `to`, `data`, `gas`, `value`, `[blockTag]` | Read-only call (like `eth_call`), not persisted |
| `xdag_getXrcReceipt` | `txHash` | receipt: success, gasUsed, gasPrice, feePaid, feeBurned, minerFee, returnData, logs, error |
| `xdag_estimateContractGas` | `from`, `to`, `data`, `value` | Gas estimation (includes 12.5% + 5000 margin) |
| `xdag_personal_deployContract` | `initCodeHex`, `gas`, `gasPrice`, `value` | Deploy with the node's default wallet (returns `[txAddress, contractAddress, txHashHex]`) |
| `xdag_personal_callContract` | `address`, `dataHex`, `gas`, `gasPrice`, `value` | Call with the node's default wallet (returns `[txAddress, contractAddress, txHashHex]`) |

`address` accepts Base58Check or `0x` + 40 hex; `txHash` accepts `0x` + 64 hex or 32-byte Base58.
`blockTag` accepts `latest`, `pending`, `safe`, `finalized` or the current head height. XDAGJ keeps a
single committed state; a historical height returns an explicit error rather than head state.

### 10.1 Operator security

The RPC server refuses to bind a non-loopback address unless TLS is enabled **and** a bearer token is
configured. Rate limits apply per source address, wallet-signing methods (`xdag_personal_*`) have a
tighter budget (`rpc.rateLimit.personalPerSecond`, default 5/s, burst 10), and repeated
authentication failures lock the source address. CORS is closed by default: only origins listed in
`rpc.http.corsOrigins` may call the node from a browser. Wallet passphrases are never accepted over
JSON-RPC; unlock the node wallet locally (or via `XDAGJ_WALLET_PASSWORD`) and let the bearer token
authorize the call. Internal errors return a generic `Internal error` message.
Malformed contract addresses, transaction hashes, storage slots, calldata and init code return
`-32602` invalid params. A contract execution failure during `xdag_estimateContractGas` returns
`-32000` with the execution reason.

### 10.2 Fee accounting and miner packing

`xdag_getXrcReceipt` separates `feeBurned` (base fee, destroyed) from `minerFee` (tip paid to the
coinbase). The burned amount is subtracted from `ADDRESS.AMOUNT_SUM`, so `xdag_getTotalBalance`
reflects the real sum of balances, and `xdag_getStatus.burnedSupply` / `getSupply` report supply net
of burns. Deposit charges and refunds move native units in and out of the deposit pool and are
journaled together with the burn so a reorg restores every counter.

Miners order pending contract transactions by the effective tip
`(gasPrice - baseFee) * gasLimit` and pack them until the sum of their gas limits reaches the
30,000,000 block gas limit. Transactions that do not fit stay queued for the next block instead of
being dropped or failing on the block gas limit.

Example:

```bash
curl -s http://127.0.0.1:10001 -H 'Content-Type: application/json' -d '{
  "jsonrpc":"2.0","id":1,"method":"xdag_xrcStatus","params":[]
}'

curl -s http://127.0.0.1:10001 -H 'Content-Type: application/json' -d '{
  "jsonrpc":"2.0","id":2,"method":"xdag_callContract",
  "params":["","0x <contract base58>","0x18160ddd","500000","0"]
}'
```

## 11. CLI

```
xdag> xrc status
xdag> xrc code <address>
xdag> xrc storage <address> <slot>
xdag> xrc deploy <initCodeHex> [gas] [gasPrice] [value]
xdag> xrc call <address> <dataHex> [gas] [gasPrice] [value]
xdag> xrc receipt <txHash>
```

`deploy` / `call` sign with the node wallet's default private key, compute the next nonce
automatically, submit the payload chain (tail→head) and then the transaction block, and broadcast them
to peers. `gasPrice` is a bid in native units per gas; when omitted the node uses
`xdag_gasPrice.suggestedGasPrice`. They return the transaction hash, the predicted contract address
and the maximum gas cost of the transaction. Both commands re-authenticate the node wallet before
signing: the operator is prompted for the wallet password with echo disabled (no fallback to an
echoing read), and the wallet must be unlocked for the command to run.

## 12. Java integration API

```java
Kernel kernel = ...;
XrcService service = new XrcService(kernel);

// deploy
XrcService.Submission deploy = service.deploy(
        key,                                 // ECKeyPair
        UInt64.valueOf(nextNonce),           // next transaction nonce
        1_000_000,                           // gasLimit
        250,                                 // gasPrice (native units per gas)
        0,                                   // value (native units)
        creationBytecode);                   // byte[]
service.submit(deploy);

// call
XrcService.Submission call = service.call(
        key, UInt64.valueOf(nextNonce), contract20, calldata,
        500_000, 250, 0);
service.submit(call);
```

Read-only query: `kernel.getXrcEngine().call(from20, to20, data, gas, value, false)`.

## 13. Limitations and known issues (v1)

1. **No state root consensus**: the state digest is only used for auditing/reorg recovery and is not
   written into the main block header; cross-node consistency relies on operational comparison.
2. **Gas-market state and reorg window**: the per-block gas usage and next base fee are mixed into
   the state digest at block finish and restored on reorg. Journals are retained for 256 main blocks
   and receipts for 8,192. A reorg deeper than the journal window is rejected before any unwind;
   recovering from it requires a resync or a consistent snapshot.
3. **Miner packing budgets**: the orphan pool orders transactions by the effective tip and packs
   them within the block gas budget and the per-block/per-sender payload budgets. A transaction that
   does not fit stays queued for the next block; selection is not a full fee-market auction.
4. **Contract size cap of 26 KB (64 blocks)**: `xrc.maxPayloadChunks` can be lowered but cannot exceed
   the protocol constant 64; more complex contracts can be split using a proxy pattern.
5. **Hard fork for old nodes**: unupgraded nodes cannot process payload blocks and stop following the
   main chain after activation.
6. **Snapshot compatibility**: the v1.0.0 snapshot tool includes the `CONTRACT` database, and the
   manifest records the network, XRC chain id and contract state digest. Startup refuses a snapshot
   whose contract database is missing, behind the snapshot height, or has a different digest. A
   pre-activation snapshot legitimately contains an empty `CONTRACT` database and requires an
   activation height above the snapshot height.
7. **Single payload chain**: a transaction allows only one chain head; batched contract calls must be
   split into multiple transactions.
8. **Fixed EVM version**: opcodes and fee rules after London/Berlin are not supported for now;
   upgrading requires a hard fork.
9. **Crash consistency**: the contract state database uses a RocksDB WriteBatch; the balance database
   and the contract database are not in the same transaction, so extreme power-loss windows rely on
   journal pre-image recovery. An in-progress main block is recorded when `beginBlock` starts, so a
   crash after an empty block and before `finishBlock` is recovered with zero gas instead of leaving
   a fatal height gap. A gap in the persisted gas-market heights is fatal instead of being backfilled
   with invented zero-gas blocks. A rollback failure, a state commit failure, or a pending journal
   that matches neither its old nor its new digest sets a persistent `stateCorrupted` flag so the
   node refuses further contract execution until it is resynced.

## 14. Future work

- Write a state root (Merkle-Patricia / Verkle) into the main block to enable light-client verification;
- Further fee policies on top of the base-fee market (e.g. priority-fee auctions);
- ERC-20/721 standard registry and explorer indexing;
- Contract event indexing (logs are currently stored in receipts; a separate index database keyed by
  address/topic can be built);
- Cross-chain bridges and oracles (corresponding to the Prosperity stage in the README).

---

## Appendix: minimal deployment example

init code (returns the runtime code `602a60005260206000f3`, i.e. a call returns 42):

```
600a600c600039600a6000f3602a60005260206000f3
```

```
xdag> xrc deploy 600a600c600039600a6000f3602a60005260206000f3 1000000 250 0
deployment submitted
  tx      : <base58 tx address>
  contract: <base58 contract address>
  nonce   : 1
  gasLimit: 1000000
  gasPrice: 250 (native units per gas)
  maxCost : <gasLimit * gasPrice> native units

xdag> xrc receipt <txHash hex>
  success : true
  gasUsed : <...>
  gasPrice: 250 native/gas
  feePaid : <...> native units
```

The complete flow for deploying a real ERC-20 (`src/test/resources/solidity/erc20.con`, about 6.4 KB,
16 payload blocks) is in `XrcIntegrationTest#testDeployBundledErc20AndQueryIt`.

---

## Appendix: integration contract (v1.0.0)

Checklist for wallets, explorers, pools and SDKs:

- **Address format**: account and contract identities are 20-byte values. Display them as
  Base58Check (26-33 characters); RPC also accepts `0x` + 40 hex. Contract addresses are derived
  with the Ethereum `CREATE`/`CREATE2` rules described in section 7.
- **Nonce semantics**: the nonce is per account and starts at 1. The envelope nonce must equal the
  transaction block nonce; the next nonce is the pending nonce + 1 (the node wallet methods compute
  it this way). A gap, reuse, or a mismatch between envelope and transaction is rejected before
  execution.
- **Gas units**: gas is priced in native units per gas (1 XDAG = 2^32 native units). A transaction
  may request at most 10,000,000 gas, a main block applies at most 30,000,000 gas, and intrinsic gas
  includes 68 gas per payload byte. The bid must be at least the block base fee; the base-fee part
  is burned and only the tip is paid to the miner.
- **Payload submission order**: serialize the envelope, split it into at most 64 chunks, submit the
  payload blocks (the reference implementation sends the tail first), then the transaction block
  that references the chain head. Payloads stay in the bounded pool until the transaction is
  admitted; admission promotes the whole chain atomically, or the transaction is rejected.
- **Receipt confirmation**: poll `xdag_getXrcReceipt(txHash)` until `found = true`. The receipt
  carries `success`, `gasUsed`, `gasPrice`, `feePaid`, `feeBurned`, `minerFee`, `returnData`,
  `logs` and `error`. A reverted transaction is final for that block but keeps its return data and
  logs for diagnostics; apply the confirmation depth required by the integration.
- **Minimal SDK flow**: (1) compute the next nonce; (2) build and sign the envelope; (3) submit the
  payload chain and the transaction block; (4) wait for the receipt; (5) read state with
  `xdag_callContract` / `xdag_getContractStorage`. The Java example in section 12 and
  `XrcIntegrationTest` implement this flow end to end.
