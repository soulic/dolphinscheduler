# SeaTunnelX REST Task

## Purpose

`SEATUNNELX` submits HOCON configuration from a Worker to a remote SeaTunnel Engine REST API, records its jobId and polls its status. No local SeaTunnel startup script is required. The Worker needs API connectivity and, in resource mode, working resource downloads. Use the [SeaTunnel task](seatunnel.md) for local CLI submission to Flink/Spark.

## Parameters

|          Parameter          |      Default       |                                                                      Behavior                                                                       |
|-----------------------------|--------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------|
| apiUrl                      | Required           | HTTP/HTTPS base URL; an optional reverse proxy path is allowed. Do not append endpoint paths. Embedded credentials, query and fragment are rejected |
| apiVersion                  | V2                 | Endpoint family, not a SeaTunnel release number                                                                                                     |
| useCustom                   | true for new tasks | true requires nonempty rawScript; false requires exactly one UTF-8 resource file                                                                    |
| jobName                     | Optional           | Sent as the jobName query parameter                                                                                                                 |
| username/password           | Empty              | Supply both for Basic Auth; use HTTPS to protect credentials                                                                                        |
| pollInterval                | 10 seconds         | Integer 1–86400; omitted/null uses 10                                                                                                               |
| enableParameterSubstitution | false              | Opt in to scheduler parameter replacement in either configuration source                                                                            |
| stopWithSavePoint           | false              | Verify cluster and connector support first; automatic restore is not provided                                                                       |

Missing new fields on old definitions remain false. Check for collisions between scheduler parameters and native HOCON `${...}` variables before enabling replacement. When off, the configuration is submitted unchanged. Unresolved variables follow the existing scheduler parameter utility behavior rather than being universally rejected.

Examples: `http://seatunnel.example:5801` or `https://gateway.example/seatunnel`. Do not include `/hazelcast/rest/maps/` in the V1 base URL.

## API and Version Evidence

|  Operation  |                      V1                      |            V2            |
|-------------|----------------------------------------------|--------------------------|
| Submit POST | /hazelcast/rest/maps/submit-job?format=hocon | /submit-job?format=hocon |
| Query GET   | /hazelcast/rest/maps/running-job/{jobId}     | /job-info/{jobId}        |
| Stop POST   | /hazelcast/rest/maps/stop-job                | /stop-job                |

|    Release / family    |                                                                   Evidence                                                                    |                                    Acceptance status                                    |
|------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------|
| SeaTunnel 2.3.8 / V1   | RestHttpGetCommandProcessor.handleJobInfoById reads both running and finished states; RestHttpPostCommandProcessor accepts the savepoint flag | Official source inspected and simulated protocol tests; real cluster acceptance pending |
| SeaTunnel 2.3.12 / V2  | JobInfoService, StopJobServlet, BaseService and JobStatus; includes PENDING and SAVEPOINT_DONE                                                | Official source inspected and simulated protocol tests; real cluster acceptance pending |
| Other releases/proxies | No runtime evidence                                                                                                                           | Full acceptance required before production use                                          |

Evidence: official [2.3.8 sources](https://repo.maven.apache.org/maven2/org/apache/seatunnel/seatunnel-engine-server/2.3.8/seatunnel-engine-server-2.3.8-sources.jar) and [2.3.12 sources](https://repo.maven.apache.org/maven2/org/apache/seatunnel/seatunnel-engine-server/2.3.12/seatunnel-engine-server-2.3.12-sources.jar). Source inspection does not establish runtime compatibility.

The inspected V1 handler returns finished jobs, so the plugin does not scan finished-jobs. Both inspected releases return an object containing only jobId when a job is absent; the plugin treats this as temporarily unavailable with bounded retries.

## Status, Retry and Cancellation

- FINISHED maps to SUCCESS and FAILED to FAILURE. An external cancellation/savepoint does not complete a batch successfully and maps to FAILURE.
- Following local cancellation, confirmed CANCELED maps to KILL. With savepoint enabled, confirmed SAVEPOINT_DONE also maps to KILL. Already observed FINISHED remains SUCCESS.
- INITIALIZING, CREATED, PENDING, SCHEDULED, RUNNING, FAILING, CANCELING and DOING_SAVEPOINT keep polling. Unknown statuses and malformed responses fail as protocol errors.
- Network errors, HTTP 429/500/502/503/504, HTTP 404, missing-job objects and UNKNOWABLE receive up to three additional attempts after 1/2/4 seconds. A valid status resets consecutive failures. HTTP 401/403 is not retried.
- Query failures do not stop or resubmit the job. The jobId remains available for reconciliation. A streaming job does not automatically succeed while running; stop it explicitly or configure scheduler timeouts.
- Stop is sent once. An acknowledgement alone is insufficient: the tracking thread observes a terminal state. A 60-second confirmation budget begins when stop is requested for a known jobId, bounding requests and waits. Rejection or expiry reports unconfirmed stop; the job may still be running.
- Cancellation during submission is remembered and applied once the returned jobId is published. Cancellation before submission starts no remote job. Recovery with existing appIds only tracks the original job.

Plugin logs contain configuration source/length, jobId and safe error categories, not full configuration or remote error bodies. Inspect connector errors on the remote server using jobId. Other shared components may log execution context: audit overall logging separately and keep HTTP wire/headers DEBUG logging off.

## Ambiguous Submission Results

Submit/stop POST requests are not automatically retried or redirected. If the server accepts a submit but its response is lost, the plugin cannot establish whether a job was started. Reconcile by submission time, name and any known jobId before deciding to run again.

Scheduler-level failure retries can still start another job. jobName is not an idempotency key and this plugin does not guarantee exactly-once submission. Prefer disabling task retries and reconciling manually for ambiguous results.

## Minimal Acceptance Configuration

Run this on a test cluster in both inline and resource modes and compare remote FINISHED with scheduler SUCCESS. It was not executed against a cluster during this change.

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

## Rollout and Rollback

For each actual release record: exact version, endpoint family, inline/resource execution, substitution switch, authentication, temporary network failure, remote failure, Worker recovery, manual stop, scheduler timeout cancellation, savepoint, lost submit response, matching jobIds and log audit. Do not claim real acceptance while any required scenario remains unverified.

Deploy to test Workers first, then a few noncritical tasks. Stop expansion on state mismatches, duplicate jobs, unconfirmed stops or sensitive logging. Before rollback record running jobIds and materialize any configuration dependent on the new replacement switch into text the old plugin can consume. Revert the plugin/UI without automatically deleting or resubmitting remote jobs.
