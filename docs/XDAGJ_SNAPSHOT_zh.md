### XDAGJ 快照加载方法

> [English](XDAGJ_SNAPSHOT.md) | [中文](XDAGJ_SNAPSHOT_zh.md)

1. 导入 C 版本矿池的钱包
    ```shell script
    ./xdag.sh --convertoldwallet <your_wallet_path>/wallet-testnet.dat -t
    ```
2. 准备加载快照
    ```shell script
    ./xdag.sh --loadsnapshot <your_snapshot_file_path> -t
    ```
3. 加载快照（快照时间以十六进制表示）
    ```shell script
    ./xdag.sh -t --enablesnapshot <snapshot_height> <snapshot_time>
    ```
   
   
![C 版本快照](img/C_version_snapshot.png)
