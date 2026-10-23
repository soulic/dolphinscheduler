/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.dolphinscheduler.plugin.task.seatunnelx;

import static org.apache.dolphinscheduler.plugin.task.api.TaskConstants.EXIT_CODE_FAILURE;
import static org.apache.dolphinscheduler.plugin.task.api.TaskConstants.EXIT_CODE_SUCCESS;

import org.apache.dolphinscheduler.common.utils.JSONUtils;
import org.apache.dolphinscheduler.plugin.task.api.AbstractRemoteTask;
import org.apache.dolphinscheduler.plugin.task.api.TaskException;
import org.apache.dolphinscheduler.plugin.task.api.TaskExecutionContext;
import org.apache.dolphinscheduler.plugin.task.api.parameters.AbstractParameters;
import org.apache.dolphinscheduler.plugin.task.api.resource.ResourceContext;
import org.apache.dolphinscheduler.plugin.task.api.utils.ParameterUtils;

import org.apache.commons.lang3.StringUtils;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

import lombok.extern.slf4j.Slf4j;

/**
 * Submits a remote SeaTunnel job and follows the jobId recorded by AbstractRemoteTask.
 * Configuration resources must already be downloaded by the Worker before init/handle.
 */
@Slf4j
public class SeatunnelxTask extends AbstractRemoteTask {

    private final TaskExecutionContext taskExecutionContext;
    private SeatunnelxParameters seatunnelxParameters;
    private SeatunnelApiClient seatunnelApiClient;
    private String jobId;

    protected SeatunnelxTask(TaskExecutionContext taskExecutionContext) {
        super(taskExecutionContext);
        this.taskExecutionContext = taskExecutionContext;
    }

    @Override
    public void init() {
        final String taskParams = taskExecutionContext.getTaskParams();
        this.seatunnelxParameters = JSONUtils.parseObject(taskParams, SeatunnelxParameters.class);
        if (this.seatunnelxParameters == null || !this.seatunnelxParameters.checkParameters()) {
            throw new TaskException("Invalid SeaTunnel API task parameter: "
                    + (seatunnelxParameters == null ? "taskParams" : seatunnelxParameters.validationError()));
        }
        log.info("Initialize SeaTunnel API task: version={}, configurationSource={}",
                seatunnelxParameters.getApiVersion(),
                Boolean.TRUE.equals(seatunnelxParameters.getUseCustom()) ? "inline" : "resource");
        this.seatunnelApiClient = new SeatunnelApiClient(
                seatunnelxParameters.getApiUrl(),
                seatunnelxParameters.getApiVersion(),
                seatunnelxParameters.getUsername(),
                seatunnelxParameters.getPassword());
    }

    @Override
    public void submitApplication() throws TaskException {
        try {
            String jobConfig = buildJobConfig();
            log.info("Submit SeaTunnel job: configurationLength={}", jobConfig.length());
            jobId = seatunnelApiClient.submitJob(jobConfig, seatunnelxParameters.getJobName());
            setAppIds(jobId);
            log.info("SeaTunnel job submitted successfully, jobId: {}", jobId);
        } catch (TaskException e) {
            setExitStatusCode(EXIT_CODE_FAILURE);
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            setExitStatusCode(EXIT_CODE_FAILURE);
            throw new TaskException("SeaTunnel API task submit interrupted", e);
        } catch (Exception e) {
            setExitStatusCode(EXIT_CODE_FAILURE);
            throw new TaskException("Failed to submit SeaTunnel job via REST API", e);
        }
    }

    /**
     * One tracking thread owns remote status. Query failures receive three bounded retries;
     * exhausting them leaves the remote job untouched and keeps its id available for reconciliation.
     */
    @Override
    public void trackApplicationStatus() throws TaskException {
        String currentJobId = StringUtils.isNotEmpty(getAppIds()) ? getAppIds() : jobId;
        if (StringUtils.isEmpty(currentJobId)) {
            setExitStatusCode(EXIT_CODE_FAILURE);
            throw new TaskException("Cannot track SeaTunnel job status: jobId is empty");
        }
        int consecutiveFailures = 0;
        try {
            while (true) {
                try {
                    String status = seatunnelApiClient.getJobStatus(currentJobId).getJobStatus();
                    if (SeatunnelxConstants.STATUS_UNKNOWABLE.equals(status)) {
                        throw new SeatunnelApiException(SeatunnelApiException.ErrorKind.NOT_FOUND, null);
                    }
                    if (status == null) {
                        throw new SeatunnelApiException(SeatunnelApiException.ErrorKind.PROTOCOL, null);
                    }
                    switch (status) {
                        case SeatunnelxConstants.STATUS_FINISHED:
                            setExitStatusCode(EXIT_CODE_SUCCESS);
                            log.info("SeaTunnel job {} finished successfully", currentJobId);
                            return;
                        case SeatunnelxConstants.STATUS_FAILED:
                        case SeatunnelxConstants.STATUS_CANCELED:
                        case "SAVEPOINT_DONE":
                            setExitStatusCode(EXIT_CODE_FAILURE);
                            log.warn("SeaTunnel job {} ended with status {}; inspect the remote logs", currentJobId,
                                    status);
                            return;
                        case "INITIALIZING":
                        case "CREATED":
                        case "PENDING":
                        case "SCHEDULED":
                        case SeatunnelxConstants.STATUS_RUNNING:
                        case "FAILING":
                        case "CANCELING":
                        case "DOING_SAVEPOINT":
                            break;
                        default:
                            throw new SeatunnelApiException(SeatunnelApiException.ErrorKind.PROTOCOL, null);
                    }
                    consecutiveFailures = 0;
                    sleepBeforeNextPoll(seatunnelxParameters.getPollInterval() * 1000L);
                } catch (SeatunnelApiException e) {
                    boolean retryable = e.getKind() == SeatunnelApiException.ErrorKind.TRANSIENT
                            || e.getKind() == SeatunnelApiException.ErrorKind.NOT_FOUND;
                    if (!retryable || ++consecutiveFailures > 3) {
                        throw new TaskException("Cannot query SeaTunnel job " + currentJobId
                                + "; remote job may still be running", e);
                    }
                    log.warn("SeaTunnel job {} query failed: kind={}, retry={}/3", currentJobId,
                            e.getKind(), consecutiveFailures);
                    sleepBeforeNextPoll(1000L << (consecutiveFailures - 1));
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            setExitStatusCode(EXIT_CODE_FAILURE);
            throw new TaskException("SeaTunnel API task tracking interrupted; remote job may still be running");
        } catch (TaskException e) {
            setExitStatusCode(EXIT_CODE_FAILURE);
            throw e;
        } catch (Exception e) {
            setExitStatusCode(EXIT_CODE_FAILURE);
            throw new TaskException("Failed to track SeaTunnel job; remote job may still be running");
        }
    }

    void sleepBeforeNextPoll(long delayMs) throws InterruptedException {
        Thread.sleep(delayMs);
    }

    @Override
    public void cancelApplication() throws TaskException {
        String currentJobId = StringUtils.isNotEmpty(getAppIds()) ? getAppIds() : jobId;
        if (StringUtils.isEmpty(currentJobId)) {
            log.warn("Cannot cancel SeaTunnel job: jobId is empty");
            return;
        }
        try {
            seatunnelApiClient.stopJob(currentJobId);
            log.info("SeaTunnel job {} stop request sent", currentJobId);
        } catch (Exception e) {
            throw new TaskException("Failed to stop SeaTunnel job: " + currentJobId, e);
        }
    }

    @Override
    public List<String> getApplicationIds() throws TaskException {
        if (StringUtils.isNotEmpty(getAppIds())) {
            return Collections.singletonList(getAppIds());
        }
        return Collections.emptyList();
    }

    @Override
    public AbstractParameters getParameters() {
        return seatunnelxParameters;
    }

    /** Reads UTF-8 configuration; scheduler replacement is opt-in to preserve native HOCON variables. */
    private String buildJobConfig() throws Exception {
        String configContent;
        if (Boolean.TRUE.equals(seatunnelxParameters.getUseCustom())) {
            configContent = seatunnelxParameters.getRawScript();
        } else {
            ResourceContext resourceContext = taskExecutionContext.getResourceContext();
            if (resourceContext == null) {
                throw new TaskException("SeaTunnel configuration resource context is unavailable");
            }
            try {
                String resourceFileName = seatunnelxParameters.getResourceList().get(0).getResourceName();
                String localPath = resourceContext.getResourceItem(resourceFileName).getResourceAbsolutePathInLocal();
                if (StringUtils.isBlank(localPath)) {
                    throw new TaskException("SeaTunnel configuration resource local path is unavailable");
                }
                configContent =
                        org.apache.commons.io.FileUtils.readFileToString(new File(localPath), StandardCharsets.UTF_8);
            } catch (IOException | IllegalArgumentException e) {
                throw new TaskException("SeaTunnel configuration resource is unavailable or unreadable");
            }
        }
        if (Boolean.TRUE.equals(seatunnelxParameters.getEnableParameterSubstitution())) {
            return ParameterUtils.convertParameterPlaceholders(configContent,
                    ParameterUtils.convert(taskExecutionContext.getPrepareParamsMap()));
        }
        return configContent;
    }
}
