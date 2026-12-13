# XRC 共识参数（XDAGJ v1.0.0）

> [English](XRC_Consensus_Params.md)

本文档发布 XRC 层冻结的共识参数（主网就绪计划 C0.2）。规范清单由
`io.xdag.config.ConsensusParams` 生成，并由 `ConsensusParamsTest` 校验。

## 参数清单

```
evm.version=byzantium+constantinople
chainId.mainnet=22596
chainId.testnet=22597
chainId.devnet=22598
block.gasLimit=30000000
block.gasTarget=15000000
tx.maxGasLimit=10000000
payload.maxChunks=64
payload.chunkBytes=416
payload.maxEnvelopeBytes=26624
payload.maxChunksPerBlock=256
payload.maxChunksPerAddress=128
baseFee.initial=200
baseFee.min=100
baseFee.max=10000000
baseFee.changeDenominator=8
fee.burnBaseFee=true
gasPrice.max=1000000000
fee.payloadGasPerByte=68
fee.payloadBlockGas=28288
storage.depositPerByte=100000
```

上述清单文本（UTF-8、以换行结尾）的 SHA-256：

```
dbe2744f0ba215656de863a0d2b3d20b8d3f711fdfe6544e5afc55adacd51fc1
```

## 参数含义

| 参数 | 值 | 说明 |
|---|---|---|
| EVM 版本 | Byzantium + Constantinople 扩展 | `CREATE2`、`SHL/SHR/SAR`、`EXTCODEHASH`、EIP-1283 净计量 |
| Chain id | 22596 / 22597 / 22598 | 主网 / 测试网 / 开发网的重放保护 |
| 主块 gas 上限 | 30,000,000 | 一个主块内所有 XRC 交易的 gas 总和上限 |
| 主块 gas 目标 | 15,000,000 | 处于该用量时 base fee 不变 |
| 单笔交易 gas 上限 | 10,000,000 | XRC 信封中 `gasLimit` 的最大值 |
| 负载上限 | 64 个区块 / 41,600 字节 | 每个 payload 区块 416 字节；序列化信封上限 26,624 字节 |
| 初始 base fee | 200 原生单位/gas | 1 XDAG = 2^32 原生单位 |
| base fee 边界 | 最小 100，最大 10,000,000 | 每块变化分母为 8（12.5%） |
| base fee 销毁 | 开启 | 每笔 gas 费中的 base fee 部分被销毁 |
| gas 价格上限 | 1,000,000,000 | 用户出价上限 |
| payload gas | 68 gas/字节，28,288 gas/区块 | 存储与传播附加费 |
| 单块 payload 上限 | 256 个分块 | 一个主块内所有 XRC 交易携带的 payload 分块总数 |
| 单地址 payload 上限 | 128 个分块 | 单个发送者在同一主块内的 payload 分块上限 |
| 存储押金 | 100,000 原生单位/字节 | 新增合约代码或存储槽的可退还押金，由协议持有 |

回执（8,192 块）、undo journal（256 块）、gas 市场记录（1,024 块）和状态摘要（1,024 块）的保留
期限属于本地存储策略，不是共识规则；归档模式（`xrc.archive = true`）会关闭所有裁剪。

费用核算是闭合的：销毁的 base fee 会从 `ADDRESS.AMOUNT_SUM` 中扣除，累计销毁量保存在合约状态中
（并可通过 undo journal 恢复），`getSupply` 报告扣除销毁后的发行量。存储押金在付款方与协议押金池之间
移动原生单位，其聚合值与销毁量一起写入 journal。矿工按有效小费 `(gasPrice - baseFee) * gasLimit`
排序待处理合约交易，并在已打包 gas 上限之和将超过 30,000,000 时停止打包；剩余交易保留到下一主块。

## 强制执行

节点启动时 `AbstractConfig` 通过 `ConsensusParams.validateXrc(...)` 校验配置：

- `xrc.enabled = true` 要求 `xrc.activationHeight` 非负；`xrc.enabled = false` 要求为 `-1`。
- 主网和测试网必须使用各自的冻结 chain id、`xrc.maxGasLimit = 10000000`、
  `xrc.maxPayloadChunks = 64`；其他取值会导致节点拒绝启动。
- 开发网允许自定义正整数 chain id 和更低的本地限制，因为它不是公共网络。

激活高度 `H`（C0.4）属于发布决策，故意不包含在本清单中。

## 校验方式

构建过程会复现该校验和。任何冻结值的修改都必须在同一个协议升级提交中同时更新清单校验和、
`ConsensusParamsTest` 与本文档。
