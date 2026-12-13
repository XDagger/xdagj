# XRC 智能合约规范（XDAGJ v1.0.0）

> [English](XRC_Smart_Contracts.md) | [中文](XRC_Smart_Contracts_zh.md)

> XRC = **XDAG Request Contract**。它是 XDAGJ 在保持 512 字节区块格式与 PoW/DAG 共识不变的前提下，
> 引入的确定性 EVM 智能合约层。本文档描述协议格式、执行语义、状态模型、RPC/CLI 接口与限制。

- 代码位置：`io.xdag.xrc`（合约层）、`io.xdag.evm`（EVM 内核）、`io.xdag.config.spec.XrcSpec`（配置）
- 单元/集成测试：`src/test/java/io/xdag/xrc`、`src/test/java/io/xdag/evm`
- 状态数据库：RocksDB `CONTRACT`（与区块、地址、交易历史库并列）

---

## 1. 设计目标与约束

XDAGJ 的区块是**固定 512 字节 / 16 个 32 字节字段**，字段类型由区块头 16 个 4 bit 的 nibble 描述。
因此不能像以太坊那样在交易里携带任意长度的 calldata。XRC 的设计目标：

1. **不改变既有区块二进制格式**：新字段类型只使用早已保留的 `XDAG_FIELD_RESERVE6 (0x0F)`，
   旧节点解析时会忽略它。
2. **确定性执行**：所有节点对同一笔合约交易必须得到完全一致的状态；执行不得依赖本地时间、
   网络、随机数或 gas 价格。
3. **可回滚**：XDAG 是 DAG + PoW 主链，主链可能重组（reorg）。合约状态必须能随 `unWindMain`
   精确回退。
4. **复用 XDAG 的账户与签名模型**：不引入新的签名算法，合约交易仍是一笔合法的 XDAG 账户交易，
   XDAG 区块签名即为交易授权。
5. **价值单位精确**：不经过浮点/十进制转换，避免余额精度丢失。

---

## 2. 总体结构

```
                        ┌────────────────────────────┐
                        │  Main Block (PoW, 512B)    │
                        │  refs: … txBlock …         │
                        └─────────────┬──────────────┘
                                      │ applyBlock()
                                      ▼
                        ┌────────────────────────────┐
                        │  XRC Transaction Block     │  ← 普通账户交易区块（1 INPUT + 1 change OUTPUT）
                        │  REMARK = XRC1 | op | hash │
                        │  refs: payload head        │
                        └─────────────┬──────────────┘
                                      │ 链式引用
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

- **交易区块**：普通的 XDAG 账户模型交易（`XDAG_FIELD_INPUT` + nonce），输入金额只用于支付手续费，
  转账/调用值放在信封（envelope）里，由 EVM 在执行时转移，保证 revert 时金额一起回滚。
- **payload 区块**：承载签名的合约信封（init code / calldata），通过零金额区块引用串成链。
  交易区块只需要引用链头，因此合约大小不受区块 16 字段限制。
- **状态**：合约账户（nonce + code）、32 字节 storage 槽、receipt（含日志）、逐交易 undo journal，
  全部存储在独立的 `CONTRACT` RocksDB 中；余额仍存放在 XDAG 原生 `ADDRESS` 库。

---

## 3. 信封（XrcEnvelope）

信封是合约操作的唯一权威描述，编码为大端定长头 + 变长 data：

| 偏移 | 长度 | 字段 | 说明 |
|---:|---:|---|---|
| 0 | 1 | version | 固定 `1` |
| 1 | 1 | op | `1 = CREATE`，`2 = CALL` |
| 2 | 2 | chainId | 主网 `22596` / 测试网 `22597` / 开发网 `22598` |
| 4 | 8 | nonce | 必须等于交易区块的 `XDAG_FIELD_TRANSACTION_NONCE` |
| 12 | 8 | gasLimit | 计算预算，`21,000 ~ 10,000,000` |
| 20 | 8 | gasPrice | v1 必须为 `0`（手续费由 XDAG 账本收取） |
| 28 | 8 | value | 随调用转移的 XDAG，单位见 §5 |
| 36 | 20 | sender | 必须等于交易区块 INPUT 地址的 20 字节形式 |
| 56 | 20 | to | CALL 的目标合约；CREATE 必须为全 0 |
| 76 | 4 | dataLen | `data` 长度 |
| 80 | n | data | CREATE: init code；CALL: ABI calldata |

- `envelopeHash = keccak256(envelopeBytes)`
- 最大信封长度：`64 × 416 = 26,624` 字节（含 80 字节头），即单笔交易最多携带约 26 KB 的
  init code / calldata。
- 信封本身**不再单独签名**。安全链条如下：

  1. 交易区块的 `REMARK` 字段保存 `envelopeHash` 的前 24 字节；
  2. XDAG 区块签名覆盖整个区块体（含 `REMARK`）；
  3. 区块 INPUT 地址必须等于信封 `sender`，且 XDAG 的 `verifyBlockSignature` 证明签名者持有该地址私钥；
  4. payload 区块的原始 512 字节参与区块哈希，交易区块通过区块引用把它们锚定进 DAG。

  因此篡改 payload 会改变信封哈希、破坏 `REMARK` 承诺；替换 sender 会破坏 INPUT 地址与签名者的对应关系。

## 4. REMARK 提交格式

交易区块的 `REMARK`（32 字节）格式：

| 偏移 | 长度 | 内容 |
|---:|---:|---|
| 0 | 4 | ASCII `XRC1` |
| 4 | 1 | 信封版本（1） |
| 5 | 1 | op（1=CREATE, 2=CALL） |
| 6 | 2 | payload 链区块数量（大端） |
| 8 | 24 | `envelopeHash[0..24]` |

不以 `XRC1` 开头的 REMARK 是普通 XDAG 备注，XRC 层忽略。

## 5. 价值单位与 gas

### 5.1 价值单位

XDAG 账本的原生余额是 **定点数**：整 XDAG 左移 32 位，低 32 位是二进制小数。
XRC 的所有 EVM 价值（`msg.value`、`BALANCE`、`CALL{value:}`、`SELFDESTRUCT`）都使用同一单位：

```
1 XDAG = 2^32 = 4,294,967,296 value units
```

这样合约余额与账本余额**逐位一致**，不存在十进制转换误差。RPC 中的 `valueNative` / `balanceNative`
即为该单位的十进制字符串。ERC-20 等代币的 `decimals` 由合约自行定义，与 XDAG 价值单位无关。

### 5.2 gas 语义（v1）

- `gasPrice` 必须为 `0`；v1 不实现按 gas 竞价。
- `gasLimit` 是**计算预算**：EVM 按既定的 `FeeSchedule`（Byzantium/Constantinople）计费，
  超出预算则 `out of gas`，状态回滚、receipt 标记失败，但交易本身仍是一笔合法 XDAG 交易。
- XDAG 账本手续费公式不变：
  `txFee = headerFee + MIN_GAS × outputCount`，其中 `MIN_GAS = 0.1 XDAG`。
- 钱包构造 XRC 交易时默认令 `headerFee = chunkCount × MIN_GAS`，`outputCount = 2`
  （1 个找零输出 + 1 个 payload 链头引用），因此发送方净手续费约为
  `(chunkCount / 2 + 1) × 0.1 XDAG`（16 个 payload 区块约 0.9 XDAG）。
- 手续费与 payload 区块数量线性相关，抑制 payload 垃圾数据。

> 说明：为什么不把 gas 费直接给矿工？v1 优先保证账本/合约状态的一致性，gas 只作为计算上限；
> 手续费仍走 XDAG 既有路径（交易区块手续费由主块打包者获得）。未来版本可在硬分叉中引入
> 按 gas 计价的费用市场。

## 6. payload 区块格式

字段布局（512 字节）：

| 字段 | 内容 |
|---:|---|
| 0 | 头部：`"XDAGXRC1"`(8) + 类型掩码(8, LE) + 时间戳(8, LE) + 元数据(8) |
| 1..13 | 416 字节 payload |
| 14 | 后继 payload 区块引用（`XDAG_FIELD_OUT`，金额 0）；链尾为空 |
| 15 | 未使用（全 0，`XDAG_FIELD_NONCE`） |

元数据 8 字节：`version(1) | op(1) | chunkIndex(2, BE) | chunkCount(2, BE) | reserved(2)`。

类型掩码：字段 0 = 网络头类型（主网 `0x01`，测试网/开发网 `0x08`），字段 1..13 = `0x0F`
（`XDAG_FIELD_RESERVE6`），字段 14 = `0x03`（有后继时）或 `0x0F`，字段 15 = `0x00`。

**时间戳必须严格递减**：XDAG 的区块校验要求被引用区块时间早于引用者，因此链头时间戳最大，
沿链向后每块减 1。链头时间戳 = 交易区块时间戳 − 1。

**同步**：payload 区块就是普通区块，会被 `BlockStore` 按时间索引存储；交易区块引用链头后，
其他节点在同步交易区块时发现缺失的父区块，会按标准 `NO_PARENT` 流程拉取整条链。

## 7. 合约地址

```
contractAddress20 = keccak256(rlp([sender20, txNonce]))[12:]
```

- 采用与以太坊 `CREATE` 相同的 RLP 规则，便于工具复用。
- **注意 nonce 语义**：XDAG 在执行交易前就把账户 nonce 递增到交易 nonce，因此这里使用的是交易区块
  nonce 本身（首笔交易 `nonce = 1`），而不是以太坊的“发送前 nonce”。例如
  `sender = 0x6ac7...dbf0, txNonce = 0` 得到 `0xcd234a47...cd8d`（与以太坊已知向量一致）；
  XRC 的首笔合约部署 `txNonce = 1`，地址对应该向量 nonce=1 的结果。
- `CREATE2` 使用标准 `keccak256(0xff ++ sender ++ salt ++ keccak256(initCode))[12:]`。
- 对外展示：合约地址是 20 字节 XDAG 地址，使用与普通地址相同的 Base58Check 编码；
  RPC/CLI 同时接受 `0x` 十六进制 20 字节形式。

## 8. 执行语义

1. 交易区块被主块（直接或经 link 块间接）引用，`BlockchainImpl.applyBlock` 完成：
   INPUT 扣款、OUTPUT 入账、nonce 更新、`BI_APPLIED` 标记。
2. 随后调用 `XrcEngine.apply(txBlock, mainBlock)`：
   - 主块高度 `< activationHeight` → 不执行（按普通 XDAG 转账处理）；
   - 解析 REMARK，重建 payload 链，校验哈希/版本/链 ID/sender/nonce/gas 上限；
   - 用 `XrcRepository`（EVM `Repository` 的日志化实现）执行 EVM：
     - `CREATE`：执行 init code，返回的 runtime code 存入合约账户；
     - `CALL`：加载目标 code 执行，支持内部 CALL/CREATE/DELEGATECALL/CREATE2；
   - 成功：把合约状态、storage、EVM 余额增量与 undo journal 一起持久化，写 receipt，更新状态摘要；
   - 失败（revert / out-of-gas / 余额不足）：不写任何合约状态，只写失败 receipt。
3. 主链重组：`unApplyBlock` 调用 `XrcEngine.revert(txBlock)`，按 journal 逆序恢复每个被改动
   key 的前像、恢复余额、恢复状态摘要，删除 receipt。
4. 幂等性：同一交易区块在一条主链上只执行一次（`BI_MAIN_REF` 保护）；重组后重新应用会重新执行。

### 8.1 状态布局（`CONTRACT` 数据库）

| 前缀 | Key | Value |
|---|---|---|
| `0x01` | `addr20` | `nonce(8) + codeLen + code` |
| `0x02` | `addr20 + slot32` | 32 字节 storage 值 |
| `0x03` | `txHash32` | receipt（成功/失败、gasUsed、returnData、logs、error） |
| `0x04` | `txHash32` | undo journal（每个被改 key 的前像 + 余额前像 + 新旧状态摘要） |
| `0x05` | 名称 | `stateDigest` / `lastHeight` 等元数据 |

合约余额不在该库中：所有余额通过 `AddressStore` 的**原始原生单位**读写
（`getBalanceRaw` / `setBalanceRaw`），与 XDAG 账本共用同一份余额。

### 8.2 状态摘要（state digest）

每笔成功交易后：

```
newDigest = sha256(oldDigest || txHash || sorted(keyLen || key || valueLen || value) ...)
```

初始摘要为 32 字节 0。它不是区块头中的状态根，也不参与 PoW 共识，但可作为**跨节点一致性审计**
（`xdag_xrcStatus` 返回），并在重组时精确恢复。完整的 Merkle-Patricia 状态根是后续版本的工作项。

### 8.3 执行环境

| EVM 环境变量 | 取值 |
|---|---|
| `NUMBER` | 外层主块高度 |
| `TIMESTAMP` | 外层主块时间（转换为 Unix 秒） |
| `COINBASE` | 外层主块 coinbase 地址（20 字节） |
| `DIFFICULTY` | 外层主块难度（截断到 127 bit） |
| `GASLIMIT` | 配置的 `xrc.maxGasLimit` |
| `CHAINID`（如支持） | `xrc.chainId` |
| `BLOCKHASH` | 通过主链高度查询，越界返回 0 |

EVM 规格固定为 **Byzantium + Constantinople 扩展**（`CREATE2`、`SHL/SHR/SAR`、EIP-1283 净计量），
在 `XrcEngine.EVM_VERSION` 中常量声明。任何变更都必须通过协议升级。

## 9. 激活与兼容性

- 配置项（`xdag-*.conf`）：

```hocon
xrc.enabled = true
xrc.activationHeight = 3500000   # 主链高度；-1 表示永不激活
xrc.chainId = 22596
xrc.maxGasLimit = 10000000
xrc.maxPayloadChunks = 64
xrc.abortHeight = -1             # 仅测试网应急刹车
```

协议硬上限是代码常量：单笔 gas 上限 `10,000,000`，payload 链最多 `64` 块（26 KB）。
`xrc.maxGasLimit` / `xrc.maxPayloadChunks` 只影响本节点钱包/API 的构造与估算，校验始终使用协议上限，
因此运营者改小这两个值不会造成共识分歧。

- 主块高度 `height >= activationHeight` 时执行合约；之前一律按普通转账处理。
- `XrcService` 在构造交易前检查 `nextMainHeight >= activationHeight`，避免在激活前发布 XRC 交易。
- 旧节点（无 XRC）无法校验 payload 区块（它们没有针对“无签名区块”的防御性处理），会在激活高度后
  拒绝包含 XRC 交易的主块。这是**有意的硬分叉边界**：所有矿工/节点必须在激活高度前升级，
  否则会停在旧链上。详见 [XRC_Mainnet_Upgrade_Plan](XRC_Mainnet_Upgrade_Plan_zh.md)。
- 网络能力协商：启用 XRC 的节点在握手时额外声明 `SMART_CONTRACT` capability，便于监控与运维
  识别未升级节点。

## 10. RPC 接口

所有接口为 JSON-RPC 2.0 POST，方法前缀 `xdag_`。

| 方法 | 参数 | 说明 |
|---|---|---|
| `xdag_xrcStatus` | – | 激活高度、chainId、EVM 版本、payload 上限、状态摘要 |
| `xdag_getContractCode` | `address` | 已部署字节码（hex） |
| `xdag_getContractStorage` | `address`, `slot` | storage 槽值（32 字节 hex） |
| `xdag_getContractAccount` | `address` | nonce、codeSize、exists、原生单位余额 |
| `xdag_callContract` | `from`, `to`, `data`, `gas`, `value` | 只读调用（类似 `eth_call`），不落盘 |
| `xdag_getXrcReceipt` | `txHash` | receipt：success、gasUsed、returnData、logs、error |
| `xdag_estimateContractGas` | `from`, `to`, `data`, `value` | gas 估算（含 12.5% + 5000 余量） |
| `xdag_personal_deployContract` | `initCodeHex`, `gas`, `value`, `passphrase` | 用节点默认钱包部署（返回 `[txAddress, contractAddress, txHashHex]`） |
| `xdag_personal_callContract` | `address`, `dataHex`, `gas`, `value`, `passphrase` | 用节点默认钱包调用（返回 `[txAddress, contractAddress, txHashHex]`） |

`address` 支持 Base58Check 或 `0x` + 40 hex；`txHash` 支持 `0x` + 64 hex 或 32 字节 Base58。

示例：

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

`deploy` / `call` 使用节点钱包默认私钥签名，自动计算下一 nonce，提交 payload 链（尾→头）后提交交易区块，
并广播给对等节点。返回交易哈希与预测的合约地址。

## 12. Java 集成 API

```java
Kernel kernel = ...;
XrcService service = new XrcService(kernel);

// 部署
XrcService.Submission deploy = service.deploy(
        key,                                 // ECKeyPair
        UInt64.valueOf(nextNonce),           // 下一交易 nonce
        1_000_000,                           // gasLimit
        0,                                   // value（原生单位）
        creationBytecode,                    // byte[]
        XAmount.ZERO);                       // 额外手续费
service.submit(deploy);

// 调用
XrcService.Submission call = service.call(
        key, UInt64.valueOf(nextNonce), contract20, calldata,
        500_000, 0, XAmount.ZERO);
service.submit(call);
```

只读查询：`kernel.getXrcEngine().call(from20, to20, data, gas, value, false)`。

## 13. 限制与已知问题（v1）

1. **无状态根共识**：state digest 只用于审计/重组恢复，未写入主块头；跨节点一致性依赖运维比对。
2. **gas 不市场化**：gasPrice 固定为 0，手续费按 payload 区块数量线性收取；anti-spam 强度有限。
3. **合约大小上限 26 KB（64 区块）**：`xrc.maxPayloadChunks` 可下调，不能超过协议常量 64；
   更复杂的合约可用代理模式（Proxy）拆分实现。
4. **旧节点硬分叉**：未升级节点无法处理 payload 区块，激活后会停止跟随主链。
5. **快照兼容**：激活高度必须晚于快照高度；激活前不存在合约交易，因此从激活前的快照启动时
   `CONTRACT` 库为空是正确的。**v1.0.0 的快照工具尚不包含 `CONTRACT` 库**：激活后制作的快照
   不包含合约状态，必须手工复制 `CONTRACT` 目录，或在后续版本中使用支持合约状态的快照工具。
   生产环境建议只在激活高度之前制作快照，之后依靠完整区块重放。
6. **单条 payload 链**：一笔交易只允许一个链头；批量合约调用需拆成多笔交易。
7. **EVM 版本固定**：暂不支持 London/Berlin 之后的 opcode 与费用规则；升级需硬分叉。
8. **崩溃一致性**：合约状态库使用 RocksDB WriteBatch；余额库与合约库不在同一事务中，
   极端断电窗口依赖 journal 前像恢复（启动时自动清理未应用的 journal）。

## 14. 未来工作

- 状态根（Merkle-Patricia / Verkle）写入主块，实现轻客户端验证；
- 按 gas 计价的费用市场与退款；
- ERC-20/721 标准注册表与浏览器索引；
- 合约事件索引（logs 目前存放在 receipt 中，可另建按地址/主题的索引库）；
- 跨链桥、Oracle（对应 README 的 Prosperity 阶段）。

---

## 附：最小部署示例

init code（返回运行时代码 `602a60005260206000f3`，即调用返回 42）：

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

部署真实 ERC-20（`src/test/resources/solidity/erc20.con`，约 6.4 KB，16 个 payload 区块）的完整流程
见 `XrcIntegrationTest#testDeployBundledErc20AndQueryIt`。
