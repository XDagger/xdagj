### XDAGJ snapshot loading method

> [English](XDAGJ_SNAPSHOT.md) | [中文](XDAGJ_SNAPSHOT_zh.md)

1. Import the wallet of the C pool
    ```shell script
    ./xdag.sh --convertoldwallet <your_wallet_path>/wallet-testnet.dat -t
    ```
2. Prepare to load the snapshot
    ```shell script
    ./xdag.sh --loadsnapshot <your_snapshot_file_path> -t
    ```
3. Load the snapshot (snapshot time in hex)
    ```shell script
    ./xdag.sh -t --enablesnapshot <snapshot_height> <snapshot_time>
    ```
   
   
![C version snapshot](img/C_version_snapshot.png)
