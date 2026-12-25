# XDAGJ RPC 服务教程

> [English](XDAGJ_RPC_Service_Tutorial_en.md) | [中文](XDAGJ_RPC_Service_Tutorial_zh.md)

本节介绍 XDAGJ RPC 服务。

- [系统环境](#系统环境)
- [用法](#用法)

## 系统环境

```yaml
     JDK   : v21
  script   : xdag.sh
     jar   : xdagj-0.x.y-executable.jar
```

  请确保您的操作系统中已具备上述环境，并且 JDK 版本必须为 21


## 用法

如果要开启 rpc 服务，需要在配置文件中设置 "isRPCEnabled = true"。

配置文件位于 `src/main/resources/xdag-XXX.conf`，如果您不对其进行修改，则默认配置为关闭状态。

- 显示 XDAG 同步状态
    
    请求
    ```js
    curl http://localhost:4444/ -s -X POST -H "Content-Type: application/json" --data "{\"jsonrpc\":\"2.0\",\"method\":\"xdag_syncing\",\"params\":[],\"id\":1}"
    ```
    响应
    ```json
    {"jsonrpc":"2.0","id":1,"result":{"currentBlock":"0x30331","highestBlock":"0x30331"}}
    ```
