### XDAGJ 网络规范

> [English](XDAGJ_Networking_Specification.md) | [中文](XDAGJ_Networking_Specification_zh.md)

---

#### 为什么使用 libp2p？

Libp2p 是一个通用的工具包，已被 IPFS、Ethereum2.0、Polkadot 等主流区块链技术所采用。开发者可以在其分布式应用中使用即插即用的网络。

Libp2p 负责处理对等节点发现和握手协议。

#### Libp2p 版本

XDAGJ 采用 JVM-libp2p 0.8.3-RELEASE 版本，旨在提供最小的网络栈。JVM-libp2p 使 XDAGJ 能够与其他语言版本编写的成熟 libp2p 客户端进行互操作。

#### 未来计划

用 Libp2p-GossipSub 协议模型替换现有的广播模型。GossipSub 协议的目的是平衡广播冗余与传播速度之间的矛盾。它构成一种推送（push）模型。通过持续观察，节点为其连接的对等节点维护一份评分文件。这种方式使节点能够选择行为正常的节点加入网格（grid）。有证据表明它不会受到日蚀攻击的影响，参见[证明](https://arxiv.org/abs/2007.02754)。目前，GossipSub 已作为 Filecoin 和 Ethereum 2.0（ETH2.0）区块链中的主要消息层协议被集成使用。

#### 目标

为 XDAGJ 构建一个可扩展、稳定且灵活的网络栈，以支持多种高 TPS 的服务。

#### 模块化

LibP2P 采用模块化设计。开发者可以组合多个模块来实现相应的需求。

作为一个非常成熟的网络框架，它可以帮助 XDAGJ 构建一个足够稳定且高度灵活的网络栈。

### 网络规范

---

Libp2p 是一个多协议传输栈，其目标是同时建立多个协议的服务传输端口。在此基础上，我们定义了 XDAGJ 网络层协议栈。

#### 传输

XDAGJ 传输层使用 TCP 协议。一个节点同时具有服务器和客户端的功能。Libp2p TCP 支持监听 IPV4 和 IPV6 地址。

#### 加密（Encryption）

XDAGJ 节点使用 Libp2p-Noise 协议进行握手，并使用 secp256k1 进行加密。Noise 协议是一个用于建立加密协议的框架。Noise 协议支持双向认证和可选认证、身份隐藏、前向保密、零往返加密等诸多高级特性。Noise 协议的握手轻量且易于理解，被用于 WireGuard、I2P、Lightning 等以加密为核心的大型项目。

#### 身份

在拥有数十亿互联设备的世界中，身份使节点能够知道与谁建立通信，这是确保安全可靠通信的关键。XDAGJ 使用[公钥密码学](https://en.wikipedia.org/wiki/Public-key_cryptography)作为对等节点身份的基础。首先，它以 [peer ID](https://docs.libp2p.io/reference/glossary/#peerid) 的形式为每个对等节点赋予一个全局唯一的名称。其次，`PeerId` 允许任何人获取所标识对等节点的公钥，从而实现对等节点之间的安全通信。

### XDAGJ 发现网络简介

---

对等节点发现使用 [discv5](https://github.com/ethereum/devp2p/blob/master/discv5/discv5-rationale.md) 协议。它是一个独立的协议，在专用端口上使用 UDP 运行，仅用于对等设备发现。discv5 支持自我认证和灵活的对等节点记录数据结构。

- 压缩的 secp256k1 公钥，33 字节（`secp256k1` 字段）。
- 一个 IPv4 地址（`ip` 字段）和/或 IPv6 地址（`ip6` 字段）。
- 一个 TCP 端口（`tcp` 字段），表示本地 libp2p 监听端口。
- 一个 UDP 端口（`udp` 字段），表示本地 discv5 监听端口。

#### 节点、距离与路由表

节点由 IP、UDPPORT、压缩密钥、可选的 TCPPORT 以及 32 字节的 PEERID 组成。

节点之间的距离不是物理距离，而是由两个节点 PEERID 的异或得出的。

```shell
distance(n₁, n₂) = n₁ XOR n₂
```

节点的路由表由 256*16 个发现节点（discovery peers）组成，32 字节 PEERID 异或的结果范围为 0-256。路由表可以为相同距离容纳 16 个节点。一旦数量超过 16 个，新加入的节点将替换最长时间未更新的节点。

#### 更新本地路由表

节点通过握手更新本地路由表，每个发送的数据包都用私钥签名，以便接收方验证。XDAGJ 中新增的节点会根据配置中的种子节点请求最新的路由信息，并更新本地路由表。XDAGJ 会定期请求路由表中各节点的最新路由信息，从而维护本地路由表。

[参考资料](https://github.com/ethereum/devp2p/blob/master/discv5/discv5-theory.md)

#### 加密（Encrypted）

发现协议使用 secp256k1 进行加密运算，并对每个数据包执行 secp256k1 签名，以验证数据的可靠性。

#### 如何使用网络中的未加密数据进行调试

在 XDAGJ 中，处理器依赖 Netty 框架。您可以使用框架中未加密的处理器，并添加日志功能来开始数据跟踪。

对于临时测试场景，可以使用 **tcpdump** 或 **Wireshark** 查看网络数据。
