### XDAGJ 快照创建与加载方法

> [English](XDAGJ_SNAPSHOT.md) | [中文](XDAGJ_SNAPSHOT_zh.md)

1. 导入 C 版本矿池的钱包（以测试网为例）：
    ```shell script
    ./xdag.sh --convertoldwallet <your_wallet_path>/wallet-testnet.dat -t
    ```
2. 停止节点，在节点的存储目录中创建快照：
    ```shell script
    ./xdag.sh --makesnapshot -t
    ```
    该命令原子地写入 `SNAPSHOT/BLOCKS`、`SNAPSHOT/ADDRESS`、`SNAPSHOT/CONTRACT` 和
    `SNAPSHOT/manifest.properties`，旧快照保留为 `SNAPSHOT.old`。使用
    `--makesnapshot convertxamount` 可在复制时转换旧版 C 风格金额。manifest 记录快照高度/时间、
    网络、XRC chain id、合约状态高度和状态摘要。
3. 从该快照启动节点（快照高度为十进制，快照时间为十六进制）：
    ```shell script
    ./xdag.sh -t --enablesnapshot true <snapshot_height> <snapshot_time>
    ```
    节点会校验 manifest 中的网络、chain id 与 `CONTRACT` 状态摘要；缺失、过期或不匹配的快照会
    拒绝启动。

![C 版本快照](img/C_version_snapshot.png)
