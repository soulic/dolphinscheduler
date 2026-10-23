# SeaTunnelX REST 任务

## 适用场景

任务类型 `SEATUNNELX` 从 Worker 通过 REST API 向远端 SeaTunnel Engine 提交 HOCON 配置，记录 jobId 并轮询结果。Worker 不需要 SeaTunnel 本地启动脚本，但必须能访问 API；资源模式还需要可用的资源下载服务。需要通过本地脚本运行 Flink/Spark 时，使用 [SeaTunnel 任务](seatunnel.md)。

## 配置参数

|                 参数                 |    默认值    |                                   行为                                    |
|------------------------------------|-----------|-------------------------------------------------------------------------|
| API 地址 apiUrl                      | 必填        | HTTP/HTTPS 基础 URL，可包含反向代理前缀；不要附加 submit-job 等接口路径。禁止内嵌账号、query、fragment |
| API 版本 apiVersion                  | V2        | 接口路径族，不等于 SeaTunnel 发行版本号                                               |
| 自定义配置 useCustom                    | 新建任务 true | true 使用非空 rawScript；false 必须选择一个资源文件，按 UTF-8 读取                         |
| 作业名称 jobName                       | 可选        | 通过 jobName 查询参数提交                                                       |
| 用户名/密码                             | 空         | 同时填写时发送 Basic Auth；请通过 HTTPS 保护凭据                                       |
| 轮询间隔 pollInterval                  | 10 秒      | 整数 1–86400，省略或 null 使用 10 秒                                             |
| 替换调度参数 enableParameterSubstitution | false     | 开启后使用已准备的调度参数替换配置；内联和资源模式行为一致                                           |
| 停止时保存 savepoint stopWithSavePoint  | false     | 开启前验证当前集群协议及连接器支持；不会自动从停止点恢复                                            |

旧任务缺失新增字段时维持 false。开启替换前检查 HOCON `${...}` 是否与调度参数同名；关闭时配置原样提交，未知变量遵循现有参数工具行为，不会一律拒绝。

地址示例：`http://seatunnel.example:5801`；代理示例：`https://gateway.example/seatunnel`。不要将 `/hazelcast/rest/maps/` 再填入 V1 的基础地址。

## 接口与版本核对

|   操作    |                      V1                      |            V2            |
|---------|----------------------------------------------|--------------------------|
| 提交 POST | /hazelcast/rest/maps/submit-job?format=hocon | /submit-job?format=hocon |
| 查询 GET  | /hazelcast/rest/maps/running-job/{jobId}     | /job-info/{jobId}        |
| 停止 POST | /hazelcast/rest/maps/stop-job                | /stop-job                |

|        核对对象         |                                                  证据                                                   |       当前验收状态        |
|---------------------|-------------------------------------------------------------------------------------------------------|---------------------|
| SeaTunnel 2.3.8，V1  | 官方源码 RestHttpGetCommandProcessor.handleJobInfoById 同时查询运行与完成状态；RestHttpPostCommandProcessor 接收停止保存点参数 | 源码核对和模拟协议测试；真实集群待验收 |
| SeaTunnel 2.3.12，V2 | 官方源码 JobInfoService、StopJobServlet、BaseService、JobStatus，包含 PENDING 和 SAVEPOINT_DONE                  | 源码核对和模拟协议测试；真实集群待验收 |
| 其他版本或自定义代理          | 尚无运行验证                                                                                                | 上线前完整验收，不作兼容性保证     |

源码依据：[2.3.8 官方源码包](https://repo.maven.apache.org/maven2/org/apache/seatunnel/seatunnel-engine-server/2.3.8/seatunnel-engine-server-2.3.8-sources.jar)、[2.3.12 官方源码包](https://repo.maven.apache.org/maven2/org/apache/seatunnel/seatunnel-engine-server/2.3.12/seatunnel-engine-server-2.3.12-sources.jar)。源码核对不能替代实际集群测试。

V1 的 running-job 在核对版本上能返回终态，因此插件不扫描全量 finished-jobs。两个核对版本对不存在的作业返回只有 jobId 的对象，插件将其视为暂时不可见并有界重试。

## 状态、重试与停止

- FINISHED → SUCCESS；FAILED → FAILURE。外部取消或外部保存停止点不代表批任务成功，映射 FAILURE。
- 本任务发起取消后，观察到 CANCELED → KILL；启用保存点时观察到 SAVEPOINT_DONE → KILL。已经观察到的 FINISHED 保持 SUCCESS。
- INITIALIZING、CREATED、PENDING、SCHEDULED、RUNNING、FAILING、CANCELING、DOING_SAVEPOINT 继续等待；未知字符串或非法响应按协议错误失败。
- 网络错误、HTTP 429/500/502/503/504、HTTP 404、只有 jobId 的未找到响应和 UNKNOWABLE，额外重试最多 3 次，等待 1/2/4 秒。有效状态查询重置连续失败计数；401/403 不重试。
- 查询失败不会自动停止或重提远端作业；jobId 保留用于核对。流任务持续运行时不会自动成功，需要显式停止或配置调度超时策略。
- 停止请求只发送一次，收到确认后继续观察终态。停止请求开始时设置 60 秒确认期限，HTTP 请求和等待受剩余期限约束；超时或拒绝会报告停止未确认，远端可能仍在运行。
- 提交中收到取消时保留取消意图，得到 jobId 后补发停止；提交前收到取消则不启动远端作业。恢复执行时已有 appIds 只跟踪原作业，不再次提交。

插件日志只记录配置来源、长度、jobId 和安全错误类别，不打印完整配置和远端错误正文。连接器错误请按 jobId 在远端排查。其他公共组件仍可能记录上下文；上线时同时审核整体日志配置，不要打开 HTTP wire/headers DEBUG 日志。

## 提交结果不明确时

提交和停止 POST 不做自动重试，也不跟随 HTTP 重定向。提交请求被接收但响应丢失时，插件无法判断是否已经启动作业。先在远端按时间、作业名称及已知 jobId 核对，再决定是否重新执行。

DolphinScheduler 的任务级失败重试仍可能启动新作业；不能依靠 jobName 实现去重，也不能将此插件视为 exactly-once 提交机制。对不明提交结果优先关闭任务自动重试并人工核对。

## 最小验收配置

在测试集群上使用以下配置，分别以内联和资源文件模式执行；应观察到远端 FINISHED 与调度 SUCCESS。此示例尚未在本次工作中运行。

```hocon
env {
  parallelism = 1
  job.mode = "BATCH"
}
source {
  FakeSource {
    row.num = 16
    schema {
      fields {
        id = "int"
        name = "string"
      }
    }
  }
}
sink {
  Console {}
}
```

## 上线验收与回滚

按每个实际版本填写验收记录：精确版本、API 路径族、内联/资源结果、变量开关、鉴权、短暂断网恢复、远端失败、Worker 恢复、手动取消、超时取消、savepoint、提交响应丢失、两端 jobId 和日志检查。任何一项未完成均不能标为该版本已经通过真实验收。

先部署测试 Worker，再灰度少量非关键任务。出现调度/远端状态不一致、重复提交、停止未确认或敏感日志时停止扩大灰度。回滚前记录仍运行的 jobId，并将依赖新参数替换的配置恢复为旧版本可直接使用的文本；切回旧插件和 UI，不自动删除或重新提交远端作业。
