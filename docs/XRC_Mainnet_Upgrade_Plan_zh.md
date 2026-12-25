# XRC 主网升级方案（XDAGJ v1.0.0 硬分叉）

> [English](XRC_Mainnet_Upgrade_Plan.md) | [中文](XRC_Mainnet_Upgrade_Plan_zh.md)

> 本文给出把 XRC 智能合约层安全地部署到 XDAGJ 主网的完整方案：升级性质、激活高度计算、
> 各参与方操作手册、监控验证、应急预案与验收标准。
> 协议细节见 [XRC 智能合约规范](XRC_Smart_Contracts_zh.md)。

---

## 1. 升级性质

| 项目 | 结论 |
|---|---|
| 升级类型 | **共识层硬分叉**（按主链高度激活） |
| 是否修改区块二进制格式 | 否。仅使用保留字段类型 `0x0F`，但新增了 payload 区块语义 |
| 旧节点能否继续跟随主链 | **不能**。激活高度后，旧节点无法校验 payload 区块，会拒绝包含 XRC 交易的主块 |
| 是否产生新币 | 否。合约价值全部来自 XDAG 账本，单位与账本逐位一致 |
| 是否可单方面回滚 | 激活前可以；**激活后不可以**（合约状态已写入本地库，单方面回滚会与网络分叉） |
| 最低升级版本 | `v1.0.0`（本文档对应版本） |
| 网络能力标识 | `SMART_CONTRACT`（握手时声明，便于发现未升级节点） |
| gas 模型 | 用户 gas 竞价 + 确定性 base fee（下限 100，base fee 部分销毁）；主块聚合 gas 上限 |

**结论：必须在激活高度之前完成全网节点升级，否则未升级节点将在激活高度脱离主链。**

---

## 2. 共识关键参数（全网必须完全一致）

以下参数会进入交易有效性/执行路径，**任何节点取值不同都会导致状态分歧**：

| 参数 | 主网值 | 说明 |
|---|---:|---|
| `xrc.enabled` | `true` | 激活版本必须为 true |
| `xrc.activationHeight` | 发布时确定（见 §3） | 主链高度 |
| `xrc.chainId` | `22596` | 重放保护 |
| `xrc.abortHeight` | `-1` | **主网必须为 -1**，仅测试网允许设置 |
| EVM 版本 | `byzantium+constantinople` | 代码常量 `XrcEngine.EVM_VERSION` |
| 主块 gas 上限 | `30,000,000` | 代码常量，**不可配置**；一个主块内所有合约交易的聚合上限 |
| 主块 gas 目标 | `15,000,000` | 代码常量；达到目标时 base fee 不变 |
| 初始 base fee | `200` 原生单位/gas | 激活时生效（21,000 gas 约 0.000978 XDAG） |
| base fee 变化 | 每块最多 `12.5%`（`1/8`） | 代码常量 |
| base fee 上下限 | `100` / `10,000,000` 原生单位/gas | 代码常量；下限防止进入零费用状态 |
| base fee 销毁 | base fee 部分 100% 销毁 | 代码常量 `BURN_BASE_FEE`；只有 tip 支付给矿工 |
| payload gas 附加费 | 每个 payload 区块 `28,288` gas | 代码常量（`416` 字节 × `68` gas/字节） |
| 单笔 gas 上限 | `10,000,000` | 代码常量，**不可配置** |
| 协议 payload 上限 | `64` 块（26 KB） | 代码常量，**不可配置** |
| 单主块 payload 上限 | `256` 个分块 | 代码常量；一个主块内所有 XRC 交易的 payload 分块总数 |
| 单发送者单块 payload 上限 | `128` 个分块 | 代码常量；单个发送者不能用一个块填满 payload |
| 存储押金 | `100,000` 原生单位/字节 | 新增合约代码/存储的可退还押金，由协议持有 |

`xrc.maxGasLimit` / `xrc.maxPayloadChunks` 是**本地策略**（钱包/API 限制），代码会分别夹紧到
协议常量；即使运营者配置得更小，节点仍按协议上限校验交易，因此不会产生共识分歧。发布配置
仍建议统一填写 `10000000` / `64`，便于运维比对。

gas 市场状态（`baseFee`、按高度的 `baseFee/<height>` 与 `gasUsed/<height>`）是存放在 `CONTRACT`
库中的共识状态。主块 gas 用量与下一 base fee 在主块完成时混入状态摘要，并可在重组时恢复。journal
保留 256 个主块，receipt 保留 8,192 个，gas 市场记录与状态摘要保留 1,024 个；归档节点可设置
`xrc.archive = true` 保留全部历史。更深的回滚不能依赖 journal。

线协议版本升级为 **1**（硬分叉边界）。签名握手 client id 还会携带
`+xrc.<chainId>.<activationHeight>`；v1.0.0 节点会拒绝版本、`SMART_CONTRACT` capability 或分叉标识
不匹配的对等节点，避免在无法校验的情况下继续同步。

新节点同步不再依赖单个对等节点一直在线：仍在内存池中的 payload 区块会通过正常的 `BLOCKS_REPLY`
流发送；交易始终未进入主链的 payload 链会在 512 个区块后回收。

发布时必须提供**带校验和的配置文件**（例如 `xdag-mainnet.conf.sha256`），并在升级公告中公示。
节点启动时建议在监控中比对 `xdag_xrcStatus` 返回的上述值。

---

## 3. 激活高度如何确定

XDAG 主块平均周期约 **64 秒**（`MAIN_CHAIN_PERIOD` 对应一个 epoch）。因此：

```
H = H_announce + ceil(公告窗口秒数 / 64)
```

推荐参数：

| 阶段 | 窗口 | 说明 |
|---|---:|---|
| 测试网激活 | 公告后 3 天 | 允许热修复 |
| 主网代码冻结（RC） | 公告后 7 天 | 只接受安全修复 |
| 主网激活 | 公告后 **21~30 天** | 给矿池/交易所充足时间 |

示例（公告时主链高度 `H0 = 3,000,000`，30 天窗口）：

```
30 天 = 2,592,000 秒 / 64 ≈ 40,500 个主块
H = 3,000,000 + 40,500 = 3,040,500
```

注意：

1. 高度必须显著晚于最新快照高度（`snapshotHeight`），否则新节点从快照启动时无法重放合约状态。
   建议 `H ≥ snapshotHeight + 50,000`。v1.0.0 的快照工具已包含 `CONTRACT` 库，manifest 记录网络、
   XRC chain id 和合约状态摘要；启动时会拒绝来自其他网络或合约状态不一致的快照。
2. 高度宣布后**不得修改**；如需延期，只能发布新的硬分叉高度并在原高度前完成二次协调。
3. 测试网可先设 `activationHeight = 0`（已配置），主网发布配置中写入最终 `H`。

---

## 4. 分阶段实施计划

### 4.1 阶段 0：代码冻结与安全审查（T-45d ~ T-30d）

- [ ] 冻结 `io.xdag.evm` / `io.xdag.xrc` / `BlockchainImpl` 共识路径。
- [ ] 复核 EVM 版本与 `FeeSchedule` 常量（任何改动都是共识变更）。
- [ ] 复核 `XrcEngine` 的确定性：无系统时间/随机数/文件/网络调用；`TIMESTAMP` 取自区块。
- [ ] 复核 `unApplyBlock` 的回滚路径与 `unApplyBlock` 手续费对称性修复。
- [ ] 静态分析/模糊测试：payload 链、信封解码、RLP 地址派生、gas 边界。
- [ ] 第三方审计（EVM 内核来自成熟的 ethereumJ 分支，但仍需审计状态层与集成层）。

### 4.2 阶段 1：测试网（T-30d ~ T-14d）

测试网配置（`xdag-testnet.conf`）默认已启用 `activationHeight = 0`。

验收用例：

1. 两个以上测试网节点（不同机器）升级后状态摘要一致；
2. 部署 ERC-20（6.4 KB，16 个 payload 区块）并调用 `totalSupply` / `balanceOf`；
3. 构造 revert 交易、out-of-gas 交易，确认 receipt 失败且状态摘要不变；
4. 人为制造主链重组（断开网络后重连），确认合约状态回滚并可重新执行；
5. 旧版本节点在测试网加入，确认其在首个 XRC 交易后停止跟随（预期行为）；
6. 快照节点从激活前高度启动，确认 `CONTRACT` 库为空且能正常执行新交易。

### 4.3 阶段 2：主网影子演练（T-14d ~ T-7d）

- 使用主网数据快照在隔离环境启动私链，把 `activationHeight` 设置为影子高度，
  重放真实交易并验证：
  - 普通转账行为与主网一致；
  - 合约交易可执行；
  - 状态摘要可复现；
  - 节点重启后 journal 恢复逻辑正确（`recoverPendingJournals`）。
- 记录基准：部署 6.4 KB 合约的 gasUsed、区块传播延迟、`CONTRACT` 库增长。

### 4.4 阶段 3：发布候选（T-7d）

发布物：

```
xdagj-1.0.0.jar（或发行包）
xdag-mainnet.conf（xrc.enabled=true, activationHeight=H, chainId=22596）
xdag-mainnet.conf.sha256
SHA256SUMS（含 jar 与配置）
升级说明与回滚说明
```

发布公告必须包含：`H`、`H` 对应的预计 UTC 时间、最低版本、校验和、升级步骤、监控指标。

### 4.5 阶段 4：主网激活（T-0）

按 §5 的节点手册执行。激活高度到达后，矿工生产的每个主块都会执行 XRC 交易；
未升级节点会被拒绝，表现为同步停滞（`NO_PARENT` / `ERROR` 日志增多）。

### 4.6 阶段 5：激活后观察（T+0 ~ T+7d）

- 每 10 分钟比对一次状态摘要（至少 3 个独立节点）；
- 抽样验证合约交易 receipt；
- 监控 `CONTRACT` 库大小、写入延迟、内存；
- 确认区块生产、同步、交易历史、explorer 正常；
- 保留升级前快照与数据库备份至少 30 天。

---

## 5. 节点运营者操作手册

### 5.1 升级前检查（T-1d）

```bash
# 1. 记录当前版本与高度
xdag --version
curl -s http://127.0.0.1:10001 -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":1,"method":"xdag_blockNumber","params":[]}'

# 2. 备份
systemctl stop xdag
tar czf xdag-backup-$(date +%F).tgz <storeDir>/rocksdb/xdagdb <rootDir>/wallet
```

### 5.2 升级

```bash
# 3. 替换二进制/发行包，校验
sha256sum -c SHA256SUMS

# 4. 更新配置：确认以下值（由发布方提供）
#    xrc.enabled = true
#    xrc.activationHeight = <H>
#    xrc.chainId = 22596
#    xrc.maxGasLimit = 10000000
#    xrc.maxPayloadChunks = 64
#    xrc.abortHeight = -1

# 5. 启动
systemctl start xdag
journalctl -u xdag -f
```

启动日志中应出现：

```
XRC engine initialised: chainId=22596, activationHeight=<H>, evm=byzantium+constantinople,
stateDigest=0000...0000
XRC smart contracts ... （若 disabled 则为配置错误）
```

若 `CONTRACT` 库首次创建，`stateDigest` 应为 64 个 0；若库里已有数据（重启），摘要应保持上次值。

### 5.3 高度到达时验证

```bash
# 高度 >= H 后
curl -s http://127.0.0.1:10001 -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":1,"method":"xdag_xrcStatus","params":[]}'
```

确认：

- `enabled = true`，`activationHeight = <H>`，`evmVersion = byzantium+constantinople`；
- `lastAppliedHeight` 随主链增长；
- `baseFee`（不低于 `100`）、`suggestedGasPrice`、`blockGasLimit = 30000000`、`lastBlockGasUsed`
  可见且与其他节点一致；
- `stateCorrupted` 为 `false`；
- `stateDigest` 与公告的参考值/其他节点一致（首次交易前为全 0）。

### 5.4 常见问题排查

| 现象 | 可能原因 | 处理 |
|---|---|---|
| 日志 `XRC smart contracts are disabled` | 配置未启用/未替换 | 检查 `xrc.enabled` |
| `activationHeight=-1` | 配置未更新 | 检查发布配置 |
| 收到 `NO_PARENT` 且父块是 payload | 本地版本过旧 | 升级到 v1.0.0+ |
| `stateDigest` 与其他节点不一致 | 配置参数不一致 / 存在未升级节点混入 | 比对 §2 参数；检查网络 peer 版本 |
| `rejected: insufficient balance` 大量出现 | 钱包未按新手续费构造交易 | 升级钱包/使用 `XrcService` |
| 启动时报 `CONTRACT` 打开失败 | 磁盘/权限 | 检查 storeDir 权限与磁盘空间 |

---

## 6. 矿工与矿池

1. **升级截止**：必须在 `H` 前完成。矿池节点（`enableGenerateBlock=true`）如果未升级，
   在 `H` 后收到 XRC 交易会进入 `NO_PARENT` 队列，无法把该交易打包进主块，
   算力会浪费在旧链上。
2. **Stratum 协议不变**，矿机无需升级；只需升级矿池后端。
3. **主块生产不变**：XRC 执行发生在主块应用阶段（`applyBlock`），不改变 PoW 计算。
4. **收益**：合约交易手续费仍按既有规则进入主块，矿工收益随合约交易量增长。
5. **gas 预算打包**：主块 gas 上限为 `30,000,000`；在剩余预算内打包合约交易，并优先选择
   `gasPrice` 更高的交易。放不下的交易会确定性失败且不收费。监控 `xdag_gasPrice.lastBlockGasUsed`。
6. **准入与 payload 策略**：非法 XRC remark（包括伪造 `XRC1` 备注）会被拒绝；XRC 交易账本金额必须
   为零；无签名 payload 区块只在内存中缓冲，直到有效交易引用。矿工不应期待 payload 在交易之前
   已被持久化。
7. **建议**：在主网高度 `H - 1000` 时确认矿池节点版本、`xdag_xrcStatus` / `xdag_gasPrice` 与
   对等连接正常；在 `H` 后前 100 个主块安排值守。

---

## 7. 钱包 / 交易所 / RPC 集成方

### 7.1 钱包

- 普通转账：无需改动。
- 合约部署/调用：
  - 使用 `XrcService`（Java）或按 [XRC 智能合约规范](XRC_Smart_Contracts_zh.md) §3/§4/§6 自行构造；
  - nonce = 账户当前 `txQuantity + 1`；
  - 手续费：没有固定账本费；使用 `gasPrice ≥ baseFee` 出价，实际支付 `gasUsed × gasPrice`；
  - 合约地址 = `keccak256(rlp(sender, txNonce))[12:]`（注意 XDAG 的 nonce 语义，见规范 §7）；
  - 金额单位 = 原生单位（1 XDAG = 2^32），见规范 §5；
  - 用 `xdag_gasPrice` 获取 `baseFee` / `suggestedGasPrice` / 主块 gas 上限。
- 交易确认：先提交 payload 链（尾→头），再提交交易区块；等待主块引用后，用
  `xdag_getXrcReceipt` 查询执行结果。

### 7.2 交易所 / 托管

- 升级节点与 RPC 客户端；
- 不要把“交易已上链”当作“合约调用成功”：必须检查 receipt 的 `success` 字段；
- 合约充值地址是普通 XDAG 地址（Base58），充值到合约地址等同于向合约转账，是否入账由合约逻辑决定；
- 提现仍走普通 XDAG 交易，不受 XRC 影响。

### 7.3 Explorer / 数据平台

- 新增展示：payload 区块（magic `XDAGXRC1`）、XRC 交易、合约创建、receipt、日志；
- 合约地址展示为 Base58，同时提供 `0x` 形式便于 EVM 工具使用；
- 建议索引 `CONTRACT` 库的 receipt 表（前缀 `0x03`）。

---

## 8. 激活日检查清单

### T-30d
- [ ] 公告升级高度 `H`、版本、校验和、升级窗口
- [ ] 测试网完成 §4.2 全部验收
- [ ] 发布节点/矿池/钱包升级指南

### T-14d
- [ ] 统计未升级节点（`SMART_CONTRACT` capability 缺失）
- [ ] 影子演练完成，记录基准数据
- [ ] 交易所/钱包确认升级计划

### T-7d
- [ ] 发布 RC 与配置校验和
- [ ] 再次公告 `H` 与预计时间
- [ ] 准备回滚包（v0.8.5 二进制 + 升级前数据库备份）

### T-1d
- [ ] 所有核心节点/矿池完成升级
- [ ] 监控面板就绪（高度、版本、摘要、错误日志、CONTRACT 库大小）
- [ ] 值班表确认

### T-0（高度到达）
- [ ] 观察首个含 XRC 交易的主块是否被全网接受
- [ ] 比对 3 个以上节点 `stateDigest`
- [ ] 验证 `xdag_getXrcReceipt` 返回成功
- [ ] 观察 `NO_PARENT` / `ERROR` 日志是否异常升高

### T+1h / T+1d / T+7d
- [ ] 摘要持续一致
- [ ] 合约交易吞吐/延迟正常
- [ ] 无常量级回滚/重组异常
- [ ] 发布升级复盘报告

---

## 9. 监控与验证

### 9.1 关键指标

| 指标 | 来源 | 告警阈值 |
|---|---|---|
| 节点版本 / capability | 握手信息 | 主网 `H` 后出现无 `SMART_CONTRACT` 的 peer |
| `xdag_xrcStatus.stateDigest` | RPC | 与其他节点不一致 |
| `xdag_gasPrice.baseFee` | RPC | 与其他节点不一致 |
| `lastBlockGasUsed` / 主块 gas 上限 | RPC | 持续高于目标 / 频繁出现 "block gas limit exceeded" 失败 |
| `lastAppliedHeight` 与主链高度差 | RPC | > 10 个主块 |
| `CONTRACT` 库大小/写入延迟 | 系统监控 | 突增或写延迟 > 500ms |
| XRC 失败率（receipt.success=false） | receipt 抽样/索引 | 持续 > 30% |
| `NO_PARENT` / `ERROR` 日志 | 日志 | 激活后持续升高 |

### 9.2 状态摘要比对脚本（示例）

```bash
for url in http://node1:10001 http://node2:10001 http://node3:10001; do
  curl -s "$url" -H 'Content-Type: application/json' \
    -d '{"jsonrpc":"2.0","id":1,"method":"xdag_xrcStatus","params":[]}' \
  | jq -r '.result.stateDigest + "  " + (.result.lastAppliedHeight|tostring) + "  " + "'"$url"'"'
done | sort
```

base fee 比对：

```bash
for url in http://node1:10001 http://node2:10001 http://node3:10001; do
  curl -s "$url" -H 'Content-Type: application/json' \
    -d '{"jsonrpc":"2.0","id":1,"method":"xdag_gasPrice","params":[]}' \
  | jq -r '(.result.baseFee|tostring) + "  " + (.result.blockGasLimit|tostring) + "  " + "'"$url"'"'
done | sort
```

所有行除 URL 外应完全一致。发现分歧时：

1. 立即停止该节点出块/对外提供 RPC；
2. 比对 §2 共识参数与二进制校验和；
3. 从最近一致高度的备份恢复，重放区块；
4. 若无法恢复，保留现场（数据库、日志）并上报。

---

## 10. 回滚与应急

### 10.1 激活前（`height < H`）

- 可随时回退到 v0.8.5：配置 `xrc.enabled=false` 或直接使用旧二进制；
- 旧版数据库中没有 `CONTRACT` 库，回退无副作用。

### 10.2 激活后（`height >= H`）

- **禁止单节点回滚**：合约状态已写入本地库，回滚会与网络状态分叉；
- 正确做法：
  1. 若发现的是**实现 bug 但共识规则可接受**：发布修复版本，按新的硬分叉高度协调；
  2. 若发现的是**安全漏洞**：冻结合约相关 RPC（不停止出块），发布紧急补丁，
     由社区决定是否在新的 `activationHeight + Δ` 执行状态修正；
  3. `xrc.abortHeight` **不是回滚工具**：它只会让设置该参数的节点停止执行合约，
     造成与其他节点的分歧。主网配置必须保持 `-1`；只有测试网在明确协调时使用。
- 数据库恢复：`CONTRACT` 库可从备份恢复后重放激活高度之后的区块；必须保证
  `ADDRESS` 库与 `BLOCK` 库同时恢复，否则 journal 前像与余额不一致。

### 10.3 发布后发现的兼容性问题

- 旧节点无法跟随新链是**预期行为**，不是故障；
- 如果大量节点未升级，应推迟激活高度（发布新的 `H'`），而不是回滚已升级节点。

---

## 11. 兼容性矩阵

| 组件 | v0.8.5（旧） | v1.0.0（新） |
|---|---|---|
| 区块同步（激活前） | ✅ | ✅ |
| 区块同步（激活后） | ❌ 停在 `H-1` | ✅ |
| 普通转账 | ✅ | ✅ |
| XRC 部署/调用 | ❌ | ✅ |
| RPC `xdag_*` 既有方法 | ✅ | ✅ |
| RPC `xdag_xrc*` / `xdag_*Contract*` | ❌（method not found） | ✅ |
| CLI `xrc` | ❌ | ✅ |
| 快照节点 | ✅ | ✅（激活高度 > 快照高度） |
| 交易历史/Explorer | ✅ | ✅（需升级以展示合约） |

---

## 12. 验收标准

主网升级视为成功当且仅当：

1. `H` 之后连续 **10,000 个主块**由升级节点正常生产与同步；
2. ≥ 3 个独立运营者的 `stateDigest` 在每个采样点完全一致；
3. 至少完成 **100 笔**真实合约交易（部署 + 调用），receipt 成功率与预期一致；
4. 主链重组（若发生）后合约状态可正确回滚并重新执行；
5. 无因 XRC 导致的主链停滞、账本余额异常或状态分歧；
6. 交易所/钱包的合约交易查询与入账正常；
7. `baseFee` 与主块 gas 用量在全网保持一致，gas 费回执（gasPrice/feePaid）正确。

---

## 13. 主网配置模板

```hocon
# ---- XRC smart contracts (consensus critical, do not tune) ----
xrc.enabled = true
xrc.activationHeight = <H>       # 见 §3，发布时写入并公示
xrc.chainId = 22596
xrc.maxGasLimit = 10000000
xrc.maxPayloadChunks = 64
xrc.abortHeight = -1
```

测试网 / 开发网：

```hocon
xrc.enabled = true
xrc.activationHeight = 0
xrc.chainId = 22597   # testnet, devnet 用 22598
xrc.maxGasLimit = 10000000
xrc.maxPayloadChunks = 64
xrc.abortHeight = -1
```

---

## 14. 联系与责任

- 协议问题：XDAGJ 开发者（xdagj@xdag.io）
- 安全漏洞：请勿公开讨论，私信上述邮箱
- 升级协调：矿池、交易所、浏览器运营方共同确认 §8 清单
