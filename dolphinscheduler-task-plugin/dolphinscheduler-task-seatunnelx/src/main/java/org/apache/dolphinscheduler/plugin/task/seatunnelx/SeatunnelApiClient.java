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

import static org.apache.dolphinscheduler.plugin.task.seatunnelx.SeatunnelApiException.ErrorKind.AUTHENTICATION;
import static org.apache.dolphinscheduler.plugin.task.seatunnelx.SeatunnelApiException.ErrorKind.NOT_FOUND;
import static org.apache.dolphinscheduler.plugin.task.seatunnelx.SeatunnelApiException.ErrorKind.PROTOCOL;
import static org.apache.dolphinscheduler.plugin.task.seatunnelx.SeatunnelApiException.ErrorKind.REMOTE_REJECTED;
import static org.apache.dolphinscheduler.plugin.task.seatunnelx.SeatunnelApiException.ErrorKind.TRANSIENT;

import org.apache.commons.lang3.StringUtils;
import org.apache.http.HttpHeaders;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpRequestBase;
import org.apache.http.client.methods.HttpUriRequest;
import org.apache.http.client.utils.URIBuilder;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.util.EntityUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.atomic.AtomicReference;

import lombok.Getter;
import lombok.Setter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * SeaTunnel REST transport. The Worker validates parameters before construction.
 * Every request owns and closes its client/response; automatic retries and redirects are disabled
 * because submitting again after a lost response can start a duplicate remote job.
 */
public class SeatunnelApiClient {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private final String apiUrl;
    private final ApiVersionEnum apiVersion;
    private final String username;
    private final String password;
    private final AtomicReference<HttpRequestBase> activeStatusRequest = new AtomicReference<>();
    private volatile boolean cancellationStarted;

    public SeatunnelApiClient(String apiUrl, ApiVersionEnum apiVersion, String username, String password) {
        this.apiUrl = apiUrl.replaceAll("/+$", "");
        this.apiVersion = apiVersion;
        this.username = username;
        this.password = password;
    }

    /** Sends HOCON once. A transport error does not prove that the server rejected submission. */
    public String submitJob(String jobConfig, String jobName) throws Exception {
        URIBuilder uri = new URIBuilder(buildUrl(SeatunnelxConstants.SUBMIT_JOB));
        if (StringUtils.isNotBlank(jobName)) {
            uri.addParameter(SeatunnelxConstants.JOB_NAME, jobName);
        }
        uri.addParameter(SeatunnelxConstants.FORMART, SeatunnelxConstants.FORMART_HOCON);
        HttpPost request = new HttpPost(uri.build());
        request.setHeader(HttpHeaders.CONTENT_TYPE, "text/plain; charset=utf-8");
        request.setEntity(new StringEntity(jobConfig, StandardCharsets.UTF_8));
        JsonNode response = parseObject(executeRequest(request));
        JsonNode jobId = response.get(SeatunnelxConstants.JOB_ID);
        if (jobId == null || !(jobId.isTextual() || jobId.isIntegralNumber()) || StringUtils.isBlank(jobId.asText())) {
            throw new SeatunnelApiException(PROTOCOL, null);
        }
        return jobId.asText();
    }

    public JobStatusInfo getJobStatus(String jobId) throws Exception {
        return getJobStatus(jobId, Long.MAX_VALUE);
    }

    /** Remaining wall-clock budget for cancellation confirmation, including connection and body reads. */
    public JobStatusInfo getJobStatus(String jobId, long remainingMs) throws Exception {
        String endpoint =
                apiVersion == ApiVersionEnum.V1 ? SeatunnelxConstants.RUNNING_JOB : SeatunnelxConstants.JOB_INFO;
        HttpGet request = new HttpGet(buildUrl(endpoint + "/" + jobId));
        activeStatusRequest.set(request);
        JsonNode response;
        try {
            // Cover cancellation racing with registration of a previously unbounded query.
            long budget = cancellationStarted && remainingMs == Long.MAX_VALUE ? 1000 : remainingMs;
            response = parseObject(executeRequest(request, budget));
        } finally {
            activeStatusRequest.compareAndSet(request, null);
        }
        // Both 2.3.8's legacy handler and 2.3.12's service return only jobId when absent.
        JsonNode returnedId = response.get(SeatunnelxConstants.JOB_ID);
        if (response.size() == 1 && returnedId != null && jobId.equals(returnedId.asText())) {
            throw new SeatunnelApiException(NOT_FOUND, null);
        }
        if (returnedId != null && !jobId.equals(returnedId.asText())) {
            throw new SeatunnelApiException(PROTOCOL, null);
        }
        JsonNode status = response.get(SeatunnelxConstants.JOB_STATUS);
        if (status == null || !status.isTextual() || StringUtils.isBlank(status.asText())) {
            throw new SeatunnelApiException(PROTOCOL, null);
        }
        JobStatusInfo result = new JobStatusInfo();
        result.setJobId(jobId);
        result.setJobStatus(status.asText());
        // Error details belong to the remote server's logs, which may contain connector credentials.
        return result;
    }

    /** Interrupts only status reads; an in-flight submit must still publish its returned jobId. */
    public void beginCancellation() {
        cancellationStarted = true;
        HttpRequestBase request = activeStatusRequest.get();
        if (request != null) {
            request.abort();
        }
    }

    public void stopJob(String jobId) throws Exception {
        stopJob(jobId, false);
    }

    public void stopJob(String jobId, boolean stopWithSavePoint) throws Exception {
        stopJob(jobId, stopWithSavePoint, Long.MAX_VALUE);
    }

    /** Acknowledgement is not a terminal status: the task must subsequently observe the job. */
    public void stopJob(String jobId, boolean stopWithSavePoint, long remainingMs) throws Exception {
        HttpPost request = new HttpPost(buildUrl(SeatunnelxConstants.STOP_JOB));
        ObjectNode body = OBJECT_MAPPER.createObjectNode();
        try {
            body.put(SeatunnelxConstants.JOB_ID, Long.parseLong(jobId));
        } catch (NumberFormatException e) {
            throw new SeatunnelApiException(PROTOCOL, null);
        }
        body.put(SeatunnelxConstants.IS_STOP_WITH_SAVE_POINT, stopWithSavePoint);
        request.setHeader(HttpHeaders.CONTENT_TYPE, "application/json; charset=utf-8");
        request.setEntity(new StringEntity(body.toString(), StandardCharsets.UTF_8));
        JsonNode response = parseObject(executeRequest(request, remainingMs));
        JsonNode error = response.get(SeatunnelxConstants.ERROR_MSG);
        if ((error != null && !error.isNull() && StringUtils.isNotBlank(error.asText()))
                || response.hasNonNull("error") || (response.has("success") && !response.get("success").asBoolean())) {
            throw new SeatunnelApiException(REMOTE_REJECTED, null);
        }
        if (!response.hasNonNull(SeatunnelxConstants.JOB_ID)
                || !jobId.equals(response.get(SeatunnelxConstants.JOB_ID).asText())) {
            throw new SeatunnelApiException(PROTOCOL, null);
        }
    }

    private String buildUrl(String endpoint) {
        return apiUrl + apiVersion.getPathPrefix() + endpoint;
    }

    private String executeRequest(HttpUriRequest request) throws SeatunnelApiException {
        return executeRequest(request, Long.MAX_VALUE);
    }

    private String executeRequest(HttpUriRequest request, long remainingMs) throws SeatunnelApiException {
        if (remainingMs <= 0) {
            throw new SeatunnelApiException(TRANSIENT, null);
        }
        request.setHeader(HttpHeaders.ACCEPT, "application/json");
        if (StringUtils.isNotBlank(username) && StringUtils.isNotBlank(password)) {
            String encoded =
                    Base64.getEncoder().encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
            request.setHeader(HttpHeaders.AUTHORIZATION, "Basic " + encoded);
        }
        RequestConfig config = RequestConfig.custom()
                .setConnectTimeout((int) Math.min(30000, remainingMs))
                .setSocketTimeout((int) Math.min(60000, remainingMs)).build();
        // Socket timeouts alone do not bound a response that trickles bytes indefinitely.
        Timer deadline = remainingMs == Long.MAX_VALUE ? null : new Timer("seatunnelx-request-deadline", true);
        if (deadline != null) {
            deadline.schedule(new TimerTask() {

                @Override
                public void run() {
                    ((HttpRequestBase) request).abort();
                }
            }, remainingMs);
        }
        try (
                CloseableHttpClient client = HttpClientBuilder.create().setDefaultRequestConfig(config)
                        .disableAutomaticRetries().disableRedirectHandling().build();
                CloseableHttpResponse response = client.execute(request)) {
            int statusCode = response.getStatusLine().getStatusCode();
            if (statusCode != 200) {
                if (statusCode == 401 || statusCode == 403) {
                    throw new SeatunnelApiException(AUTHENTICATION, statusCode);
                }
                if (statusCode == 404) {
                    throw new SeatunnelApiException(NOT_FOUND, statusCode);
                }
                if (statusCode == 429 || statusCode == 500 || statusCode == 502 || statusCode == 503
                        || statusCode == 504) {
                    throw new SeatunnelApiException(TRANSIENT, statusCode);
                }
                throw new SeatunnelApiException(REMOTE_REJECTED, statusCode);
            }
            return response.getEntity() == null ? ""
                    : EntityUtils.toString(response.getEntity(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new SeatunnelApiException(TRANSIENT, null);
        } finally {
            if (deadline != null) {
                deadline.cancel();
            }
        }
    }

    private JsonNode parseObject(String body) throws SeatunnelApiException {
        try {
            JsonNode result = OBJECT_MAPPER.readTree(body);
            if (result != null && result.isObject()) {
                return result;
            }
        } catch (IOException e) {
            // Do not attach a Jackson exception: its message embeds the response body.
        }
        throw new SeatunnelApiException(PROTOCOL, null);
    }

    @Getter
    @Setter
    public static class JobStatusInfo {

        private String jobId;
        private String jobStatus;
        private String errorMsg;
    }
}
