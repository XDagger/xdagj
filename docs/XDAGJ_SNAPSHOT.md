### XDAGJ snapshot creation and loading

> [English](XDAGJ_SNAPSHOT.md) | [中文](XDAGJ_SNAPSHOT_zh.md)

1. Import the wallet of the C pool (testnet example):
    ```shell script
    ./xdag.sh --convertoldwallet <your_wallet_path>/wallet-testnet.dat -t
    ```
2. Stop the node and create a snapshot in its store directory:
    ```shell script
    ./xdag.sh --makesnapshot -t
    ```
    This atomically writes `SNAPSHOT/BLOCKS`, `SNAPSHOT/ADDRESS`, `SNAPSHOT/CONTRACT` and
    `SNAPSHOT/manifest.properties`; the previous snapshot is kept as `SNAPSHOT.old`. Use
    `--makesnapshot convertxamount` to convert legacy C-style amounts while copying. The manifest
    records the snapshot height/time, network, XRC chain id, contract state height and state digest.
3. Start a node from that snapshot (snapshot height in decimal, snapshot time in hexadecimal):
    ```shell script
    ./xdag.sh -t --enablesnapshot true <snapshot_height> <snapshot_time>
    ```
    The node checks the manifest against the configured network, chain id and `CONTRACT` state
    digest; a missing, stale or mismatched snapshot refuses to start.

![C version snapshot](img/C_version_snapshot.png)
