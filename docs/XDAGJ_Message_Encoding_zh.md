# 消息编码

> [English](XDAGJ_Message_Encoding_en.md) | [中文](XDAGJ_Message_Encoding_zh.md)

Xdagj 网络消息格式。

## 类型

### boolean
1 位

### long
8 字节

### int
4 字节

### byte[]
先使用 [VLQ](https://en.wikipedia.org/wiki/Variable-length_quantity) 写入字节数量，然后写入每个字节。

### string
先使用 [VLQ](https://en.wikipedia.org/wiki/Variable-length_quantity) 写入字节数量，然后写入字符串的每个字节。

## VLQ
可变长度数量（Variable length quantity）。这种编码方式可以高效地写入大数和小数。
