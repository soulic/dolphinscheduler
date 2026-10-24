# SeaTunnelX 改进实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task; use superpowers:subagent-driven-development only when the execution method authorizes delegation. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 提高 SEATUNNELX 的运行可靠性、配置安全性和可诊断性，避免短暂查询故障被当作远端作业失败，并让停止结果可验证。

**Architecture:** 保留 TaskChannelFactory → TaskChannel → AbstractRemoteTask → SeatunnelApiClient 的结构，优先在插件内部改进。HTTP 客户端负责协议与错误分类，Task 负责状态转换、重试和取消协调；不在首轮改造公共调度框架。

**Tech Stack:** Java、Apache HttpClient、Jackson、JUnit 5、Mockito、MockWebServer、Vue 3、TypeScript、Maven、pnpm。沿用仓库依赖版本。

**Spec:** 本计划依据本次会话的 seatunnelx 静态分析。下列新增默认值、参数开关及阶段划分是建议方案，尚未经真实 SeaTunnel 集群验证；本次交付仅为计划。

## 实施进度（2026-10-23）

|   任务    |    提交     |          本地验证          |             外部验收             |
|---------|-----------|------------------------|------------------------------|
| 1 参数/日志 | 8f7ecf200 | 4 项测试通过                | 整体日志仍需部署审计                   |
| 2 参数替换  | 984f19bb5 | 8 项测试、UI lint/生产构建通过   | 登录端到端待执行                     |
| 3 HTTP  | f9f83c482 | 14 项测试通过               | 代理和认证需真实环境核验                 |
| 4 查询容错  | 34cc4c1f8 | 24 项测试通过，官方源码已核对       | 真实版本回归待执行                    |
| 5 停止确认  | 0e12f9c28 | 34 项测试、UI lint/生产构建通过  | Worker 手动/超时取消、savepoint 待验收 |
| 6 文档/发布 | 本次文档提交    | 双语指南、导航、最终 253 项功能回归通过 | 无测试集群，部署/灰度尚未执行              |

P2 保留为后续独立工作。本计划的代码完成与真实集群验收分开记录，未将模拟服务当作实际兼容性证明。

### 审查补修（2026-10-24）

- [x] 对原始参数 JSON 异常泄露增加任务初始化和 Channel 入口回归；统一安全解析，完整异常堆栈无凭据。
- [x] 对取消通知先于真实等待增加可复现时序回归；在同一锁内重算等待及停止预算。
- [x] 补修后插件 36 项测试及插件 Spotless 通过。
- [x] 最终上游功能回归 253/253 通过，结果已记录于实施报告。
- [ ] 真实集群、登录端到端及灰度验收继续保留；用户已确认暂无真实测试集群。

## 1. 目标与约束

- 保留任务类型 `SEATUNNELX`、已有参数名称及 jobId/appIds 恢复跟踪行为，旧任务定义无需数据库迁移。
- API 默认版本仍为 V2，默认轮询间隔仍为 10 秒；连接超时仍为 30 秒，读取超时仍为 60 秒。
- 自定义脚本与单资源文件模式保持互斥；资源文件使用 UTF-8。
- 不自动重试提交 POST。提交超时可能意味着“远端已接收但响应丢失”，不能直接再提交一次。
- 查询失败不触发自动停止，防止瞬时网络问题杀死正常作业；重试耗尽明确提示远端可能仍在运行，并保留 jobId。
- 新增调度参数替换开关 `enableParameterSubstitution`，后端及前端默认均为 false；用户明确启用后才替换，避免改变旧 HOCON 变量语义。
- 停止保存点开关 `stopWithSavePoint` 默认 false，延续当前请求行为；只有目标版本验证支持后才开放 true。
- 不承诺通用 exactly-once、不自动重提不明结果的作业、不在本轮增加完整 savepoint 恢复编排。
- 类和方法注释说明职责、典型调用链、默认值、空值、外部请求行为、互斥配置、并发和生命周期约束。

## 2. 优先级与交付范围

|    阶段    |                 内容                 |            交付条件            |
|----------|------------------------------------|----------------------------|
| P0：基础修复  | 任务 1–3：参数校验、日志收敛、可选变量替换、HTTP 错误分类  | 单元测试与请求级测试通过，旧 JSON 参数回归通过 |
| P1：运行可靠性 | 任务 4–6：查询容错、V1/V2 完成态、停止确认、集群验收和文档 | 对声明支持的实际 SeaTunnel 版本完成验收  |
| P2：后续优化  | 连接复用、并发容量验证、可选恢复能力                 | 完成资源生命周期设计及基准，再单独实施        |

推荐按任务 1 → 2 → 3 → 4 → 5 → 6 顺序交付，每个任务独立提交；P0 可以先合入，但不得因此宣称 P1 的兼容性已经验证。

## 3. 修改文件地图

下文路径均相对于仓库根目录。

**后端主目录 B：** `dolphinscheduler-task-plugin/dolphinscheduler-task-seatunnelx/src/main/java/org/apache/dolphinscheduler/plugin/task/seatunnelx/`

**后端测试目录 T：** `dolphinscheduler-task-plugin/dolphinscheduler-task-seatunnelx/src/test/java/org/apache/dolphinscheduler/plugin/task/seatunnelx/`

|                                          文件                                           |                         职责/计划                         |
|---------------------------------------------------------------------------------------|-------------------------------------------------------|
| B/SeatunnelxParameters.java                                                           | 校验已有参数，新增两个兼容开关                                       |
| B/SeatunnelxTask.java                                                                 | 配置读取与替换、状态跟踪、重试、取消协调、安全日志                             |
| B/SeatunnelApiClient.java                                                             | 统一请求、响应校验、HTTP 错误分类、停止请求参数                            |
| B/SeatunnelApiException.java（新增）                                                      | 保存安全错误类别和 HTTP 状态码，不携带原始敏感响应                          |
| B/ApiVersionEnum.java、B/SeatunnelxConstants.java                                      | 保持路径配置，按验证结果补充状态和协议常量                                 |
| T/SeatunnelxParametersTest.java（新增）                                                   | 参数边界、默认值、旧定义反序列化                                      |
| T/SeatunnelxTaskTest.java（新增）                                                         | 配置替换、恢复跟踪、容错、终态、取消竞态、日志                               |
| T/SeatunnelApiClientTest.java（新增）                                                     | 使用 MockWebServer 验证实际请求和异常响应                          |
| 插件 pom.xml                                                                            | 按 task-http 方式添加 test scope 的 mockwebserver，沿用 BOM 版本 |
| dolphinscheduler-ui/src/views/projects/task/components/node/fields/use-sea-tunnelx.ts | 新增开关、校验、说明                                            |
| dolphinscheduler-ui/src/views/projects/task/components/node/tasks/use-sea-tunnelx.ts  | 模型默认值                                                 |
| dolphinscheduler-ui/src/views/projects/task/components/node/format-data.ts            | 保存新增参数                                                |
| dolphinscheduler-ui/src/locales/{zh_CN,en_US}/project.ts                              | 双语字段和风险提示                                             |
| docs/docs/{zh,en}/guide/task/seatunnelx.md（新增）                                        | 插件说明、版本矩阵、参数、异常排查、验收记录入口                              |

公共 AbstractRemoteTask 和 Worker 执行器以回归验证为主；若停止确认必须改变公共事件处理，再单独评审扩大范围。

## 4. Review Focus

1. 老任务缺少新增字段时，反序列化、打开编辑和再次保存均维持默认 false；任务 1、2、5、6 验证。
2. HOCON 自身 `${...}`、Unicode、引号、换行不能被粗暴替换或错误转义；任务 2 验证。
3. 提交成功但响应丢失、查询 404 和鉴权失败不能触发重复提交；任务 3、4 验证。
4. 提交中取消、恢复后取消和完成/取消竞态不能漏停作业或覆盖已确认终态；任务 5 验证。
5. HOCON 密码、token、HTTP 响应和异常 cause 中的秘密不能进入日志；任务 1、3 验证。

## 5. 实施任务

### Task 1: 参数校验与安全日志（P0）

**Files:** B/SeatunnelxParameters.java、B/SeatunnelxTask.java、T/SeatunnelxParametersTest.java、T/SeatunnelxTaskTest.java。

**Interfaces:** 保留 `boolean checkParameters()`；校验在 `init()` 完成，非法参数抛 `TaskException`，错误说明字段名，不输出字段值。

- [x] 写失败测试 `testLegacyDefaults`、`testInvalidParameters`、`testLogsExcludeSecrets`。覆盖缺失/非法 apiVersion、useCustom=null、空脚本、资源 0/2 个、资源条目为 null、空资源名、只有一项鉴权信息，以及 pollInterval=-1/0/86401/Integer.MAX_VALUE。
- [x] 验证旧定义未提供 apiVersion 时为 V2、pollInterval 缺失或显式 null 时使用 10；显式 apiVersion=null 或非法字符串拒绝。新增 `enableParameterSubstitution=false`、`stopWithSavePoint=false`。
- [x] 运行参数和日志测试，确认因当前缺少校验、开关或日志收敛而失败。
- [x] 实现校验：URL 必须为有 host 的 HTTP/HTTPS URI，不允许 userinfo/query/fragment；允许反向代理路径前缀并规范化末尾斜杠。轮询范围为 1–86400 秒，毫秒计算使用 long。用户名密码同时为空或同时非空。
- [x] 删除参数对象和完整配置的日志；只记录版本、配置来源、jobName、jobId、长度和安全错误类别。避免只靠正则掩码保护原文；API 响应日志在任务 3 同步清理。
- [x] 用测试 appender 断言明文密码、`password = "..."`、token、access key 不出现在日志消息中；重跑本任务测试并提交。

**验收：** 非法输入在发请求前失败；旧有效任务仍能初始化；插件主动日志不含完整脚本和凭据。

### Task 2: 可选调度变量替换（P0）

**Files:** B/SeatunnelxTask.java、T/SeatunnelxTaskTest.java；上述前端 fields/tasks/format-data 和双语 locale。

**Interfaces:** 保留 `private String buildJobConfig() throws Exception`；新增参数通过 Lombok 提供 `getEnableParameterSubstitution()`，缺省/null 均视为 false。

- [x] 写失败测试 `testInlineConfigParameterSubstitution`、`testResourceConfigParameterSubstitution`、`testSubstitutionDisabledPreservesHocon`、`testMissingResourceHasActionableError`。通过 MockWebServer 捕获提交正文验证外部行为。
- [x] 断言开关 true 且 prepareParamsMap 包含 biz_date=2026-10-23 时，正文 `${biz_date}` 变成 `2026-10-23`；开关 false 时正文逐字保持，包括未解析的 HOCON 变量。覆盖中文、反斜线、引号与多行。
- [x] 运行新增测试确认失败。
- [x] 两种配置来源读取完毕后统一调用现有 `ParameterUtils.convertParameterPlaceholders`，使用 `getPrepareParamsMap()`，不另写替换正则；保留现有工具对未知变量的行为并用测试固定。资源上下文、资源条目和文件缺失报清楚的错误。
- [x] 前端增加“替换调度参数”开关，默认 false，明确提示与 HOCON 变量的关系；保存字段。参数存在但开关关闭时显示未启用提示，避免用户误以为 localParams 已生效。
- [ ] 后端测试、前端构建及提交已完成；旧任务编辑保存、开关和内联/资源模式的登录端到端验收待测试环境。

**验收：** 调度参数可在两种来源中生效；未启用时与旧实现一致，不强制所有 `${...}` 必须解析。

### Task 3: HTTP 协议收敛与错误分类（P0）

**Files:** B/SeatunnelApiClient.java、新增 B/SeatunnelApiException.java、T/SeatunnelApiClientTest.java、插件 pom.xml。

**Interfaces:** 保留 `submitJob(String jobConfig, String jobName)`、`getJobStatus(String jobId)`；新增异常 `SeatunnelApiException extends Exception`，提供 `ErrorKind getKind()`、`Integer getStatusCode()`。`ErrorKind` 为 TRANSIENT、AUTHENTICATION、NOT_FOUND、PROTOCOL、REMOTE_REJECTED。

- [x] 添加与 task-http 相同的 MockWebServer 测试依赖；写失败测试覆盖 V1/V2 URL、format=hocon、jobName 编码、中文正文、Basic Auth、200 空正文/坏 JSON/空 jobId，以及 401/403/404/429/500/503。
- [x] 运行测试确认当前错误分类和响应校验不足。
- [x] 用 `HttpUriRequest` 合并 GET/POST 的重复执行逻辑，使用 try-with-resources 关闭 response 和当前请求的 client；首轮保持每次请求创建 client，连接复用放到 P2。
- [x] IOException 与 429/500/502/503/504 归 TRANSIENT；401/403 归 AUTHENTICATION；404 单独分类；无效正文/缺少必需字段归 PROTOCOL；其余失败按协议归 REMOTE_REJECTED。保留现有 HTTP 200 成功契约，目标版本验收后再决定是否接受其他 2xx。
- [x] 禁用 HttpClient 隐式请求重试；提交和停止 POST 都不做透明重试。错误消息只含操作、版本、安全状态码/类别；不附原始响应、Authorization 或可能包含秘密的异常 cause。
- [x] 断言服务端模拟“接收提交后断开连接”时最多收到一次 submit；断言日志和对外异常不含模拟响应中的秘密；全部请求级测试通过后提交。

**验收：** 调用层可区分网络、权限、未找到和协议异常；不会因客户端自动重试造成重复提交。

### Task 4: 查询容错与版本完成态（P1）

**Files:** B/SeatunnelxTask.java、B/SeatunnelApiClient.java、B/SeatunnelxConstants.java、T/SeatunnelxTaskTest.java、T/SeatunnelApiClientTest.java。

**Interfaces:** 保留 `trackApplicationStatus()`、`getJobStatus(String)`；增加包级 `void sleepBeforeNextPoll(long delayMs) throws InterruptedException`，便于测试替换等待而不真实休眠。

- [ ] 已完成 2.3.8/2.3.12 官方源码核对和模拟响应测试；真实集群响应仍待采集。原验收要求：收集拟支持的每个 SeaTunnel 版本的提交、运行中、完成、失败、404、停止响应，记录精确版本、脱敏样例和文档依据。V1 的 running-job 是否保留终态目前未证实；若必须补 finished-jobs，先确定响应结构、分页和查找规则，再补适配。未完成验证的版本不得标记支持。
- [x] 写失败测试：一次/多次瞬时失败后 FINISHED、连续失败耗尽、成功查询重置失败计数、401/403 立即失败、恢复 appIds 不提交、V1 已完成查询、空状态、未知状态和线程中断。
- [x] 运行测试确认当前一次异常立即退出。
- [x] 实现查询额外重试最多 3 次，连续失败等待 1/2/4 秒；第四次连续失败退出。一次有效查询重置计数，正常轮询仍采用 pollInterval。只对 TRANSIENT、暂时不可见的 NOT_FOUND 及 UNKNOWABLE 做有界重试。
- [x] 真实 FAILED 仍立即失败，FINISHED 成功，未发起取消的 CANCELED 保持失败语义。空状态、未知字符串归协议错误并退出；已验证版本的合法过渡态继续正常轮询，不使用 default 无限等待。
- [x] 中断时恢复线程中断标记并退出。重试耗尽日志明确“状态查询失败，远端可能仍在运行”，保留 jobId，不自动 stop、不重新 submit。
- [x] 断言短暂故障后成功且 submit 次数为 1；已有 appIds 时 submit 次数为 0；验证等待序列为 [1000, 2000, 4000]；测试通过后提交。

**验收：** 短暂网络故障不会直接终结正常作业跟踪；V1/V2 在声明支持的版本上能识别实际完成态。

### Task 5: 停止确认与取消竞态（P1）

**Files:** B/SeatunnelxTask.java、B/SeatunnelApiClient.java、T/SeatunnelxTaskTest.java、T/SeatunnelApiClientTest.java；上述前端 fields/tasks/format-data 和 locale。

**Interfaces:** `stopJob(String jobId, boolean stopWithSavePoint)` 替换插件内部单参数调用；`cancelApplication()` 保留框架签名。用插件私有锁与取消标志协调 jobId 发布和停止请求，不持锁进行 HTTP 或 sleep。

- [x] 写失败测试 `testCancelRequiresTerminalConfirmation`、`testCancelDuringSubmitStopsPublishedJob`、`testCancelRecoveredJob`、`testCompletionWinsCancelRace`、`testStopBusinessRejection`、`testSavePointFlag`。
- [x] 验证停止仅 HTTP 200 但作业仍 RUNNING 时不能报告停止成功；提交中取消则发布 jobId 后发送一次停止；恢复时使用 appIds；已确认 FINISHED 不覆盖为 KILL。
- [x] 运行测试确认失败。
- [x] 依任务 4 已验证的停止响应解析业务拒绝；jobId 使用 Jackson 构建请求 JSON，符合验证版本的字段类型。无已知 ID 的取消先记录取消意图，提交返回后补发停止，避免仅返回而漏停。
- [x] 由跟踪线程统一观察终态，cancelApplication 发送停止请求并记录状态，不在事件线程再启动一个长轮询。停止观察期限建议 60 秒，以单调时钟计算，等待可中断；每次请求的超时限制在剩余期限内。
- [x] 因本地取消而确认 CANCELED 后映射 EXIT_CODE_KILL；停止期限内仍未确认则报告停止未确认并保留 jobId。所有成功/失败/取消分支在同一终态仲裁下更新，防止并发覆盖。
- [x] 前端增加“停止时保存 savepoint”，缺省 false；仅对完成协议验证的版本启用。说明保存停止点不等于插件已支持从该点恢复；停止因完成而无需执行时给出准确结果。
- [x] 运行竞态与协议测试；检查 Worker kill 事件是否能正确上报 KILL/失败。若公共框架不消费插件终态，记录为发布阻断项并单独补充公共框架改动方案；不能仅凭插件测试宣称取消闭环完成。
- [x] 测试通过后提交。

**验收：** “请求已发送”与“作业已停止”区分清楚；提交中、恢复后和完成竞态的取消有确定结果。

### Task 6: 集群验收、文档与灰度（P1）

**Files:** 新增双语 seatunnelx.md；按仓库现有导航配置添加入口；必要时补充插件集成测试和脱敏响应样例。

- [ ] 运行全部插件测试、相关共享行为回归、格式检查和前端生产构建；确认旧任务 JSON 可继续加载，新增开关缺省 false，SPI 工厂仍返回 SEATUNNELX。
- [ ] 对每个声明支持的真实版本运行小型 FakeSource → Console 批作业：内联和资源模式各一次，验证实际 FINISHED 与调度 SUCCESS 一致。
- [ ] 在测试环境验证网络短暂断开/恢复、鉴权拒绝、原作业失败、Worker 恢复跟踪、手动取消、调度超时取消和长时间运行作业；核对远端状态、调度状态、submit 次数、jobId 和日志。
- [ ] 用受控测试验证提交响应丢失，确认插件不重发；文档说明此时先检查远端，调度层自动重试仍可能产生新作业，建议该场景关闭自动重试并人工核对。
- [ ] 文档给出版本矩阵、基础 URL 与代理前缀示例、默认值、变量开关、停止/savepoint 限制、HTTPS 建议、状态查询失败和停止未确认排查步骤。
- [ ] 先在测试 Worker 部署，再选择少量非关键任务灰度；对比误失败、重复作业、取消未确认和敏感日志。任一场景状态不一致即停止扩大灰度。
- [ ] 回滚时切回旧插件/UI；不自动删除或重提远端作业。回滚前核对新增开关任务，关闭变量替换依赖或将配置恢复为旧版本可直接消费的内容；记录所有仍运行的 jobId。

**验收：** 每个支持版本都有真实验收记录；完成、失败、恢复和取消结果能在两端对上；不存在未解释的重复提交。

## 6. 验证命令

以下为计划验证命令；实际执行结果见同目录上级 reports 中的实施记录。仓库根目录运行后端命令；前端命令在 dolphinscheduler-ui 目录运行。

```bash
# 每个任务先写测试，再运行对应类；测试类名按任务选取。
mvn -pl dolphinscheduler-task-plugin/dolphinscheduler-task-seatunnelx -am -Dtest=SeatunnelxParametersTest -Dsurefire.failIfNoSpecifiedTests=false test

# 插件测试及必要上游模块回归。
mvn -pl dolphinscheduler-task-plugin/dolphinscheduler-task-seatunnelx -am test

# 共享远端任务行为回归；若没有改共享模块，也应至少检查相关已有测试结果。
mvn -pl dolphinscheduler-task-plugin/dolphinscheduler-task-api -am test

# 使用仓库现有格式检查，不在检查阶段自动格式化整个仓库。
mvn -pl dolphinscheduler-task-plugin/dolphinscheduler-task-seatunnelx -am spotless:check

# 在 dolphinscheduler-ui 目录，已有依赖就绪后执行。
pnpm exec vue-tsc --noEmit
pnpm exec eslint src/views/projects/task/components/node/fields/use-sea-tunnelx.ts src/views/projects/task/components/node/tasks/use-sea-tunnelx.ts src/views/projects/task/components/node/format-data.ts src/locales/zh_CN/project.ts src/locales/en_US/project.ts
pnpm run build:prod
```

成功标准：测试命令退出码为 0，相关测试未被跳过；格式、类型及构建检查通过。上游已有失败须单独记录原因，不以跳过检查代替通过。当前 UI 没有现成测试脚本，本轮采用构建和手工场景验收，不为这些字段新增测试框架。

## 7. 后续优化与保留风险

- **连接复用：** 在可靠性验收后，再改为每任务复用一个 CloseableHttpClient，或明确所有权的共享连接池。先证明 track/cancel 并发请求不会提前关闭连接，正常完成、异常和取消后资源都能释放，再做固定并发与轮询间隔下的连接数、CPU、延迟对比。首轮不把性能重构混入状态修复。
- **执行线程容量：** 当前同步 handle 会占用执行线程。先测实际并发瓶颈；异步轮询需要公共框架设计，独立立项。
- **savepoint 恢复：** 另行设计停止点 ID 获取、存储、版本兼容和恢复参数；本轮只允许验证过的停止保存点行为。
- **提交歧义窗口：** 客户端无法单方面保证 exactly-once。只有目标 SeaTunnel 版本提供可验证的幂等提交/预分配 jobId 契约后，才设计自动对账和重提。
- **V1 完成态：** 实际响应与 API 行为尚未验证；若无法可靠查询终态，应明确限制或停止声明该版本支持，不能猜测接口成功。
- **plugin.name：** pom 当前为 task.seatunnel，与原插件相同；先确认构建/分发是否使用该属性。仅证实冲突后修复为独立名称，不把命名相同直接认定为运行时故障。

## 8. 计划自检

- [x] 原分析的参数、日志、替换、容错、停止、版本兼容、资源开销与测试缺口均有归属。
- [x] 对真实集群未知行为设置验证条件，未把推测写成已确认接口契约。
- [x] 新开关默认值、重试次数/间隔、停止确认期限和兼容边界均已明确。
- [x] 提交重试、恢复跟踪、取消并发和日志泄露有独立验收场景。
- [x] 公共框架变更、连接池、异步执行和 savepoint 恢复均有范围边界。

