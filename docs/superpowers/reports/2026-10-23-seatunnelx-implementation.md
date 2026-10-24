# SeaTunnelX 实施与验收记录

实施日期：2026-10-23；最终补修：2026-10-24；分支：`codex/seatunnelx-improvements`；起点：`d1166cf3c`。

## 按任务提交

|     任务      |    提交     |                            交付与证据                            |
|-------------|-----------|-------------------------------------------------------------|
| 1 参数校验与安全日志 | 8f7ecf200 | 新测试先复现 4 个失败，修复后 4/4 通过                                     |
| 2 可选调度变量替换  | 984f19bb5 | 内联/资源/关闭模式请求正文测试，8/8 通过；UI lint、类型检查及生产构建通过                 |
| 3 HTTP 错误分类 | f9f83c482 | 请求路径、鉴权、响应校验、响应丢失不重发和日志检查，14/14 通过                          |
| 4 查询容错      | 34cc4c1f8 | 1/2/4 秒退避、恢复、终态、中断，24/24 通过；PENDING 另有失败后修复记录               |
| 5 取消确认      | 0e12f9c28 | 取消/提交竞态、恢复、初始化前取消、在途查询、savepoint、期限，34/34 通过；UI lint/生产构建通过 |
| 6 文档与验收准备   | c90436b38 | 中英文指南、导航、计划进度、回归记录；真实集群与灰度待执行                               |

## 验证环境与命令

使用本机 JDK 8。当前默认 JDK 为 25，因此不直接使用其编译/代理行为。临时 Maven settings 仅将公开仓库指向 HTTPS Maven Central，未改机器设置和仓库构建配置。前端使用 pnpm 7.33.7 安装现有 lockfile 5.4；锁文件未修改。

插件验证命令（审查补修后已通过 36 项，0 失败、0 错误、0 跳过）：

```bash
mvn -s /private/tmp/seatunnelx-maven-settings.xml \
  -pl dolphinscheduler-task-plugin/dolphinscheduler-task-seatunnelx \
  -Djacoco.skip=true test
```

`jacoco.skip=true` 用于避免现有离线插桩在重复测试时对已插桩类再次处理，不跳过测试。Spotless 对整个插件通过，前端修改文件 ESLint 和 `pnpm run build:prod` 通过，导航 `node --check` 通过。SPI 生成的服务文件包含 SeatunnelxTaskChannelFactory。

完整 reactor 的格式检查已发现根 pom.xml 的既有 schemaLocation 排版不符合 Spotless；未改动该文件。随后将功能回归与改动文件格式检查分开执行。功能 reactor 回归已通过：common 129、spi 4、task-api 84、seatunnelx 36，共 253 项，0 失败、0 错误、0 跳过。命令为上述插件测试命令增加 `-am -Dspotless.skip=true`；格式检查的既有失败仍保留，不将这次功能通过表述为完整 reactor 格式检查通过。

## 独立审查与补修（2026-10-24）

独立只读审查提出两项 Important 问题，没有 Critical 或 Minor。两项均先通过回归测试复现，再修复：

- `testMalformedTaskParamsNeverExposeSecrets`：错误类型字段和不完整 JSON 会从 JSONUtils 异常中泄露原始参数。现将任务初始化与 Channel 解析统一到安全解析入口，丢弃原始异常及 cause；测试检查完整堆栈不含密码或脚本秘密。
- `testCancellationBetweenPollDecisionAndWaitIsNotLost`：将轮询间隔设为 86400 秒，暂停在真实 wait 之前，先完成取消及通知再允许等待。旧实现超时；现于取消通知使用的同一锁内重算等待时长与剩余停止预算，避免通知丢失后长时间休眠。

上述两项先分别表现为秘密泄露断言失败和等待超时，修复后插件全套 36/36 通过。此补修未改前端，沿用已通过的前端 lint、类型和生产构建结果。2026-10-24 最终上游功能回归 253/253 通过（0 失败、0 错误、0 跳过），插件和本次 Markdown 的独立格式检查均通过。

用户已明确确认“暂无”真实测试集群，因此保留真实集群验收与灰度清单。审查发现已由对应失败→通过测试处理；未进行第二轮独立审查。

## 版本证据和发布门槛

已核对 Maven Central 官方源码包中的 SeaTunnel 2.3.8（V1）与 2.3.12（V2）处理器和 JobStatus。V1 的 running-job 可以查询已完成作业，无需全量扫描 finished-jobs；两个版本以只有 jobId 的对象表示找不到作业。停止响应回显 jobId，savepoint 结束状态为 SAVEPOINT_DONE。

本次没有真实集群地址、运行中的 DolphinScheduler 测试部署或灰度目标。源码核对和 MockWebServer 测试不能替代真实兼容性证明。尚需逐版本验收：FakeSource → Console 内联/资源运行、变量替换、权限、网络恢复、Worker 恢复、手动取消、超时取消、savepoint、提交响应丢失以及两端状态和日志。

Worker 源码链路已核对：PhysicalTaskExecutor.kill → physicalTask.cancel；getExitStatus 经 TaskExecutorStateMappings 将 KILL 映射 KILLED；AbstractTaskExecutorWorker 发布 Killed 生命周期事件。未修改公共框架；真实 Worker 生命周期验收仍待执行。

灰度与回滚流程见 [中文指南](../../docs/zh/guide/task/seatunnelx.md) 和 [英文指南](../../docs/en/guide/task/seatunnelx.md)。本次未部署、未推送、未合并。P2 的连接池、异步轮询和 savepoint 恢复保留为后续工作。

## 实施裁定

- Ruling: Localized task headings changed to Task N so skill scripts can extract briefs — no scope change.
- Ruling: Real-cluster acceptance and rollout require an actual supplied test cluster; implement and run local protocol/worker tests now, leave deployment gates explicit — integration behavior remains unverified until then.
- Ruling: Maven uses temporary settings with central and installed JDK 8, avoiding machine HTTP mirror mismatch; no repository build configuration changed.
- Ruling: New MockWebServer dependency moves from Task 3 into Task 2 because Task 2 requires request-body acceptance tests — test-only dependency, no runtime change.
- Ruling: Include node/types.ts in Task 2 for ITaskParams/INodeData new fields — required by actual vue-tsc errors.
- Ruling: UI install uses pnpm 7.33.7 matching lockfile 5.4; installed dependencies without changing lockfile. Logged-in end-to-end UI checks require a running application and remain in integration gates.
- Ruling: Server errorMsg is no longer copied or logged because connector errors can contain credentials; diagnose remotely with jobId — less inline error detail.
- Ruling: Official 2.3.8 RestHttpGetCommandProcessor maps running-job and job-info to the same handler and reads finished state; keep direct V1 query, no expensive finished-jobs scan. Both 2.3.8 and 2.3.12 return only jobId when missing; classify that response NOT_FOUND for bounded retry — no runtime cluster support claim.
- Ruling: Add PENDING (2.3.12 JobStatus) as a normal transitional state. SAVEPOINT_DONE without local stop remains failure to avoid treating an incomplete batch as successful.
- Ruling: Start the 60-second stop budget once jobId is available and stop is reserved, not when cancellation arrives during submit — otherwise a slow successful submit could leave no time to stop its job.
- Ruling: Abort only in-flight status reads on cancellation; never abort submit, since its returned jobId is needed to stop the accepted job. Remaining-budget HTTP calls use a daemon deadline timer cancelled in finally.
- Ruling: Official source confirms stopWithSavePoint and SAVEPOINT_DONE on 2.3.8/2.3.12; expose an opt-in false-default switch with deployment-verification warning, while actual-cluster acceptance remains pending.
- Ruling: Full reactor Spotless is blocked by the unchanged root pom.xml schemaLocation formatting. Preserve failure, validate touched files separately, and run functional reactor with spotless.skip=true — root formatting debt remains.
- Ruling: Follow repository flexmark output including its final blank line; git diff --check reports new-blank-line-at-EOF for formatted Markdown, not a Java/UI whitespace defect.
- Final: Ruling: Real-cluster compatibility and Worker/browser acceptance stay pending because user confirmed no test environment — production runtime behavior still needs validation.
- Final: Ruling: Shared Worker context logging remains a separate documented audit; fix secrets escaping plugin parser boundaries now — shared logs can still expose context if global configuration is unsafe.
- Final: Ruling: Preserve conservative unconfirmed-stop result after stop response loss, with no duplicate POST — may report failure even when remote stop succeeded; reconcile by jobId.
- Final: Ruling: Keep false-default flags and strict-boolean UI serialization; browser acceptance remains pending — actual login/edit flows unverified.
- Final: Ruling: Preserve unchanged root POM formatting failure, scoped checks plus functional reactor pass — whole reactor style check remains red.

