# XDAGJ v1.0.0 — XRC smart contracts

> [English](XRC_Release_Notes_v1.0.0.md) | [中文](XRC_Release_Notes_v1.0.0_zh.md)

> Release notes for the first XDAGJ release with smart contract support.
> Protocol: [XRC_Smart_Contracts.md](XRC_Smart_Contracts.md)
> Upgrade: [XRC_Mainnet_Upgrade_Plan.md](XRC_Mainnet_Upgrade_Plan.md)

## Highlights

- **XRC (XDAG Request Contract) layer**: a deterministic EVM (Byzantium + Constantinople
  extensions) running on top of the existing 512-byte XDAG block format.
- **Contract deployment and calls** with a 26 KB payload per transaction. Bytecode and calldata
  are carried by chained payload blocks referenced from a normal account transaction; the XDAG
  block signature authenticates the whole operation.
- **Gas market**: users bid `gasPrice` (native units per gas); a deterministic base fee adjusts from
  the aggregate gas used by each main block, with a 100 native-unit/gas floor. The base-fee part of
  every payment is burned and only the tip is paid to the main block miner.
- **Per-main-block gas limit**: all contract transactions applied by one main block share a
  `30,000,000` gas budget, with a `15,000,000` target driving the base fee.
- **Exact value accounting**: contract balances use the native XDAG ledger unit
  (1 XDAG = 2^32 units) and the same `ADDRESS` database as plain accounts, so contract transfers
  never lose precision.
- **Reorg safe**: every applied contract transaction writes an undo journal and a chained state
  digest; main-chain unwinding restores contract accounts, storage, balances and the digest.
- **Snapshot-safe**: the snapshot tool copies the `CONTRACT` database and records the network,
  XRC chain id and contract state digest in the manifest; a stale or mismatched snapshot is refused
  at startup.
- **RPC and CLI**: read-only calls, storage/code/account queries, receipts with logs, gas
  estimation and personal deploy/call methods; `xrc` command group in the CLI wallet.
- **Deterministic failure handling**: revert, out-of-gas and insufficient balance produce a failed
  receipt and leave contract state unchanged, while the consumed gas is still charged.
- **Security hardening from the XRC/Gas audit**: strict admission of XRC remarks, zero ledger value
  links, a bounded payload memory pool, base-fee burning, EIP-161 dead-account gas, safe CREATE
  semantics, RPC compute limits, journal/receipt retention and state-corruption protection.
- **Release hardening**: unsupported EVM opcodes are rejected deterministically, ordinary chain
  unwinds no longer poison contract state, payload promotion is atomic, empty-block crash recovery
  restores the gas market, and contract state write failures fail stop.

## Test report fixes

- Fragment reassembly no longer configures both `maximumSize` and `maximumWeight`; every P2P
  channel could previously fail during initialization without setting up a network.
- The executable jar bundles the default network and logging configuration and reports the version
  from its manifest, so `java -jar` works from any directory and `xdag_protocolVersion` is not
  empty.
- `terminate` also stops the admin telnet listener and explicitly exits the JVM after the kernel
  stops.
- XRC RPC returns `-32602` for malformed contract addresses, transaction hashes, storage slots,
  calldata and init code; gas estimation reports execution failures as `-32000`.
- The test suite uses `target/` for temporary databases and the release notes record the actual
  test count.

## Compatibility

| | XDAGJ ≤ 0.8.5 | XDAGJ 1.0.0 |
|---|---|---|
| Block sync before activation | yes | yes |
| Block sync after activation | no (stops at the fork height) | yes |
| Plain transfers | yes | yes |
| XRC deploy/call | no | yes |
| New RPC methods | method not found | yes |

This release is a **consensus hard fork** activated by main-chain height. Every node and pool must
upgrade before the activation height. See the upgrade plan for the exact schedule and runbook.

## Configuration

Mainnet (activation height is set at release time):

```hocon
xrc.enabled = true
xrc.activationHeight = <H>
xrc.chainId = 22596
xrc.maxGasLimit = 10000000
xrc.maxPayloadChunks = 64
xrc.abortHeight = -1
```

Testnet / devnet ship with `activationHeight = 0` (enabled immediately).

## New RPC methods

- `xdag_xrcStatus`
- `xdag_getContractCode`, `xdag_getContractStorage`, `xdag_getContractAccount`
- `xdag_callContract`, `xdag_estimateContractGas`
- `xdag_getXrcReceipt`
- `xdag_gasPrice`
- `xdag_personal_deployContract`, `xdag_personal_callContract`

## New CLI commands

```text
xdag> xrc status
xdag> xrc code <address>
xdag> xrc storage <address> <slot>
xdag> xrc deploy <initCodeHex> [gas] [gasPrice] [value]
xdag> xrc call <address> <dataHex> [gas] [gasPrice] [value]
xdag> xrc receipt <txHash>
```

## Tests

- 701 automated tests pass (`mvn -o test`), including:
  - the ported EVM opcode/precompile/transaction test suites;
  - XRC envelope, payload chain, address derivation and unit tests;
  - end-to-end integration: deploy, call, storage, revert, out-of-gas, reorg rollback, journal
    crash recovery, and a real 6.4 KB ERC-20 deployment over a 16-block payload chain.

The Surefire test fork keeps temporary RocksDB data under `target/` and runs each test class in a
fresh JVM; allow several gigabytes of free space on the build filesystem. A small `/tmp` tmpfs is
not sufficient for the full suite.

## Known limitations (v1)

- The state digest is not a consensus block-header state root (auditing aid only).
- Undo journals are retained for 256 main blocks and receipts for 8,192; a deeper reorg requires a
  resync or a consistent snapshot.
- Miner selection uses the effective tip and the gas/payload budgets, but it is not a full
  fee-market scheduler; a transaction that does not fit the remaining block budget stays queued.
- The local pending nonce advances at submission; if a transaction is never mined the wallet can have
  a nonce gap and should rebuild from the on-chain executed nonce.
- Unsigned payload blocks are kept in a bounded memory pool and only promoted when a valid
  transaction references them; a long-delayed transaction may need its payload chain rebroadcast.
- Payload is limited to 64 chained blocks (26 KB) per transaction.
- Pre-1.0.0 nodes cannot follow the chain after activation.
- There is no Ethereum-compatible JSON-RPC gateway or standalone log index; dApps use the
  `xdag_*` methods and receipts (retained for 8,192 main blocks).
- Execution is single threaded inside block application; the 10,000,000 gas cap bounds the work.
