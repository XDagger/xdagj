# XDAGJ v1.0.0 — XRC 智能合约

> [English](XRC_Release_Notes_v1.0.0.md) | [中文](XRC_Release_Notes_v1.0.0_zh.md)

> 首个支持智能合约的 XDAGJ 版本发布说明。
> 协议：[XRC 智能合约规范](XRC_Smart_Contracts_zh.md)（English: [XRC_Smart_Contracts.md](XRC_Smart_Contracts.md)）
> 升级：[XRC 主网升级方案](XRC_Mainnet_Upgrade_Plan_zh.md)（English: [XRC_Mainnet_Upgrade_Plan.md](XRC_Mainnet_Upgrade_Plan.md)）

## 亮点

- **XRC（XDAG Request Contract）层**：一个确定性的 EVM（Byzantium + Constantinople 扩展），
  运行在现有的 512 字节 XDAG 区块格式之上。
- **合约部署与调用**：每笔交易可携带 26 KB 的 payload。字节码与 calldata 由链式 payload
  区块承载，这些区块由一笔普通账户交易引用；XDAG 区块签名对整笔操作进行认证。
- **gas 市场**：用户以 `gasPrice`（原生单位/gas）竞价；确定性 base fee 根据每个主块的聚合 gas
  用量调整，下限为 100 原生单位/gas；每笔费用中的 base fee 部分销毁，只有 tip 支付给主块矿工。
- **主块聚合 gas 上限**：一个主块内所有合约交易共享 `30,000,000` gas 预算，`15,000,000` 目标驱动
  base fee 调整。
- **精确的价值记账**：合约余额使用 XDAG 原生账本单位（1 XDAG = 2^32 units），并与普通账户
  共用同一个 `ADDRESS` 数据库，因此合约转账不会丢失精度。
- **重组安全**：每笔生效的合约交易都会写入 undo journal 与链式 state digest；主链回滚会
  恢复合约账户、存储、余额与 digest。
- **快照安全**：快照工具会复制 `CONTRACT` 数据库，并在 manifest 中记录网络、XRC chain id 和
  合约状态摘要；过期或不匹配的快照会在启动时被拒绝。
- **RPC 与 CLI**：只读调用、storage/code/account 查询、带日志的 receipt、gas 估算
  以及 personal 的部署/调用方法；CLI 钱包中提供 `xrc` 命令组。
- **确定性的失败处理**：revert、out-of-gas 与余额不足都会产生一个失败的 receipt，
  合约状态保持不变，但已消耗的 gas 仍然收费。
- **XRC/Gas 审计安全加固**：严格 XRC remark 准入、零账本金额、有界 payload 内存池、base fee
  销毁、EIP-161 死账户 gas、安全 CREATE 语义、RPC 算力限制、journal/receipt 保留策略和状态
  损坏保护。
- **发布加固**：不支持的 EVM opcode 确定性拒绝，普通主链回滚不再污染合约状态，payload 提升
  原子化，空块崩溃恢复 gas 市场，合约状态写入失败时 fail stop。

## 测试报告修复

- 分片重组不再同时配置 `maximumSize` 与 `maximumWeight`；此前所有 P2P 通道都可能在初始化时
  失败，导致节点无法组网。
- 可执行 jar 内置默认网络与日志配置，并从 manifest 读取版本，因此 `java -jar` 可在任意目录
  启动，`xdag_protocolVersion` 也不会返回空值。
- `terminate` 现在同时停止管理 telnet 监听，并在 kernel 停止后显式退出 JVM。
- XRC RPC 对格式错误的合约地址、交易哈希、存储槽、calldata 与 init code 返回 `-32602`；
  gas 估算遇到合约执行失败时返回 `-32000`。
- 测试套件使用 `target/` 存放临时数据库，发布说明记录实际测试数量。

## 兼容性

| | XDAGJ ≤ 0.8.5 | XDAGJ 1.0.0 |
|---|---|---|
| 激活前的区块同步 | 是 | 是 |
| 激活后的区块同步 | 否（在分叉高度处停止） | 是 |
| 普通转账 | 是 | 是 |
| XRC 部署/调用 | 否 | 是 |
| 新增 RPC 方法 | method not found | 是 |

本次发布是一次由主链高度触发的**共识硬分叉（consensus hard fork）**。所有节点与矿池都必须
在激活高度之前完成升级。具体时间表与操作手册请参阅升级方案。

## 配置

主网（激活高度在发布时设定）：

```hocon
xrc.enabled = true
xrc.activationHeight = <H>
xrc.chainId = 22596
xrc.maxGasLimit = 10000000
xrc.maxPayloadChunks = 64
xrc.abortHeight = -1
```

测试网 / 开发网默认 `activationHeight = 0`（立即启用）。

## 新增 RPC 方法

- `xdag_xrcStatus`
- `xdag_getContractCode`, `xdag_getContractStorage`, `xdag_getContractAccount`
- `xdag_callContract`, `xdag_estimateContractGas`
- `xdag_getXrcReceipt`
- `xdag_gasPrice`
- `xdag_personal_deployContract`, `xdag_personal_callContract`

## 新增 CLI 命令

```text
xdag> xrc status
xdag> xrc code <address>
xdag> xrc storage <address> <slot>
xdag> xrc deploy <initCodeHex> [gas] [gasPrice] [value]
xdag> xrc call <address> <dataHex> [gas] [gasPrice] [value]
xdag> xrc receipt <txHash>
```

## 测试

- 701 个自动化测试全部通过（`mvn -o test`），包括：
  - 移植的 EVM opcode/precompile/transaction 测试套件；
  - XRC envelope、payload 链、地址派生以及单元测试；
  - 端到端集成：部署、调用、存储、revert、out-of-gas、重组回滚、journal
    崩溃恢复，以及在 16 个区块的 payload 链上完成一次真实的 6.4 KB ERC-20 部署。

Surefire 测试进程把临时 RocksDB 数据放在 `target/` 下，并为每个测试类启动独立的 JVM；
构建文件系统需要预留数 GB 可用空间，容量较小的 `/tmp` tmpfs 不足以运行完整测试套件。

## 已知限制（v1）

- state digest 并不是共识区块头中的 state root（仅用作审计辅助）。
- undo journal 保留 256 个主块，receipt 保留 8,192 个主块；更深的重组需要重新同步或一致快照。
- 矿工交易选择使用有效 tip 以及 gas/payload 预算，但不是完整的费用市场调度器；超出剩余区块预算的
  交易会留在队列中等待下一个区块。
- 本地 pending nonce 在提交时推进；如果交易一直未上链，钱包可能出现 nonce 缺口，应按链上已执行
  nonce 重建。
- 无签名 payload 区块只进入有界内存池，有效交易引用后才提升为持久化区块；长时间未上链的交易可能
  需要重新广播 payload 链。
- 每笔交易的 payload 上限为 64 个链式区块（26 KB）。
- 1.0.0 之前的节点在激活后无法跟随主链。
- 没有以太坊兼容的 JSON-RPC 网关或独立日志索引；dApp 使用 `xdag_*` 方法与 receipt（保留 8,192
  个主块）。
- 执行在区块应用过程中是单线程的；10,000,000 的 gas 上限限定了工作量。
