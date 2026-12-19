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
| 20 | 8 | gasPrice | 以原生单位/gas 表示的出价；必须为正且不低于所在主块的 base fee |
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

### 5.2 Gas 市场

XRC **没有传统的固定最低 gas 费**，用户可以自由出价，但协议设置 100 原生单位/gas 的 base fee
下限。合约交易支付 `gasUsed × gasPrice`；base fee 部分销毁，只有高于 base fee 的 tip 支付给主块
矿工。base fee 在一个主块内固定，并根据该主块实际消耗的聚合 gas 调整。

协议常量（代码常量，不可配置）：

| 常量 | 值 | 含义 |
|---|---:|---|
| `BLOCK_GAS_LIMIT` | 30,000,000 | 单个主块内所有合约交易的聚合 gas 上限 |
| `BLOCK_GAS_TARGET` | 15,000,000 | 目标用量（50%）；达到目标时 base fee 不变 |
| `INITIAL_BASE_FEE` | 200 原生单位/gas | 激活时的 base fee（21,000 gas 约 0.000978 XDAG） |
| `MIN_BASE_FEE` | 100 原生单位/gas | 防止市场衰减到零的下限 |
| `MAX_BASE_FEE` | 10,000,000 | 协议上限 |
| `BASE_FEE_CHANGE_DENOMINATOR` | 8 | 每块 base fee 最多变化 12.5% |
| `MAX_GAS_PRICE` | 1,000,000,000 | 单 gas 最高出价 |
| `PAYLOAD_GAS_PER_BYTE` | 68 gas/字节 | payload 数据按非零 calldata 计价 |
| `PAYLOAD_BLOCK_GAS` | 每个 payload 区块 28,288 gas | 416 payload 字节 × 68 gas |
| `DEFAULT_MAX_GAS_LIMIT` | 10,000,000 | 单笔交易 gas 上限 |

base fee 调整（每个主块，在所有合约交易执行完成后）：

```
target = 15,000,000
if gasUsed == target: next = baseFee
if gasUsed > target:  next = baseFee + max(1, baseFee * (gasUsed - target) / target / 8)
if gasUsed < target:  next = baseFee - max(1, baseFee * (target - gasUsed) / target / 8)
next = clamp(next, MIN_BASE_FEE, 10,000,000)
```

区块 `H` 使用的 base fee 在区块开始时固定，并随该区块的 gas 用量一起持久化。主链重组会恢复
前一区块的值。每笔费用中的 base fee 部分销毁，只有高于 base fee 的 tip 支付给矿工（EIP-1559 风格）；
没有 coinbase 的主块销毁全部费用。

打包与结算规则：

- 交易必须通过完整准入校验：payload 链、信封哈希、版本、链 ID、sender 与 nonce 均有效；非法
  XRC remark 会被拒绝，不能回退为免费账本转账；
- 账本 INPUT/OUTPUT 金额必须全部为零；合约价值只由信封携带，失败时随 EVM 帧回滚；
- `gasPrice` 必须为正，且不低于应用该交易的主块的 base fee；
- 交易 gas limit 必须能放进主块剩余的聚合 gas 预算；一个主块内所有合约交易的 gasUsed 之和
  不得超过 30,000,000；
- 固有成本 = EVM 基础成本（CALL 21,000，CREATE 53,000）+ 80 字节信封头（每字节 4/68 gas）+
  calldata（零字节 4 gas，非零字节 68 gas）+ payload 按 68 gas/字节 + 顶层 calldata 内存扩展；
  gas limit 必须覆盖该成本；
- 执行开始时发送方余额必须覆盖 `value + gasLimit × gasPrice`；执行器先冻结最大 gas 费用，
  按出价退还未使用的 gas。实际消耗的 `gasUsed × gasPrice` 中，base fee 部分销毁，tip 支付给主块
  coinbase；
- revert 或 out-of-gas 时合约状态与转账回滚，但已消耗的 gas 仍然要支付（以太坊语义）；
- 出价低于 base fee、主块聚合 gas 超限、固有 gas 不足或余额不足时，交易失败且**不收取**
  gas 费（矿工打包了无法执行的交易）；
- 未使用的 gas 按出价退还；实际消耗 gas 的 base fee 部分销毁；
- 普通 XDAG 转账仍使用 0.1 XDAG 的固定账本费，不属于 gas 市场。

base fee 为 200 原生单位/gas 时的费用示例（忽略 ±12.5% 调整）：

| gasUsed | 费用（原生单位） | 费用（XDAG） |
|---:|---:|---:|
| 21,000 | 4,200,000 | 0.000978 |
| 200,000 | 40,000,000 | 0.00931 |
| 1,000,000 | 200,000,000 | 0.0466 |
| 10,000,000 | 2,000,000,000 | 0.4657 |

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

**同步**：payload 区块先进入有界内存池，在有效交易引用该链之前**不会**写入 `BlockStore`，
也不会被转发；缓冲期间按哈希响应 peer 请求，交易连接时再提升为持久化区块。这样无签名数据不会
免费占用持久化存储和转发带宽。交易区块引用链头；其他节点同步交易区块时发现缺失的父区块，会按
标准 `NO_PARENT` 流程拉取整条链。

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

### 7.1 地址方案与 ecrecover

- XDAG 账户地址是 20 字节的 `sha256hash160(压缩公钥)`，对外以 Base58Check 展示，并非以太坊的
  keccak 地址。
- 合约地址采用上一节所列的以太坊 `CREATE`/`CREATE2` 规则，因此同一个 20 字节空间同时容纳
  XDAG 账户地址和 keccak 推导出的合约地址。
- `ecrecover` 预编译合约（`0x01`）遵循以太坊语义：返回
  `keccak256(未压缩公钥)[12:]`，要求 `v` 的高 31 字节为零且仅接受 `v = 27/28`，否则返回空数据。
  因此它**不会**返回 XDAG 账户地址。合约不得用 `ecrecover` 来授权 XDAG 账户，授权层是 XDAG
  区块签名。
- `msg.sender`、`tx.origin` 以及 `address` 值都是信封携带的 20 字节地址，即上述 XDAG 账户/合约地址。

## 8. 执行语义

1. 交易区块被主块（直接或经 link 块间接）引用，`BlockchainImpl.applyBlock` 完成：
   INPUT 扣款、OUTPUT 入账、nonce 更新、`BI_APPLIED` 标记。
2. 随后调用 `XrcEngine.apply(txBlock, mainBlock, blockContext)`：
   - 主块高度 `< activationHeight` → 不执行（按普通 XDAG 转账处理）；
   - 解析 REMARK，重建 payload 链，校验哈希/版本/链 ID/sender/nonce/gas 上限；
   - 校验 gas 出价是否达到主块 base fee，以及交易 gas limit 是否放得进主块剩余聚合 gas 预算；
   - 用 `XrcRepository`（EVM `Repository` 的日志化实现）执行 EVM：
     - `CREATE`：执行 init code，返回的 runtime code 存入合约账户；
     - `CALL`：加载目标 code 执行，支持内部 CALL/CREATE/DELEGATECALL/CREATE2；
   - 成功：把合约状态、storage、EVM 余额增量（含支付给主块 coinbase 的 gas 费）与 undo journal
     一起持久化，写 receipt，更新状态摘要；
   - 失败（revert / out-of-gas）：不写合约状态，但持久化已消耗的 gas 支付并写失败 receipt；
     不合格交易（出价低于 base fee、主块 gas 超限、固有 gas 或余额不足）失败且不收取 gas 费。
3. 主链重组：`unApplyBlock` 对已应用的 XRC 交易调用 `XrcEngine.revert(txBlock)`。有状态变化的
   交易按 journal 逆序恢复每个被改动 key 的前像、余额和状态摘要，并删除 receipt；没有状态变化的
   失败交易只删除 receipt；其他区块没有 journal，回滚时忽略。
4. 幂等性：同一交易区块在一条主链上只执行一次（`BI_MAIN_REF` 保护）；重组后重新应用会重新执行。

### 8.1 状态布局（`CONTRACT` 数据库）

| 前缀 | Key | Value |
|---|---|---|
| `0x01` | `addr20` | `nonce(8) + codeLen + code` |
| `0x02` | `addr20 + slot32` | 32 字节 storage 值 |
| `0x03` | `txHash32` | receipt（成功/失败、gasUsed、gasPrice、feePaid、feeBurned、minerFee、returnData、logs、error） |
| `0x04` | `txHash32` | undo journal（每个被改 key 的前像 + 余额前像 + 新旧状态摘要） |
| `0x05` | 名称 | `stateDigest` / `lastHeight` / `currentBaseFee` / `baseFee/<height>` / `gasUsed/<height>` 等元数据 |
| `0x06` | `height + txHash32` | journal 高度索引，用于清理超过 256 块重组窗口的记录 |
| `0x07` | `height + txHash32` | receipt 高度索引，用于清理 8,192 个主块之前的回执 |

合约余额不在该库中：所有余额通过 `AddressStore` 的**原始原生单位**读写
（`getBalanceRaw` / `setBalanceRaw`），与 XDAG 账本共用同一份余额。

### 8.2 状态摘要（state digest）

每笔成功交易后：

```
newDigest = sha256(oldDigest || txHash
    || sorted(keyLen || key || valueLen || value) ...          # 合约状态
    || "balance" || count(4) || sorted(addrLen || addr || valueLen || value) ...  # 余额变化
    || "receipt" || receiptLen(4) || receipt)                 # 含返回数据与 logs 的 receipt
```

每个区段都带长度前缀（删除的 key 使用 `valueLen = -1`），因此不同状态不会产生相同摘要。余额变化
与 receipt 被有意混入：即使两个节点的账户/存储完全相同，只要余额或 receipt 不同，摘要就必须不同。

主块完成时还会追加 gas 市场结果：

```
newDigest = sha256(oldDigest || "gas" || height(8) || gasUsed(8) || baseFee(8) || nextBaseFee(8))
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
| `GASLIMIT` | 主块聚合 gas 上限（`30,000,000`） |
| `CHAINID`（如支持） | `xrc.chainId` |
| `BLOCKHASH` | 通过主链高度查询，越界返回 0 |

EVM 规格固定为 **Byzantium + Constantinople 扩展**（`CREATE2`、`SHL/SHR/SAR`、EIP-1283 净计量），
在 `XrcEngine.EVM_VERSION` 中常量声明。任何变更都必须通过协议升级。

### 8.4 准入与 fail-stop

交易进入主链前，节点会检查：

1. remark/信封版本、操作码、哈希承诺、chain id 与 payload 大小；
2. `gasLimit >= intrinsicGas(envelope, chunkCount)` 且 `gasLimit <= 10,000,000`；
3. 信封 sender 等于唯一的 INPUT 地址，信封 nonce 等于交易 nonce；
4. 区块自身签名覆盖账户输入，且在 `NO_PARENT` 路径之前检查，未签名数据会被拒绝而不会触发
   `GET_BLOCK`；
5. 发送方余额 >= `value + gasLimit * gasPrice`，执行时 `gasPrice >= baseFee`。

payload 区块到达时不会写入区块库；它们只进入有界 payload 池，直到有效交易引用该链时才持久化。
提升是原子的：必须所有分块都可用才开始写入，且完整链未持久化成功就不会保存交易区块。该池同时
限制区块数、字节数与固定表项数，为每个对等节点设置配额，并对已知交易引用的 payload 链固定
60 秒。一个主块最多包含 256 个 payload 分块，单个发送者最多 128 个；已提升的 payload 链会一直
跟踪到交易被主块应用；若交易区块已不存在，则在 512 个区块后连同其 payload 区块一起回收；若交易区块
仍在，则停止跟踪但保留其数据。

当合约状态不再可信（成功或付费交易的 undo journal 缺失、gas digest 缺失、journal 无法恢复、应用时
payload 数据缺失、应用时引用区块缺失、回滚或提交失败）时，引擎会写入持久化的 `stateCorrupted`
标记，拒绝区块导入、停止出块、禁用 XRC RPC，并在节点从干净快照重新同步之前拒绝再次启动。普通
区块、payload 区块以及没有状态变化的失败交易没有 journal，回滚时忽略。

### 8.5 状态增长、存储押金与归档模式

合约状态在创建时付费：交易按新增代码或存储的净字节数支付可退还押金，每字节 `100,000` 原生单位
（每个新存储槽 32 字节）；槽被清零或代码缩小时退还相同金额。押金由协议持有，记录在
`storageDepositPool` 元数据键下。扣费上限为支付 gas 后剩余的余额，因此不会让已执行的交易失败。

非归档节点的保留策略：回执保留 8,192 个主块，undo journal 保留 256 块重组窗口，gas 市场记录与
状态摘要各保留 1,024 块。`xrc.archive = true` 会关闭所有裁剪，适用于归档/浏览器节点。

## 9. 激活与兼容性

- 配置项（`xdag-*.conf`）：

```hocon
xrc.enabled = true
xrc.activationHeight = 3500000   # 主链高度；-1 表示永不激活
xrc.chainId = 22596
xrc.maxGasLimit = 10000000
xrc.maxPayloadChunks = 64
xrc.abortHeight = -1             # 仅测试网应急刹车
xrc.archive = false              # 保留全部历史（归档/浏览器节点）
```

协议硬上限是代码常量：单笔 gas 上限 `10,000,000`，主块聚合 gas 上限 `30,000,000`，payload 链最多
`64` 块（26 KB），以及 §5.2 描述的 base fee 参数。`xrc.maxGasLimit` / `xrc.maxPayloadChunks` 只影响
本节点钱包/API 的构造与估算，校验始终使用协议上限，因此运营者改小这两个值不会造成共识分歧。

- 主块高度 `height >= activationHeight` 时执行合约；之前一律按普通转账处理。
- `XrcService` 在构造交易前检查 `nextMainHeight >= activationHeight`，避免在激活前发布 XRC 交易。
- 旧节点（无 XRC）无法校验 payload 区块（它们没有针对“无签名区块”的防御性处理），会在激活高度后
  拒绝包含 XRC 交易的主块。这是**有意的硬分叉边界**：所有矿工/节点必须在激活高度前升级，
  否则会停在旧链上。详见 [XRC_Mainnet_Upgrade_Plan](XRC_Mainnet_Upgrade_Plan_zh.md)。
- 快照启动：快照包包含 `BLOCKS`、`ADDRESS`、`CONTRACT` 三个目录，以及最后写入的
  `manifest.properties`。启动时拒绝不完整快照（缺少清单）、高度与配置不一致的快照，以及
  `lastHeight` 与快照高度不一致的 `CONTRACT` 数据库。快照高度会持久化到 INDEX 数据库，之后
  的启动会与持久化状态比对，而不只依赖配置。
- 网络能力协商：启用 XRC 的节点在握手时额外声明 `SMART_CONTRACT` capability，便于监控与运维
  识别未升级节点。

## 10. RPC 接口

所有接口为 JSON-RPC 2.0 POST，方法前缀 `xdag_`。

| 方法 | 参数 | 说明 |
|---|---|---|
| `xdag_xrcStatus` | – | 激活高度、chainId、EVM 版本、base fee、主块 gas 上限/目标、上一主块 gas 用量、payload 上限、状态摘要 |
| `xdag_gasPrice` | – | 当前 base fee、建议 gasPrice、主块 gas 上限/目标、上一主块 gas 用量 |
| `xdag_getContractCode` | `address` | 已部署字节码（hex） |
| `xdag_getContractStorage` | `address`, `slot`, `[blockTag]` | storage 槽值（32 字节 hex） |
| `xdag_getContractAccount` | `address`, `[blockTag]` | nonce、codeSize、exists、原生单位余额 |
| `xdag_callContract` | `from`, `to`, `data`, `gas`, `value`, `[blockTag]` | 只读调用（类似 `eth_call`），不落盘 |
| `xdag_getXrcReceipt` | `txHash` | receipt：success、gasUsed、gasPrice、feePaid、feeBurned、minerFee、returnData、logs、error |
| `xdag_estimateContractGas` | `from`, `to`, `data`, `value` | gas 估算（含 12.5% + 5000 余量） |
| `xdag_personal_deployContract` | `initCodeHex`, `gas`, `gasPrice`, `value` | 用节点默认钱包部署（返回 `[txAddress, contractAddress, txHashHex]`） |
| `xdag_personal_callContract` | `address`, `dataHex`, `gas`, `gasPrice`, `value` | 用节点默认钱包调用（返回 `[txAddress, contractAddress, txHashHex]`） |

`address` 支持 Base58Check 或 `0x` + 40 hex；`txHash` 支持 `0x` + 64 hex 或 32 字节 Base58。
`blockTag` 接受 `latest`、`pending`、`safe`、`finalized` 或当前主链高度。XDAGJ 只保留一份已提交状态，
历史高度会返回明确错误而不是主链状态。

### 10.1 运维安全

RPC 服务默认只绑定回环地址；绑定非回环地址时必须同时启用 TLS 并配置 bearer token。每个来源地址都有速率限制，
钱包签名方法（`xdag_personal_*`）使用更严格的配额（`rpc.rateLimit.personalPerSecond`，默认 5 次/秒，突发 10 次），
连续认证失败会锁定来源地址。CORS 默认关闭，只有 `rpc.http.corsOrigins` 中列出的源才能从浏览器访问。
JSON-RPC 不再接受钱包口令：请在本地解锁节点钱包（或使用 `XDAGJ_WALLET_PASSWORD`），由 bearer token 授权调用。
内部错误只返回通用的 `Internal error`。
合约地址、交易哈希、存储槽、calldata 与 init code 格式错误时返回 `-32602` invalid params；
`xdag_estimateContractGas` 因合约执行失败而无法估算时返回 `-32000`，并附带执行失败原因。

### 10.2 费用核算与矿工打包

`xdag_getXrcReceipt` 将 `feeBurned`（base fee，销毁）与 `minerFee`（支付给 coinbase 的小费）分开。
销毁金额会从 `ADDRESS.AMOUNT_SUM` 中扣除，因此 `xdag_getTotalBalance` 反映真实余额总和，
`xdag_getStatus.burnedSupply` 与 `getSupply` 报告扣除销毁后的供应量。存储押金的收取与退还会在
押金池与地址余额之间移动原生单位，并与销毁一起写入 journal，重组时可完整恢复所有计数。

矿工按有效小费 `(gasPrice - baseFee) * gasLimit` 排序待处理合约交易，并持续打包，
直到 gas 上限之和达到 30,000,000。装不下的交易保留到下一主块，而不会被丢弃或触发主块 gas 超限失败。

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
xdag> xrc deploy <initCodeHex> [gas] [gasPrice] [value]
xdag> xrc call <address> <dataHex> [gas] [gasPrice] [value]
xdag> xrc receipt <txHash>
```

`deploy` / `call` 使用节点钱包默认私钥签名，自动计算下一 nonce，提交 payload 链（尾→头）后提交交易区块，
并广播给对等节点。`gasPrice` 是原生单位/gas 的出价；省略时使用 `xdag_gasPrice.suggestedGasPrice`。
返回交易哈希、预测的合约地址以及该交易的最大 gas 成本。两条命令在签名前都会重新认证节点钱包：
以关闭回显的方式提示输入钱包口令（不会退化为明文回显读取），钱包未解锁时命令直接拒绝执行。

## 12. Java 集成 API

```java
Kernel kernel = ...;
XrcService service = new XrcService(kernel);

// 部署
XrcService.Submission deploy = service.deploy(
        key,                                 // ECKeyPair
        UInt64.valueOf(nextNonce),           // 下一交易 nonce
        1_000_000,                           // gasLimit
        250,                                 // gasPrice（原生单位/gas）
        0,                                   // value（原生单位）
        creationBytecode);                   // byte[]
service.submit(deploy);

// 调用
XrcService.Submission call = service.call(
        key, UInt64.valueOf(nextNonce), contract20, calldata,
        500_000, 250, 0);
service.submit(call);
```

只读查询：`kernel.getXrcEngine().call(from20, to20, data, gas, value, false)`。

## 13. 限制与已知问题（v1）

1. **无状态根共识**：state digest 只用于审计/重组恢复，未写入主块头；跨节点一致性依赖运维比对。
2. **gas 市场状态与重组窗口**：每主块 gas 用量与下一 base fee 在主块完成时混入状态摘要，并可在
   重组时恢复。journal 保留 256 个主块，receipt 保留 8,192 个主块。超过 journal 窗口的重组会在
   任何 unwind 之前被拒绝；恢复需要重新同步或使用一致的快照。
3. **矿工打包预算**：orphan 池按有效 tip 排序，并在主块 gas 预算以及每区块/每发送者 payload 预算内
   打包；装不下的交易留在队列中等待下一个区块。该选择不是完整的费用市场拍卖。
4. **合约大小上限 26 KB（64 区块）**：`xrc.maxPayloadChunks` 可下调，不能超过协议常量 64；
   更复杂的合约可用代理模式（Proxy）拆分实现。
5. **旧节点硬分叉**：未升级节点无法处理 payload 区块，激活后会停止跟随主链。
6. **快照兼容**：v1.0.0 的快照工具包含 `CONTRACT` 库，manifest 记录网络、XRC chain id 和合约状态
   摘要；启动时若合约库缺失、落后于快照高度或摘要不一致都会拒绝。激活前的快照中 `CONTRACT` 库为
   空是正常的，但要求激活高度高于快照高度。
7. **单条 payload 链**：一笔交易只允许一个链头；批量合约调用需拆成多笔交易。
8. **EVM 版本固定**：暂不支持 London/Berlin 之后的 opcode 与费用规则；升级需硬分叉。
9. **崩溃一致性**：合约状态库使用 RocksDB WriteBatch；余额库与合约库不在同一事务中，极端断电
   窗口依赖 journal 前像恢复。`beginBlock` 开始时就记录进行中的主块，因此空块在 `finishBlock` 前
   崩溃也能以零 gas 恢复，不会留下致命的 gas 市场高度缺口。持久化的 gas 市场高度一旦出现缺口即
   视为致命错误，不会用零 gas 区块填补。回滚失败、状态提交失败，或待恢复 journal 的新旧摘要都与
   当前摘要不匹配时，会设置持久的 `stateCorrupted` 标志，节点拒绝继续执行合约直到重新同步。

## 14. 未来工作

- 状态根（Merkle-Patricia / Verkle）写入主块，实现轻客户端验证；
- base fee 市场之上的进一步费用策略（例如 priority fee 拍卖）；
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

部署真实 ERC-20（`src/test/resources/solidity/erc20.con`，约 6.4 KB，16 个 payload 区块）的完整流程
见 `XrcIntegrationTest#testDeployBundledErc20AndQueryIt`。

---

## 附：集成契约（v1.0.0）

钱包、浏览器、矿池与 SDK 的接入清单：

- **地址格式**：账户与合约身份都是 20 字节。对外使用 Base58Check（26-33 个字符）展示；RPC 同时
  接受 `0x` + 40 位十六进制。合约地址按第 7 节的以太坊 `CREATE`/`CREATE2` 规则推导。
- **Nonce 语义**：nonce 按账户单调递增，从 1 开始。信封 nonce 必须等于交易区块 nonce；下一笔
  nonce 为 pending nonce + 1（节点钱包方法即按此计算）。跳号、复用或信封与交易不一致都会在执行前
  被拒绝。
- **Gas 单位**：gas 以“原生单位/gas”计价（1 XDAG = 2^32 原生单位）。单笔交易最多请求
  10,000,000 gas，单主块最多应用 30,000,000 gas，intrinsic gas 含每 payload 字节 68 gas。出价不得
  低于主块 base fee；base fee 部分销毁，只有小费支付给矿工。
- **Payload 提交顺序**：序列化信封，切分为最多 64 个区块，先提交 payload 区块（参考实现按尾→头
  顺序），再提交引用链头的交易区块。payload 只进入有界池，直到交易准入时才持久化；准入会原子地
  提升整条链，否则拒绝该交易。
- **回执确认**：轮询 `xdag_getXrcReceipt(txHash)` 直到 `found = true`。回执包含 `success`、
  `gasUsed`、`gasPrice`、`feePaid`、`feeBurned`、`minerFee`、`returnData`、`logs`、`error`。
  回滚交易在该区块内即最终确定，但保留返回数据与 logs 供诊断；确认深度由接入方自行决定。
- **最小 SDK 流程**：(1) 计算下一 nonce；(2) 构造并签名信封；(3) 提交 payload 链与交易区块；
  (4) 等待回执；(5) 通过 `xdag_callContract` / `xdag_getContractStorage` 读取状态。第 12 节的 Java
  示例与 `XrcIntegrationTest` 已端到端实现该流程。
