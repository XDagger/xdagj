# Firefly (XDAGj-v0.8.5)

> [English](Firefly.md) | [中文](Firefly_zh.md)

## Firefly v0.8.5

- 修复网络同步过程中区块数据损坏的问题。



### 本版本的重要变更：

- 在网络消息序列化中直接使用原始的 512 字节 XdagBlock 数据，而不再通过 `Block.toBytes()` 重新构建，从而在前向同步期间确保所接收区块的数据完整性。

### 缺陷修复：

- **修复了广播已接收区块时区块数据不一致的问题。** 当从网络接收到的区块随后被重新序列化为 `NewBlockMessage` 或 `SyncBlockMessage` 以便转发给其他对等节点时，`toBytes()` 内部的字段重排会导致转发出去的区块与最初接收到的区块不同，从而破坏各节点之间的一致性。
