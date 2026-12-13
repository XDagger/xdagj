# XRC 安全审计整改（v1.0.0）

> 范围：针对提交 `e5fac3d03995800ca45a1b413b622a599e55bdd5` 的 XRC 智能合约与 Gas 费审计。
> 本文记录每个可处置问题的整改方式。项目版本仍为 **1.0.0**；这些修复是共识变更，必须与 XRC/Gas
> 硬分叉一起激活。

## 1. 概述

审计确认了两个高危问题：伪造 `XRC1` REMARK 可以绕过 XDAG 固定转账费（XRC-01）；无签名的 payload
区块会被免费持久化和转发（XRC-02）。此外还发现了 gas 市场、EVM 计量、RPC 暴露面、journal 增长和
异常处理等中低危问题。

本次整改引入了严格的 XRC 准入校验、XRC 交易零账本金额、有界 payload 内存池、非零 base fee 下限
与 base fee 销毁、EVM 死账户计费、更安全的 CREATE 冲突语义、RPC 算力限制、journal/receipt 保留
策略以及状态损坏保护。

## 2. 问题状态

| ID | 严重性 | 状态 | 整改 |
|---|---|---|---|
| XRC-01 | 高 | **已修复** | XRC remark 成为保留命名空间：只有 payload 链与信封完整校验、sender/nonce 匹配、XRC 已激活、`gasPrice >= baseFee` 且所有账本 INPUT/OUTPUT 金额为零时才接受。非法 XRC remark 直接拒绝，不再按免费转账处理。激活高度之前的 XRC remark 也会被拒绝。 |
| XRC-02 | 高 | **已修复** | payload 区块先进入有界 LRU 内存池（8,192 块），在有效交易引用该链之前不写入区块库、不转发。缓冲期间仍可按哈希响应 peer 请求；交易连接时才提升为持久化区块。 |
| XRC-03 | 中 | **已修复** | 主块完成时把 `gasUsed` 与下一 base fee 混入状态摘要，并按高度保存旧摘要以便精确重组恢复。每笔合约交易与进行中的 gas 记录原子写入，启动时恢复；空块崩溃缺口按空块确定性补齐；非首个激活块的缺失 base fee 记录现在会直接报错，而不是静默回退到初始值。 |
| XRC-04 | 中 | **已修复** | `MIN_BASE_FEE` 为 100 原生单位/gas。每笔 gas 费中的 base fee 部分按 EIP-1559 风格销毁，只有高于 base fee 的 tip 支付给矿工，因此操纵 base fee 具有真实成本，市场不会衰减到零。 |
| XRC-05 | 中 | **已修复** | EVM 死账户判定改为 nonce == 0、balance == 0 且 code 为空；向死账户进行带值 CALL 或 SELFDESTRUCT 时收取 EIP-161 的 25,000 gas。 |
| XRC-06 | 中 | **已修复** | `XrcRepository.exists()` 在 CREATE 冲突判定中只在账户有 code 或非零 nonce 时返回存在。仅预存余额不再阻止部署。 |
| XRC-07 | 中 | **已修复** | EVM 中的 `StackOverflowError` 转换为确定性的 out-of-gas 帧失败；EVM 中已移除 `System.exit`。未认证的只读调用限制为 1,000,000 gas、最多两个并发执行。 |
| XRC-08 | 中 | **已修复** | journal 按主块高度建立索引并保留 256 个主块；receipt 保留 8,192 个主块。主块完成时清理更旧的数据，revert 时删除索引。启动恢复不再依赖无界扫描。 |
| XRC-09 | 低 | **已修复** | 80 字节信封头按每字节 4/68 gas 计费；payload 按 68 gas/字节计费（416 字节 payload 区块为 28,288 gas）；顶层 calldata 的 EVM 内存扩展按规则收费。 |
| XRC-10 | 低 | **已缓解** | 准入阶段校验 `gasPrice >= baseFee` 和信封结构。矿工交易选择仍按最大 gas 出价排序，而不是按主块剩余 gas 预算；超预算交易会确定性失败且不收费。这仍是已记录的矿工策略限制。 |
| XRC-11 | 低 | **已修复** | 零 coinbase 处理统一：成功和失败都把全部费用销毁，receipt 暴露 `feePaid`、`feeBurned` 与 `minerFee`。 |
| XRC-12 | 低 | **已修复/已确认** | LOG0–LOG4 在 gas 计算和执行两条路径都会以 `StaticCallModificationException` 拒绝静态上下文。 |
| XRC-13 | 信息 | **已修复** | REMARK 版本必须等于信封版本，且必须是受支持的 XRC 版本。 |
| XRC-14 | 信息 | **已知钱包行为** | 提交时仍会推进本地 pending nonce。如果交易一直未上链，钱包可能出现 nonce 缺口；调用方应重发或按链上已执行 nonce 重建。这是 pending 交易语义，不是共识规则。 |
| XRC-15 | 信息 | **已缓解** | 内部执行失败或重组回滚失败会设置持久的 `stateCorrupted` 标志；后续合约应用拒绝执行并提示需要重新同步。`xdag_xrcStatus` 会返回 `stateCorrupted`。 |

## 3. 共识可见的行为变化

以下变化与 XRC 激活属于同一次硬分叉，所有节点必须同时应用：

- XRC 交易的账本 INPUT/OUTPUT 金额必须为 **零**。合约价值由信封携带，失败时随 EVM 帧回滚。
- 非法 XRC remark 或激活高度之前的 XRC 交易会直接拒绝，不能回退为普通转账。
- `MIN_BASE_FEE` 为 100 原生单位/gas，base fee 部分销毁。
- 固有 gas 成本包括信封头、按 68 gas/字节计费的 payload，以及顶层 calldata 内存扩展。
- XRC receipt 版本为 3，包含 `feeBurned` 与 `minerFee`。
- 有效交易引用之前，payload 区块不会被持久化或转发。

## 4. 回归覆盖

仓库测试覆盖了本次审计的回归场景，包括：

- 伪造 XRC remark 不能转移账本价值，会被拒绝；
- 带非零账本金额的合法 XRC 交易会被拒绝；
- payload 区块在交易提升之前只存在于内存；
- 预测地址被预存余额后 CREATE 仍能成功；
- 向死账户 CALL 会收取 EIP-161 附加费；
- 静态 LOG 调用会失败；
- EVM 栈溢出不会终止 JVM；
- base fee 下限、销毁拆分、receipt 字段与 gas 市场恢复。

运行完整测试：

```bash
mvn -o test
```

## 5. 运维注意事项

- 超过 256 个主块的重组无法从 journal 恢复；需要从一致快照恢复或重新同步。
- 超过 8,192 个主块的 receipt 会被清理（按 64 秒主块约六天）。
- payload 内存池有界；如果 payload 链在交易连接前被淘汰，需要重新广播交易。
- 矿工应在 30,000,000 主块 gas 预算内打包合约交易，并优先选择更高 `gasPrice`。
- 快照工具不包含 `CONTRACT` 数据库；激活后的快照必须手动复制该库，或按主网升级计划在激活前拍摄快照。
