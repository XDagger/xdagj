# XRC Security Audit Remediation (v1.0.0)

> Scope: the XRC smart-contract and gas-fee audit performed on commit
> `e5fac3d03995800ca45a1b413b622a599e55bdd5`. This document records how each actionable
> finding is addressed. The project version remains **1.0.0**; the fixes are consensus changes
> that must be activated together with the XRC/Gas hard fork.

## 1. Summary

The audit confirmed two high-severity issues: a forged `XRC1` REMARK could bypass the flat XDAG
transfer fee (XRC-01), and unsigned payload blocks were persisted and relayed without payment
(XRC-02). It also found medium/low issues in the gas market, EVM metering, RPC exposure, journal
growth and exception handling.

The remediation introduces strict XRC admission validation, zero ledger amounts for XRC
transactions, a bounded payload memory pool, a non-zero base-fee floor with base-fee burning, EVM
dead-account accounting, safer CREATE conflict semantics, RPC compute limits, journal/receipt
retention, and state-corruption protection.

## 2. Finding status

| ID | Severity | Status | Remediation |
|---|---|---|---|
| XRC-01 | High | **Fixed** | An XRC remark is a reserved namespace: the transaction is accepted only after the payload chain and envelope are fully validated, the sender/nonce match, the transaction is active, `gasPrice >= baseFee`, and all ledger INPUT/OUTPUT amounts are zero. Invalid XRC remarks are rejected instead of being treated as free transfers. Pre-activation XRC remarks are rejected. |
| XRC-02 | High | **Fixed** | Payload blocks are kept in a bounded LRU memory pool (8,192 blocks) and are not written to the block store or relayed until a valid transaction references the chain. They are served to peers by hash while buffered and promoted to persistent storage only when the transaction is connected. |
| XRC-03 | Medium | **Fixed** | `gasUsed` and the next base fee are mixed into the state digest at block finish; the per-height digest is stored for exact reorg restore. An in-progress gas record is written atomically with every contract transaction and recovered at startup, empty crash gaps are filled deterministically, and a missing base-fee record for a height that is not the first active block now throws instead of silently falling back to the initial value. |
| XRC-04 | Medium | **Fixed** | `MIN_BASE_FEE` is 100 native units/gas. The base-fee part of every gas payment is burned (EIP-1559 style) and only the tip above the base fee is paid to the miner, so manipulating the base fee has a real cost and the market cannot decay to zero. |
| XRC-05 | Medium | **Fixed** | EVM dead-account detection now checks nonce == 0, balance == 0 and empty code; value-bearing CALL and SELFDESTRUCT to a dead account charge the EIP-161 25,000 gas. |
| XRC-06 | Medium | **Fixed** | `XrcRepository.exists()` now reports an account as existing for CREATE conflict detection only when it has code or a non-zero nonce. A balance-only pre-funding no longer blocks deployment. |
| XRC-07 | Medium | **Fixed** | `StackOverflowError` in the EVM is converted into a deterministic out-of-gas frame failure; `System.exit` was removed from the EVM. Unauthenticated read-only calls are capped at 1,000,000 gas and at two concurrent executions. |
| XRC-08 | Medium | **Fixed** | Journals are indexed by main-block height and retained for 256 blocks; receipts are retained for 8,192 blocks. Older entries are pruned at block finish and indexes are removed on revert. Startup journal recovery no longer relies on an unbounded scan. |
| XRC-09 | Low | **Fixed** | The 80-byte envelope header is charged 4/68 gas per byte, payload bytes are charged 68 gas/byte (28,288 gas per 416-byte payload block), and top-level calldata memory expansion is charged per EVM rules. |
| XRC-10 | Low | **Mitigated** | Admission validates `gasPrice >= baseFee` and the structural envelope before a transaction enters the orphan pool. Miner transaction selection is still ordered by maximum gas bid rather than the remaining block gas budget; excess transactions fail deterministically without a gas charge. This remains a documented miner-policy limitation. |
| XRC-11 | Low | **Fixed** | Zero-coinbase handling is consistent: the whole fee is burned on both success and failure, and receipts expose `feePaid`, `feeBurned` and `minerFee`. |
| XRC-12 | Low | **Fixed / verified** | LOG0–LOG4 reject static context in both the gas-calculation and execution paths with `StaticCallModificationException`. |
| XRC-13 | Info | **Fixed** | The REMARK version must equal the envelope version and the supported XRC version. |
| XRC-14 | Info | **Known wallet behavior** | The local pending nonce is advanced on submission as before. If a transaction is never mined, the wallet can have a nonce gap; callers should resubmit or rebuild from the on-chain executed nonce. This is pending-transaction semantics, not a consensus rule. |
| XRC-15 | Info | **Mitigated** | Internal execution failures and failed reorg rollbacks set a persistent `stateCorrupted` flag; subsequent contract applications refuse to run and report that a resync is required. `stateCorrupted` is exposed by `xdag_xrcStatus`. |

## 3. Consensus-visible behavior changes

These changes are part of the same hard fork as the XRC activation and must be applied by every
node:

- An XRC transaction must have **zero-valued** ledger INPUT/OUTPUT links. Contract value is carried
  by the envelope and rolled back with the EVM frame on failure.
- An invalid XRC remark or an XRC transaction before the activation height is rejected; it cannot
  fall back to the legacy transfer path.
- `MIN_BASE_FEE` is 100 native units/gas and the base-fee part of the fee is burned.
- The intrinsic gas cost includes the envelope header, payload bytes at 68 gas/byte, and top-level
  calldata memory expansion.
- The XRC receipt format is version 3 and includes `feeBurned` and `minerFee`.
- Payload blocks are not stored or relayed before a valid transaction references them.

## 4. Regression coverage

The repository test suite covers the audit regressions, including:

- forged XRC remarks cannot move ledger value and are rejected;
- a valid XRC transaction with non-zero ledger value is rejected;
- payload blocks stay in memory until a transaction promotes them;
- CREATE succeeds when the predicted address is pre-funded;
- dead-account CALL charges the EIP-161 surcharge;
- static LOG calls fail;
- EVM stack overflow does not terminate the JVM;
- base-fee floor, burn split, receipt fields and gas-market recovery.

Run the full suite with:

```bash
mvn -o test
```

## 5. Remaining operational notes

- A reorg deeper than 256 main blocks cannot be restored from journals; recover from a consistent
  snapshot or resync.
- Receipts older than 8,192 main blocks are pruned (roughly six days at 64-second blocks).
- The payload memory pool is bounded; a transaction whose payload chain is evicted before it is
  connected must be retransmitted.
- Miners should pack contract transactions within the 30,000,000 block gas budget and prefer higher
  `gasPrice` bids.
- The snapshot tool does not include the `CONTRACT` database; snapshot after activation must copy it
  or be taken before activation as documented in the mainnet upgrade plan.
