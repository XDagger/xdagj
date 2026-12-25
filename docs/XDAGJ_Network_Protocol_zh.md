# 网络协议

> [English](XDAGJ_Network_Protocol_en.md) | [中文](XDAGJ_Network_Protocol_zh.md)

客户端通过向对等节点发送消息来与区块链进行交互。这些消息可以分为通用的对等节点消息，以及验证者用于出块的共识方法。

消息使用 XDAGJ 的 [XDAGJ_Message_Encoding](./XDAGJ_Message_Encoding_zh.md) 格式编写。

消息先发送代码字节，然后按顺序发送参数


## 标准消息对象

### Peer

消息：
- ip (string)
- port (int)
- networkVersion (short)
- clientId (string)
- peerId (string)
- latestBlockNumber (long) 
- capabilities size (int)
- capabilities[] (string[])

## P2P 消息

- [0x00, 0x0f] 保留给 p2p 基础功能

### Disconnect

代码：0x00

通知对等节点断开连接。原因可能包括对等节点过多、握手无效或其他原因。

消息：
- reason (byte)

### Hello

代码：0x01

发起与对等节点的连接。在握手完成之前，不会接受任何消息。

消息：
- peer (Peer)
- timestamp (long)
- signature (byte[])

### World

代码：0x02

响应 Hello 消息，表示连接成功。

消息：
- peer (Peer)
- timestamp (long)
- signature (byte[])

### Ping

代码：0x03

请求对等节点回复，以确保连接仍然有效。

消息：
- timestamp (long)

### Pong

代码：0x04

响应 Ping 消息。

消息：
- timestamp (long)

## 共识消息

- [0x10, 0x1f] 保留给节点

### BLOCKS_REQUEST(0x10)
### BLOCKS_REPLY(0x11)
### SUMS_REQUEST(0x12)
### SUMS_REPLY(0x13)
### BLOCKEXT_REQUEST(0x14)
### BLOCKEXT_REPLY(0x15)
### BLOCK_REQUEST(0x16)
### RECEIVE_BLOCK(0x17)
### NEW_BLOCK(0x18)
### SYNC_BLOCK(0x19)
### SYNCBLOCK_REQUEST(0x1A)
