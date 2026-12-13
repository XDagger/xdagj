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
| 20 | 8 | gasPrice | Must be `0` in v1 (the fee is collected by the XDAG ledger) |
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

### 5.2 Gas semantics (v1)

- `gasPrice` must be `0`; v1 does not implement bidding by gas.
- `gasLimit` is a **computation budget**: the EVM charges according to the fixed `FeeSchedule`
  (Byzantium/Constantinople); when the budget is exceeded the result is `out of gas`, the state is
  rolled back and the receipt is marked as failed, but the transaction itself is still a valid XDAG transaction.
- The XDAG ledger fee formula is unchanged:
  `txFee = headerFee + MIN_GAS × outputCount`, where `MIN_GAS = 0.1 XDAG`.
- When a wallet builds an XRC transaction it sets `headerFee = chunkCount × MIN_GAS` and `outputCount = 2`
  by default (1 change output + 1 reference to the payload chain head), so the sender's net fee is about
  `(chunkCount / 2 + 1) × 0.1 XDAG` (about 0.9 XDAG for 16 payload blocks).
- The fee scales linearly with the number of payload blocks, which suppresses payload spam.

> Note: why is the gas fee not paid directly to miners? v1 prioritises consistency between ledger and
> contract state, and gas only serves as a computation cap; the fee still follows the existing XDAG
> path (the transaction block fee goes to the main block packer). Future versions may introduce a
> gas-priced fee market in a hard fork.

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

**Synchronisation**: payload blocks are ordinary blocks and are stored by `BlockStore` indexed by time;
after the transaction block references the chain head, other nodes that discover the missing parent
block while syncing the transaction block pull the whole chain through the standard `NO_PARENT` flow.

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

## 8. Execution semantics

1. The transaction block is referenced by a main block (directly or indirectly through a link block),
   and `BlockchainImpl.applyBlock` completes: INPUT deduction, OUTPUT crediting, nonce update and the
   `BI_APPLIED` flag.
2. `XrcEngine.apply(txBlock, mainBlock)` is then called:
   - main block height `< activationHeight` → not executed (handled as an ordinary XDAG transfer);
   - parse the REMARK, rebuild the payload chain, validate hash/version/chain ID/sender/nonce/gas cap;
   - execute the EVM with `XrcRepository` (a journaling implementation of the EVM `Repository`):
     - `CREATE`: execute the init code and store the returned runtime code in the contract account;
     - `CALL`: load the target code and execute it, supporting internal CALL/CREATE/DELEGATECALL/CREATE2;
   - success: persist contract state, storage, the EVM balance delta and the undo journal together,
     write the receipt, update the state digest;
   - failure (revert / out-of-gas / insufficient balance): write no contract state at all, only a
     failed receipt.
3. Main chain reorg: `unApplyBlock` calls `XrcEngine.revert(txBlock)`, restoring the pre-image of every
   modified key, the balances and the state digest in reverse journal order, and deletes the receipt.
4. Idempotency: the same transaction block is executed only once on a main chain (guarded by
   `BI_MAIN_REF`); after a reorg, re-applying it executes it again.

### 8.1 State layout (`CONTRACT` database)

| Prefix | Key | Value |
|---|---|---|
| `0x01` | `addr20` | `nonce(8) + codeLen + code` |
| `0x02` | `addr20 + slot32` | 32-byte storage value |
| `0x03` | `txHash32` | receipt (success/failure, gasUsed, returnData, logs, error) |
| `0x04` | `txHash32` | undo journal (pre-image of every modified key + balance pre-image + old and new state digest) |
| `0x05` | name | metadata such as `stateDigest` / `lastHeight` |

Contract balances are not in this database: all balances are read and written through `AddressStore` in
**raw native units** (`getBalanceRaw` / `setBalanceRaw`), sharing the same balances as the XDAG ledger.

### 8.2 State digest

After every successful transaction:

```
newDigest = sha256(oldDigest || txHash || sorted(keyLen || key || valueLen || value) ...)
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
| `GASLIMIT` | Configured `xrc.maxGasLimit` |
| `CHAINID` (if supported) | `xrc.chainId` |
| `BLOCKHASH` | Queried by main chain height; out of range returns 0 |

The EVM specification is fixed to **Byzantium + Constantinople extensions** (`CREATE2`, `SHL/SHR/SAR`,
EIP-1283 net metering), declared as constants in `XrcEngine.EVM_VERSION`. Any change must go through a
protocol upgrade.

## 9. Activation and compatibility

- Configuration items (`xdag-*.conf`):

```hocon
xrc.enabled = true
xrc.activationHeight = 3500000   # main chain height; -1 means never activate
xrc.chainId = 22596
xrc.maxGasLimit = 10000000
xrc.maxPayloadChunks = 64
xrc.abortHeight = -1             # testnet emergency brake only
```

The protocol hard caps are code constants: a per-transaction gas cap of `10,000,000`, and at most `64`
blocks (26 KB) per payload chain. `xrc.maxGasLimit` / `xrc.maxPayloadChunks` only affect how this
node's wallet/API builds and estimates; validation always uses the protocol caps, so an operator
lowering these two values cannot cause a consensus divergence.

- Contracts execute when the main block height `height >= activationHeight`; before that, everything is
  handled as a plain transfer.
- `XrcService` checks `nextMainHeight >= activationHeight` before building a transaction, to avoid
  publishing XRC transactions before activation.
- Old nodes (without XRC) cannot validate payload blocks (they have no defensive handling for
  "unsigned blocks") and will reject main blocks containing XRC transactions after the activation
  height. This is an **intentional hard fork boundary**: all miners/nodes must upgrade before the
  activation height, otherwise they stop on the old chain. See
  [XRC_Mainnet_Upgrade_Plan](XRC_Mainnet_Upgrade_Plan.md).
- Network capability negotiation: nodes with XRC enabled additionally advertise the `SMART_CONTRACT`
  capability during the handshake, which makes it easy for monitoring and operations to identify nodes
  that have not been upgraded.

## 10. RPC interfaces

All interfaces are JSON-RPC 2.0 POST with the method prefix `xdag_`.

| Method | Parameters | Description |
|---|---|---|
| `xdag_xrcStatus` | – | Activation height, chainId, EVM version, payload cap, state digest |
| `xdag_getContractCode` | `address` | Deployed bytecode (hex) |
| `xdag_getContractStorage` | `address`, `slot` | Storage slot value (32-byte hex) |
| `xdag_getContractAccount` | `address` | nonce, codeSize, exists, balance in native units |
| `xdag_callContract` | `from`, `to`, `data`, `gas`, `value` | Read-only call (like `eth_call`), not persisted |
| `xdag_getXrcReceipt` | `txHash` | receipt: success, gasUsed, returnData, logs, error |
| `xdag_estimateContractGas` | `from`, `to`, `data`, `value` | Gas estimation (includes 12.5% + 5000 margin) |
| `xdag_personal_deployContract` | `initCodeHex`, `gas`, `value`, `passphrase` | Deploy with the node's default wallet (returns `[txAddress, contractAddress, txHashHex]`) |
| `xdag_personal_callContract` | `address`, `dataHex`, `gas`, `value`, `passphrase` | Call with the node's default wallet (returns `[txAddress, contractAddress, txHashHex]`) |

`address` accepts Base58Check or `0x` + 40 hex; `txHash` accepts `0x` + 64 hex or 32-byte Base58.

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
xdag> xrc deploy <initCodeHex> [gas] [value]
xdag> xrc call <address> <dataHex> [gas] [value]
xdag> xrc receipt <txHash>
```

`deploy` / `call` sign with the node wallet's default private key, compute the next nonce
automatically, submit the payload chain (tail→head) and then the transaction block, and broadcast them
to peers. They return the transaction hash and the predicted contract address.

## 12. Java integration API

```java
Kernel kernel = ...;
XrcService service = new XrcService(kernel);

// deploy
XrcService.Submission deploy = service.deploy(
        key,                                 // ECKeyPair
        UInt64.valueOf(nextNonce),           // next transaction nonce
        1_000_000,                           // gasLimit
        0,                                   // value (native units)
        creationBytecode,                    // byte[]
        XAmount.ZERO);                       // extra fee
service.submit(deploy);

// call
XrcService.Submission call = service.call(
        key, UInt64.valueOf(nextNonce), contract20, calldata,
        500_000, 0, XAmount.ZERO);
service.submit(call);
```

Read-only query: `kernel.getXrcEngine().call(from20, to20, data, gas, value, false)`.

## 13. Limitations and known issues (v1)

1. **No state root consensus**: the state digest is only used for auditing/reorg recovery and is not
   written into the main block header; cross-node consistency relies on operational comparison.
2. **No gas market**: gasPrice is fixed at 0 and the fee is charged linearly by the number of payload
   blocks; anti-spam strength is limited.
3. **Contract size cap of 26 KB (64 blocks)**: `xrc.maxPayloadChunks` can be lowered but cannot exceed
   the protocol constant 64; more complex contracts can be split using a proxy pattern.
4. **Hard fork for old nodes**: unupgraded nodes cannot process payload blocks and stop following the
   main chain after activation.
5. **Snapshot compatibility**: the activation height must be later than the snapshot height; there are
   no contract transactions before activation, so an empty `CONTRACT` database is correct when starting
   from a pre-activation snapshot. **The v1.0.0 snapshot tool does not include the `CONTRACT` database
   yet**: a snapshot taken after activation does not contain contract state, so the `CONTRACT` directory
   must be copied by hand, or a snapshot tool that supports contract state must be used in a later
   version. In production it is recommended to take snapshots only before the activation height and to
   rely on full block replay afterwards.
6. **Single payload chain**: a transaction allows only one chain head; batched contract calls must be
   split into multiple transactions.
7. **Fixed EVM version**: opcodes and fee rules after London/Berlin are not supported for now;
   upgrading requires a hard fork.
8. **Crash consistency**: the contract state database uses a RocksDB WriteBatch; the balance database
   and the contract database are not in the same transaction, so extreme power-loss windows rely on
   journal pre-image recovery (unapplied journals are cleaned up automatically at startup).

## 14. Future work

- Write a state root (Merkle-Patricia / Verkle) into the main block to enable light-client verification;
- Gas-priced fee market and refunds;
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
xdag> xrc deploy 600a600c600039600a6000f3602a60005260206000f3 1000000 0
deployment submitted
  tx      : <base58 tx address>
  contract: <base58 contract address>
  nonce   : 1
  gasLimit: 1000000

xdag> xrc receipt <txHash hex>
  success : true
  gasUsed : <...>
```

The complete flow for deploying a real ERC-20 (`src/test/resources/solidity/erc20.con`, about 6.4 KB,
16 payload blocks) is in `XrcIntegrationTest#testDeployBundledErc20AndQueryIt`.
