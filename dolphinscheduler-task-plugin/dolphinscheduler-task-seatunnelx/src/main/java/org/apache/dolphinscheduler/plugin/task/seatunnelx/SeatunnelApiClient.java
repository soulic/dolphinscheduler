package org.apache.dolphinscheduler.plugin.task.seatunnelx;

import org.apache.commons.lang3.StringUtils;
import org.apache.http.HttpHeaders;
import org.apache.http.HttpResponse;
import org.apache.http.HttpStatus;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.utils.URIBuilder;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.util.EntityUtils;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import lombok.extern.slf4j.Slf4j;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@Slf4j
public class SeatunnelApiClient {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final String apiUrl;
    private final ApiVersionEnum apiVersion;
    private final String username;
    private final String password;

    public SeatunnelApiClient(String apiUrl, ApiVersionEnum apiVersion, String username, String password) {
        this.apiUrl = apiUrl.endsWith("/") ? apiUrl.substring(0, apiUrl.length() - 1) : apiUrl;
        this.apiVersion = apiVersion;
        this.username = username;
        this.password = password;
    }

    public String submitJob(String jobConfig, String jobName) throws Exception {
        String url = buildUrl(SeatunnelxConstants.SUBMIT_JOB);
        URIBuilder uriBuilder = new URIBuilder(url);
        if (StringUtils.isNotBlank(jobName)) {
            uriBuilder.addParameter(SeatunnelxConstants.JOB_NAME, jobName);
        }
        
        uriBuilder.addParameter(SeatunnelxConstants.FORMART, SeatunnelxConstants.FORMART_HOCON);
        HttpPost httpPost = new HttpPost(uriBuilder.build());
        httpPost.addHeader("Content-Type", "text/plain; charset=utf-8");
        httpPost.setHeader("Accept", "application/json");
        addAuthHeader(httpPost);
        httpPost.setEntity(new StringEntity(jobConfig, StandardCharsets.UTF_8));

        log.info("Submit SeaTunnel job to: {}", uriBuilder.build());
        String response = executeRequest(httpPost);
        log.info("Submit SeaTunnel job response: {}", response);

        JsonNode jsonNode = OBJECT_MAPPER.readTree(response);
        if (jsonNode.has(SeatunnelxConstants.JOB_ID)) {
            return jsonNode.get(SeatunnelxConstants.JOB_ID).asText();
        }
        throw new RuntimeException("Failed to submit SeaTunnel job, response: " + response);
    }

    public JobStatusInfo getJobStatus(String jobId) throws Exception {
        String url;
        if (apiVersion == ApiVersionEnum.V1) {
            url = buildUrl(SeatunnelxConstants.RUNNING_JOB + "/" + jobId);
        } else {
            url = buildUrl(SeatunnelxConstants.JOB_INFO + "/" + jobId);
        }

        HttpGet httpGet = new HttpGet(url);
        httpGet.setHeader("Accept", "application/json");
        addAuthHeader(httpGet);

        log.debug("Query SeaTunnel job status: {}", url);
        String response = executeRequest(httpGet);

        JsonNode jsonNode = OBJECT_MAPPER.readTree(response);
        JobStatusInfo statusInfo = new JobStatusInfo();
        if (jsonNode.has(SeatunnelxConstants.JOB_STATUS)) {
            statusInfo.setJobStatus(jsonNode.get(SeatunnelxConstants.JOB_STATUS).asText());
        }
        if (jsonNode.has(SeatunnelxConstants.ERROR_MSG) && !jsonNode.get(SeatunnelxConstants.ERROR_MSG).isNull()) {
            statusInfo.setErrorMsg(jsonNode.get(SeatunnelxConstants.ERROR_MSG).asText());
        }
        if (jsonNode.has(SeatunnelxConstants.JOB_ID)) {
            statusInfo.setJobId(jsonNode.get(SeatunnelxConstants.JOB_ID).asText());
        }
        return statusInfo;
    }

    public void stopJob(String jobId) throws Exception {
        String url = buildUrl(SeatunnelxConstants.STOP_JOB);
        HttpPost httpPost = new HttpPost(url);
        httpPost.addHeader("Content-Type", "application/json; charset=utf-8");
        httpPost.setHeader("Accept", "application/json");
        addAuthHeader(httpPost);

        String requestBody = String.format("{\"%s\": %s, \"%s\": false}",
                SeatunnelxConstants.JOB_ID, jobId,
                SeatunnelxConstants.IS_STOP_WITH_SAVE_POINT);
        httpPost.setEntity(new StringEntity(requestBody, StandardCharsets.UTF_8));

        log.info("Stop SeaTunnel job: {}, url: {}", jobId, url);
        String response = executeRequest(httpPost);
        log.info("Stop SeaTunnel job response: {}", response);
    }

    private String buildUrl(String endpoint) {
        return apiUrl + apiVersion.getPathPrefix() + endpoint;
    }

    private void addAuthHeader(HttpPost httpPost) {
        if (StringUtils.isNotBlank(username) && StringUtils.isNotBlank(password)) {
            String auth = username + ":" + password;
            String encodedAuth = Base64.getEncoder().encodeToString(auth.getBytes(StandardCharsets.UTF_8));
            httpPost.setHeader(HttpHeaders.AUTHORIZATION, "Basic " + encodedAuth);
        }
    }

    private void addAuthHeader(HttpGet httpGet) {
        if (StringUtils.isNotBlank(username) && StringUtils.isNotBlank(password)) {
            String auth = username + ":" + password;
            String encodedAuth = Base64.getEncoder().encodeToString(auth.getBytes(StandardCharsets.UTF_8));
            httpGet.setHeader(HttpHeaders.AUTHORIZATION, "Basic " + encodedAuth);
        }
    }

    private String executeRequest(HttpPost httpPost) throws Exception {
        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectTimeout(30_000)
                .setSocketTimeout(60_000)
                .build();
        try (
                CloseableHttpClient httpClient = HttpClientBuilder.create()
                        .setDefaultRequestConfig(requestConfig)
                        .build()) {
            HttpResponse response = httpClient.execute(httpPost);
            int statusCode = response.getStatusLine().getStatusCode();
            String result = EntityUtils.toString(response.getEntity());
            if (statusCode != HttpStatus.SC_OK) {
                throw new RuntimeException("HTTP request failed with status: " + statusCode + ", response: " + result);
            }
            return result;
        }
    }

    private String executeRequest(HttpGet httpGet) throws Exception {
        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectTimeout(30_000)
                .setSocketTimeout(60_000)
                .build();
        try (
                CloseableHttpClient httpClient = HttpClientBuilder.create()
                        .setDefaultRequestConfig(requestConfig)
                        .build()) {
            HttpResponse response = httpClient.execute(httpGet);
            int statusCode = response.getStatusLine().getStatusCode();
            String result = EntityUtils.toString(response.getEntity());
            if (statusCode != HttpStatus.SC_OK) {
                throw new RuntimeException("HTTP request failed with status: " + statusCode + ", response: " + result);
            }
            return result;
        }
    }

    @lombok.Getter
    @lombok.Setter
    public static class JobStatusInfo {

        private String jobId;
        private String jobStatus;
        private String errorMsg;
    }
}
