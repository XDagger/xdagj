# Welcome to XDAGJ (Smart contract developing)

[![FOSSA Status](https://app.fossa.com/api/projects/git%2Bgithub.com%2FXDagger%2Fxdagj.svg?type=shield)](https://app.fossa.com/projects/git%2Bgithub.com%2FXDagger%2Fxdagj?ref=badge_shield) ![](https://github.com/XDagger/xdagj/actions/workflows/maven.yml/badge.svg) ![GitHub release (latest SemVer)](https://img.shields.io/github/v/release/XDagger/xdagj) ![GitHub](https://img.shields.io/github/license/XDagger/xdagj) ![GitHub issues](https://img.shields.io/github/issues/XDagger/xdagj)

[中文版](./docs/README_zh.md)


## Directory

- [System environment](#system-environment)
  - [Installation and usage](#installation-and-usage)
  - [Develop](#develop)
    - [XDAG Mars Project](#XDAG-Mars-Project)
  - [Code](#code)
  - [Contribution](#contribution)
  - [Sponsorship](#sponsorship)
  - [Documentation](#documentation)
  - [License](#license)

## System environment

```
JDK: v21
Maven: v3.9.1
```

### JDK 21 Download
Eclipse Temurin™ 21 Latest Releases(https://adoptium.net/temurin/releases/?version=21)

### Maven 3.9.1 Download
Apache Maven 3.9.x Latest Releases(https://maven.apache.org/download.cgi)

## Build and test

```bash
mvn -o clean package
```

`package` runs the full test suite before building the executable jar and distribution zip. The
Surefire fork stores its temporary RocksDB databases under `target/`; leave several gigabytes of
free space on that filesystem. Each test class runs in a fresh JVM so native temporary databases
are released between classes. A small `/tmp` tmpfs is not sufficient for the complete suite.

## Installation and usage

The XDAGJ Testnet Tutorial can help you quickly access XDAGJ testnet by using wallets and mining functions. The Private Chain Building Tutorial helps you to build a private-chain for testing XDAGJ and finding bugs.

[XDAGJ_TestNet_Tutorial](./docs/XDAGJ_TestNet_Tutorial_en.md)

[XDAGJ_Devnet_Tutorial](./docs/XDAGJ_Devnet_Tutorial_en.md)

[XDAGJ TestNet Explorer](http://146.56.240.230/)

## Develop

XDAGJ has basic pool functions. Follow-up work will improve system stability and add new functions. The goal is to prepare XDAG for entry into the metaverse. It is important to adopt excellent blockchain technology.

### XDAG Mars Project

Four stages:

#### Exploration phase: XDAGJ testnet is online (online, in beta)

- [x] Deploy XDAGJ test network environment, open beta

- [x] Implement the RandomX algorithm

- [x] Implement the libp2p network protocol

- [x] Testnet blockchain browser

- [x] Test coin acquisition


#### Landing phase: XDAGJ mainnet is online

- [x] Add test cases: write test cases for existing functions

- [x] Add log functions: provide a relatively complete log service to facilitate troubleshooting

- [x] Optimize synchronization protocol: ameliorate the existing synchronization protocol and improve synchronization efficiency

- [x] Implement the snapshot function: reduce the cost of running a mining pool and boost the loading process

- [x] Implement the RPC function: access Web3j, realize the standardization of the interface

- [x] Introduce the Stratum protocol for miners

- [x] Lightweight wallet application: join the browser wallet

- [x] Standardize the format of public and private keys, follow the BIPXX specification, and add mnemonic words to generate public and private key pairs


#### Expansion phase: XDAGJ & XRC

- [x] Improve the address block structure 

- [x] Increase the handling fee

- [x] Optimize wallets to improve the user experience

- [x] Support XRC standards ([smart contract specification](./docs/XRC_Smart_Contracts.md))

- [x] Decrease the threshold of mining pool users 

- [ ] Open the whitelist to achieve complete decentralization


#### Prosperity phase: XDAGJ & DeFi

- [ ] Implement cross-chain protocols, compatible with access to multiple blockchain systems, to achieve intercommunication between XDAG and other chain worlds

- [ ] Implement the oracle function

- [ ] Join a distributed exchange


## Code

- Git

  We use the gitflow branch model

  - `master` is the main branch, which is also used to deploy the production environment. Cannot modify the code directly at any time.
  - `develop` is the development branch, always keep the latest code after completion and bug fixes.
  - `feature` is a new feature branch. When developing new features, use the `develop` branch as the basis, and create the corresponding `feature/xxx` branch according to the development characteristics.
  - `release` is the pre-launch branch. During the release test phase, the release branch code will be used as the benchmark test. When a set of features is developed, it will be merged into the develop branch first, and a release branch will be created when entering the test. If there is a bug that needs to be fixed during the testing process, it will be directly fixed and submitted by the developer in the release branch. When the test is completed, merge the release branch to the master and develop branches. At this time, the master is the latest code and is used to go online.
  - `hotfix` is the branch for repairing urgent problems on the line. Using the `master` branch as the baseline, create a `hotfix/xxx` branch. After the repair is completed, it needs to be merged into the `master` branch and the `develop` branch.

- Commit Message

  The submission message must begin with a short subject line, followed by an optional, more detailed explanatory text, which should be separated from the abstract by a blank line.

- Pull Request

  The pull request must be as clear and detailed as possible, including all related issues. If the pull request is to close an issue, please use the Github keyword convention [`close`, `fix`, or `resolve`](https://help.github.com/articles/closing-issues-via-commit-messages/). If the pull request only completes part of the problem, use the `connected` keyword. This helps our tool to correctly link the issue to the pull request.

- Code Style

  Use the `formatter_eclipse.xml` or `formatter_intellij.xml` of the `xdagj` code style in the `misc/code-style` folder.

- Code Review

  We value the quality and accuracy of the code. Therefore, we will review all of the code that needs to be changed.

## FAQ

- Time Synchronization Method with NTP
  [XDAGJ_Time_Synchronization](./docs/XDAGJ_Time_Synchronization_en.md)

- XDAGJ RPC Document
  [XDAGJ_RPC](./docs/XDAGJ_RPC.md)

## Contribution

- Security Question

  XDAGJ is still in the process of large-scale development, which means that there may be problems with existing codes or protocols, or errors that may exist in practice. If you find a security problem, we hope you can report it back as soon as possible.<br /><br />

  If you find a problem that may affect the security of the deployed system, we hope that you can send the problem privately to xdagj@xdag.io. Please do not discuss it publicly!

  If the problem is a weakness of the agreement or does not affect the online system, it can be discussed publicly and posted to [issues](https://github.com/XDagger/xdagj.git).

- Features

  We are very happy to add more useful and interesting new features to XDAGJ. You can suggest any interesting new features that you think would be beneficial.

  If you are interested in the development of XDAGJ, we also welcome you to join the developer team and contribute your strength to XDAGJ. You can get in touch with us at xdagj@xdag.io.

## Sponsorship

Since the launch of the Apollo Project, XDAGJ has made a significant breakthrough from 0 to 1. The development of XDAGJ has been on the right track. Your support can drive the successful implementation of XDAGJ technology.
XDAG：BkcVG4i1BfxUJLdNPdctaCReBoyn4j32d

## Smart contracts (XRC)

XDAGJ v1.0.0 introduces **XRC (XDAG Request Contract)**, a deterministic EVM smart contract layer that
keeps the 512-byte XDAG block format and PoW/DAG consensus intact:

- deployed contracts, 32-byte storage, events and revert semantics;
- contract bytecode and calldata are carried by chained payload blocks referenced from a normal
  account transaction (up to 26 KB per transaction);
- gas market: users bid a gas price against a deterministic base fee (floor 100 native units/gas,
  base-fee part burned, tip paid to the block miner), and a main block has a 30,000,000 gas budget;
- value uses the exact native ledger unit (1 XDAG = 2^32 units), so contract balances never drift;
- reorg-safe: every applied contract transaction has an undo journal and a chained state digest;
- read-only calls, receipts, gas estimation and contract state are available over JSON-RPC and the
  `xrc` CLI command.

See also:

- [XRC smart contract specification](./docs/XRC_Smart_Contracts.md)
- [XRC mainnet upgrade plan](./docs/XRC_Mainnet_Upgrade_Plan.md)

Quick start (after activation):

```bash
# deploy the sample contract that returns 42
xdag> xrc deploy 600a600c600039600a6000f3602a60005260206000f3 1000000 250 0
xdag> xrc call <contract address> 0x 200000 0
xdag> xrc status
```

## Documentation

English is the default language of the documentation; every document has a Chinese counterpart.

| Topic | English | 中文 |
|---|---|---|
| Overview | [README.md](./README.md) | [README_zh.md](./docs/README_zh.md) |
| Testnet tutorial | [XDAGJ_TestNet_Tutorial_en.md](./docs/XDAGJ_TestNet_Tutorial_en.md) | [XDAGJ_TestNet_Tutorial_zh.md](./docs/XDAGJ_TestNet_Tutorial_zh.md) |
| Devnet tutorial | [XDAGJ_Devnet_Tutorial_en.md](./docs/XDAGJ_Devnet_Tutorial_en.md) | [XDAGJ_Devnet_Tutorial_zh.md](./docs/XDAGJ_Devnet_Tutorial_zh.md) |
| CLI wallet | [XDAGJ_Cli_Wallet_en.md](./docs/XDAGJ_Cli_Wallet_en.md) | [XDAGJ_Cli_Wallet_zh.md](./docs/XDAGJ_Cli_Wallet_zh.md) |
| JSON-RPC reference | [XDAGJ_RPC.md](./docs/XDAGJ_RPC.md) | [XDAGJ_RPC_zh.md](./docs/XDAGJ_RPC_zh.md) |
| RPC service tutorial | [XDAGJ_RPC_Service_Tutorial_en.md](./docs/XDAGJ_RPC_Service_Tutorial_en.md) | [XDAGJ_RPC_Service_Tutorial_zh.md](./docs/XDAGJ_RPC_Service_Tutorial_zh.md) |
| Message encoding | [XDAGJ_Message_Encoding_en.md](./docs/XDAGJ_Message_Encoding_en.md) | [XDAGJ_Message_Encoding_zh.md](./docs/XDAGJ_Message_Encoding_zh.md) |
| Networking specification | [XDAGJ_Networking_Specification.md](./docs/XDAGJ_Networking_Specification.md) | [XDAGJ_Networking_Specification_zh.md](./docs/XDAGJ_Networking_Specification_zh.md) |
| Network protocol | [XDAGJ_Network_Protocol_en.md](./docs/XDAGJ_Network_Protocol_en.md) | [XDAGJ_Network_Protocol_zh.md](./docs/XDAGJ_Network_Protocol_zh.md) |
| Time synchronization | [XDAGJ_Time_Synchronization_en.md](./docs/XDAGJ_Time_Synchronization_en.md) | [XDAGJ_Time_Synchronization_zh.md](./docs/XDAGJ_Time_Synchronization_zh.md) |
| Address structure | [New_Address_Structure.md](./docs/New_Address_Structure.md) | [New_Address_Structure_zh.md](./docs/New_Address_Structure_zh.md) |
| Snapshot | [XDAGJ_SNAPSHOT.md](./docs/XDAGJ_SNAPSHOT.md) | [XDAGJ_SNAPSHOT_zh.md](./docs/XDAGJ_SNAPSHOT_zh.md) |
| Win10 RandomX environment | [Win10_Configuration_RandomX_Algorithm_Environment_en.md](./docs/Win10_Configuration_RandomX_Algorithm_Environment_en.md) | [Win10_Configuration_RandomX_Algorithm_Environment_zh.md](./docs/Win10_Configuration_RandomX_Algorithm_Environment_zh.md) |
| DAG-based cryptocurrency paper | [XDAGJ_A_new_DAG_based_cryptocurrency_en.md](./docs/XDAGJ_A_new_DAG_based_cryptocurrency_en.md) | [XDAGJ_A_new_DAG_based_cryptocurrency_zh.md](./docs/XDAGJ_A_new_DAG_based_cryptocurrency_zh.md) (also [FR](./docs/XDAGJ_A_new_DAG_based_cryptocurrency_fr.md)) |
| XRC smart contracts | [XRC_Smart_Contracts.md](./docs/XRC_Smart_Contracts.md) | [XRC_Smart_Contracts_zh.md](./docs/XRC_Smart_Contracts_zh.md) |
| XRC mainnet upgrade | [XRC_Mainnet_Upgrade_Plan.md](./docs/XRC_Mainnet_Upgrade_Plan.md) | [XRC_Mainnet_Upgrade_Plan_zh.md](./docs/XRC_Mainnet_Upgrade_Plan_zh.md) |
| XRC consensus parameters | [XRC_Consensus_Params.md](./docs/XRC_Consensus_Params.md) | [XRC_Consensus_Params_zh.md](./docs/XRC_Consensus_Params_zh.md) |
| XRC v1.0.0 release notes | [XRC_Release_Notes_v1.0.0.md](./docs/XRC_Release_Notes_v1.0.0.md) | [XRC_Release_Notes_v1.0.0_zh.md](./docs/XRC_Release_Notes_v1.0.0_zh.md) |

External references:

- [XDAG Wiki](https://github.com/XDagger/xdag/wiki)
- [XDAG Whitepaper](https://github.com/XDagger/xdag/blob/master/WhitePaper.md)
- [XDAG Protocol](https://github.com/XDagger/xdag/blob/master/Protocol.md)

## License

[![FOSSA Status](https://app.fossa.com/api/projects/git%2Bgithub.com%2FXDagger%2Fxdagj.svg?type=large)](https://app.fossa.com/projects/git%2Bgithub.com%2FXDagger%2Fxdagj?ref=badge_large)
