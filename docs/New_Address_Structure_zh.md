#### 新地址结构

> [English](New_Address_Structure.md) | [中文](New_Address_Structure_zh.md)

##### 格式：Base58（与比特币类似）

示例：4mvr3DNkpWY9ikpGy4maaMSQqUmXjR2hp

##### 地址生成流程：

1. 对公钥执行 sha256 和 hash160，得到一个 20 字节的哈希值
2. 对结果连续执行两次 hash160，取结果的前 4 个字节作为校验和
3. 将 20 字节的哈希值与 4 字节的校验和拼接，得到一个 24 字节的数组
4. 将 24 字节的数组转换为 Base58 格式的地址

##### 地址长度：26-33

由 24 字节数组转换得到的 Base58 地址，其长度在 26 到 33 字节之间。

##### 关于 xdagj 项目中地址的详细实现，请参考 crypto/Base58.java，下面列出部分主要实现：

sha256hash160

```java
public static byte[] sha256hash160(Bytes input) {
    Bytes32 sha256 = sha256(input);
    RIPEMD160Digest digest = new RIPEMD160Digest();
    digest.update(sha256.toArray(), 0, sha256.size());
    byte[] out = new byte[20];
    digest.doFinal(out, 0);
    return out;
}
```

hash160 转 Base58

```java
public static String encodeChecked(byte[] payload) {
    byte[] addressBytes = new byte[payload.length + 4];
    System.arraycopy(payload, 0, addressBytes, 0, payload.length);
    byte[] checksum = Hash.hashTwice(payload);
    System.arraycopy(checksum, 0, addressBytes, payload.length, 4);
    return Base58.encode(addressBytes);
}
```

Base58 转 hash160

```java
public static byte[] decodeChecked(String input) throws AddressFormatException {
    byte[] decoded  = decode(input);
    if (decoded.length < 4)
        throw new AddressFormatException.InvalidDataLength("Input too short: " + decoded.length);
    byte[] data = Arrays.copyOfRange(decoded, 0, decoded.length - 4);
    byte[] checksum = Arrays.copyOfRange(decoded, decoded.length - 4, decoded.length);
    byte[] actualChecksum = Arrays.copyOfRange(Hash.hashTwice(data), 0, 4);
    if (!Arrays.equals(checksum, actualChecksum))
        throw new AddressFormatException.InvalidChecksum();
    return data;
}
```

校验 Base58

```java
public static boolean checkAddress(String input) {
    byte[] decoded;
    try {
        decoded  = decode(input);
    } catch (Exception e) {
        return false;
    }
    if (decoded.length < 4) return false;
    byte[] data = Arrays.copyOfRange(decoded, 0, decoded.length - 4);
    byte[] checksum = Arrays.copyOfRange(decoded, decoded.length - 4, decoded.length);
    byte[] actualChecksum = Arrays.copyOfRange(Hash.hashTwice(data), 0, 4);
    return Arrays.equals(checksum, actualChecksum);
}
```

校验 bytes24（hash160 + 校验和）

```java
public static boolean checkBytes24(byte[] data) {
    if (data.length != 24) return false;
    byte[] data20 = Arrays.copyOfRange(data, 0, data.length - 4);
    byte[] checksum = Arrays.copyOfRange(data, data.length - 4, data.length);
    byte[] actualChecksum = Arrays.copyOfRange(Hash.hashTwice(data20), 0, 4);
    return Arrays.equals(checksum, actualChecksum);
}
```
