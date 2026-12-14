# XDAGJ 命令行界面钱包教程

> [English](XDAGJ_Cli_Wallet_en.md) | [中文](XDAGJ_Cli_Wallet_zh.md)

本节介绍与钱包相关的 'xdag-cli' 命令。

如果你想了解 XDAG 钱包的结构，可以使用 “xdag-cli” 钱包命令，如下所示。

- **请注意，务必妥善保管钱包密码和助记词。一旦丢失将无法找回。**
- **该钱包仍处于测试阶段，可能存在安全问题、资产损失或其他未知问题。**

----------

- [系统环境](#系统环境)
- [使用](#使用)

----------

## 系统环境

```yaml
     JDK: v21
     Script: xdag.sh
       Jar: xdagj-0.x.y-executable.jar
```

示例：
```shell
xdager@localhost xdag_full_node % java --version
openjdk version "21.0.5" 2024-10-27 LTS
OpenJDK Runtime Environment (build 21.0.5+1-LTS)
OpenJDK 64-Bit Server VM (build 21.0.5+1-LTS, mixed mode, sharing)
xdager@localhost xdag_full_node % mkdir -p /usr/local/xdag_full_node && cd /usr/local/xdag_full_node
xdager@localhost xdag_full_node % pwd
/usr/local/xdag_full_node
xdager@localhost xdag_full_node % chmod +x xdag.sh
xdager@localhost xdag_full_node % ll
total 95464
drwxr-xr-x   4 xdager  wheel       128  5 24 14:22 .
drwxr-xr-x  16 xdager  wheel       512  5 24 14:21 ..
-rwxr-xr-x   1 xdager  wheel       275  5 24 14:21 xdag.sh
-rw-r--r--   1 xdager  wheel  48869970  5 24 14:21 xdagj-0.8.0-executable.jar
```

## 使用

### 账户

本节介绍 xdag 账户的初始化与创建，以及其他与账户相关的功能。

#### 初始化

“init” 功能为 HDWallet 创建初始助记词。请牢记该助记词，以便日后恢复钱包。该钱包遵循 BIP44 标准（[BIP44](https://github.com/bitcoin/bips/blob/master/bip-0044.mediawiki)），并使用 [XDAG CoinType](https://github.com/satoshilabs/slips/blob/master/slip-0044.md)。

```yaml
m / purpose' / coin_type' / account' / change / address_index
```

```yaml
purporse': 固定值 44'，表示 BIP44
coin_type': 表示币种，可兼容多种货币，例如 BTC 为 0'，ETH 为 60'，XDAG 为 586'

btc: m/44'/0'/0'/0
eth: m/44'/60'/0'/0
xdag: m/44'/586'/0'/0
```

```shell
xdager@localhost xdag_full_node % ./xdag.sh --account init
EnterNewPassword:
ReEnterNewPassword:
HdWallet Initializing...
HdWallet Mnemonic:smoke that notice super program endless culture bubble trial pass annual rule
HdWallet Mnemonic Repeat:smoke that notice super program endless culture bubble trial pass annual rule
HdWallet Initialized Successfully!
```

#### 创建

请注意，“create” 操作必须在 “init” 操作之后执行；该操作遵循 BIP32 标准（[BIP32](https://github.com/bitcoin/bips/blob/master/bip-0032.mediawiki)）和 [BIP44](https://github.com/bitcoin/bips/blob/master/bip-0044.mediawiki) 标准。

```shell
xdager@localhost xdag_full_node % ./xdag.sh --account create
Please enter your password:
New Address:89fc1798f2e39687f566db6c02838990206978be
PublicKey:0092909df115b0646f5f771a0505c9c55cc875aeea2a440b7dd11afbd54b350482749d7dba68d1bff96c19adb1a6e920be2e959a684a8ab7545a9a213d85dc4a57
```

#### 列表

“list” 操作显示 “wallet.data” 文件中的所有地址，包括 HDWallet 地址和随机生成的地址。

```shell
xdager@localhost xdag_full_node % ./xdag.sh --account list
Please enter your password:
Address:0 89fc1798f2e39687f566db6c02838990206978b
```

### 修改密码

该命令允许用户修改 xdagj 生成的 “wallet.data” 文件的密码。

```shell
xdager@localhost xdag_full_node % ./xdag.sh --changepassword
Please enter your password:
EnterNewPassword
ReEnterNewPassword
Password Changed Successfully!
```

用户需要输入旧密码，并两次输入新密码，以确认两次输入的新密码一致。

### 转换旧版钱包

该命令用于转换旧版 xdag 钱包 C 版本生成的 “wallet.dat” 文件。（请注意，xdagj 生成的钱包文件名为 “wallet.data”。）

使用 “convert” 命令前，需要先将 “wallet.dat” 文件复制到 xdagj 的工作目录。

```shell
xdager@localhost xdag_full_node % ./xdag.sh --convertoldwallet wallet.dat
Old wallet password:
Old wallet random:
PrivateKey:8f30bc86f42f55d8d64dd26a5428fc1e65f0616823153c084b43aad76cd97e04
 PublicKey:2cc759b26fe0cf8480607421511e399c8b500790a978785559c38b91a420b2e57115d4618c0e0765e2961a5afa15ac465ae2029bbf6960a3e2ece8de896a964e
   Address:f72a663cacd5fc5eed48633d8cb509781ef29e76
Old Wallet Converted Successfully!
```

### 导出私钥

该命令用于以十六进制字符串格式导出私钥。

```shell
xdager@localhost xdag_full_node % ./xdag.sh --dumpprivatekey f72a663cacd5fc5eed48633d8cb509781ef29e76
Private:8f30bc86f42f55d8d64dd26a5428fc1e65f0616823153c084b43aad76cd97e04
Private Dump Successfully!
```

### 导入私钥

该命令用于导入十六进制字符串格式的私钥。

```shell
xdager@localhost xdag_full_node % ./xdag.sh --importprivatekey 8f30bc86f42f55d8d64dd26a5428fc1e65f0616823153c084b43aad76cd97e04
Address:f72a663cacd5fc5eed48633d8cb509781ef29e76
PublicKey:2cc759b26fe0cf8480607421511e399c8b500790a978785559c38b91a420b2e57115d4618c0e0765e2961a5afa15ac465ae2029bbf6960a3e2ece8de896a964e
Private Key Imported Successfully!
```

### 导入助记词

该命令用于导入助记词并生成新的 HDWallet。

```shell
xdager@localhost xdag_full_node % ./xdag.sh --importmnemonic "smoke that notice super program endless culture bubble trial pass annual rule"
New Address:773b8f4635cfbeacc1f15ee68c0d7c9897ca3f95
PublicKey:0x92909df115b0646f5f771a0505c9c55cc875aeea2a440b7dd11afbd54b350482749d7dba68d1bff96c19adb1a6e920be2e959a684a8ab7545a9a213d85dc4a57
HDWallet Mnemonic Imported Successfully!
```

### 帮助

该命令用于显示命令行帮助信息。

```shell
xdager@localhost xdag_full_node % ./xdag.sh --help
usage: ./xdag.sh [options]
    --account <action>                init|create|list
    --changepassword                  change wallet password
    --convertoldwallet <filename>     convert xdag old wallet.dat to private key hex
    --dumpprivatekey <address>        print hex key
    --enablesnapshot <isSnapshotJ> <snapshotheight> <snapshottime>
                                      enable snapshot; snapshottime uses hexadecimal
    --help                            print help
    --importmnemonic <mnemonic>       import HDWallet mnemonic
    --importprivatekey <key>          import hex key
    --makesnapshot <covertuint>       make snapshot
    --version                         show version
```

出于安全考虑不接受 `--password`：命令行参数对其他用户可见。请设置
`XDAGJ_WALLET_PASSWORD` 或在交互提示中输入密码。

### 版本

该命令用于显示 xdagj 版本号。

```shell
xdager@localhost xdag_full_node % ./xdag.sh --version
1.0.0
```

## 智能合约（XRC，v1.0.0+）

交互式 shell 提供 `xrc` 命令组。它使用节点的默认钱包密钥，自动计算下一笔交易的 nonce，
提交 payload 链和交易区块，并将它们广播给对等节点。

```text
xdag> xrc status
xdag> xrc code <address>
xdag> xrc storage <address> <slot>
xdag> xrc deploy <initCodeHex> [gas] [gasPrice] [value]
xdag> xrc call <address> <dataHex> [gas] [gasPrice] [value]
xdag> xrc receipt <txHash>
```

- `deploy` 打印交易哈希、预测的合约地址、nonce、gas 上限与 gas 出价；`call` 打印交易哈希、
  目标合约与 gas 出价。
- `gasPrice` 是原生单位/gas 的出价；省略时使用 `xdag_gasPrice` 的建议值。消耗 gas 的 base fee
  部分销毁，tip 支付给主块矿工；base fee 下限为 100 原生单位/gas。`value` 使用原生账本单位
  （`1 XDAG = 4294967296`）。
- `receipt` 接受带 `0x` 前缀的 32 字节交易哈希，并打印执行是否成功、gasUsed、gasPrice、feePaid、
  返回数据、合约地址和日志。

示例：部署一个运行时字节码返回 `42` 的合约，并调用它。

```text
xdag> xrc deploy 600a600c600039600a6000f3602a60005260206000f3 1000000 250 0
deployment submitted
  tx      : <base58 tx address>
  contract: <base58 contract address>
  nonce   : 1
  gasLimit: 1000000
  gasPrice: 250 (native units per gas)
  maxCost : <gasLimit * gasPrice> native units
xdag> xrc receipt 0x<64 hex>
  success   : true
  gasUsed   : ...
  gasPrice  : 250 native/gas
  feePaid   : ... native units
  feeBurned : ... native units (base-fee part, burned)
  minerFee  : ... native units (tip paid to the miner)
```

完整协议文档：[XRC 智能合约规范](XRC_Smart_Contracts_zh.md)。
