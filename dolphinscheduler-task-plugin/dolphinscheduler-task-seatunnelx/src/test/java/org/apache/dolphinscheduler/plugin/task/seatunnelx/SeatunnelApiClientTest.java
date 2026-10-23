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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.TimeUnit;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;

import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

class SeatunnelApiClientTest {

    @Test
    void testStopBusinessRejection() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            SeatunnelApiClient client =
                    new SeatunnelApiClient(server.url("/").toString(), ApiVersionEnum.V2, null, null);
            for (String body : new String[]{"{\"errorMsg\":\"remote-secret\"}", "{\"jobId\":123,\"success\":false}",
                    "{}", "{\"jobId\":456}"}) {
                server.enqueue(new MockResponse().setBody(body));
                Exception error = assertThrows(Exception.class, () -> client.stopJob("123"));
                assertFalse(error.toString().contains("remote-secret"));
                assertEquals("SeatunnelApiException", error.getClass().getSimpleName());
            }
        }
    }

    @Test
    void testRequestsForBothVersions() throws Exception {
        for (ApiVersionEnum version : ApiVersionEnum.values()) {
            try (MockWebServer server = new MockWebServer()) {
                server.start();
                SeatunnelApiClient client =
                        new SeatunnelApiClient(server.url("/proxy///").toString(), version, "user", "secret");
                server.enqueue(new MockResponse().setBody("{\"jobId\":123}"));
                assertEquals("123", client.submitJob("env { label = \"中文\" }", "任务 name"));
                RecordedRequest request = server.takeRequest(1, TimeUnit.SECONDS);
                assertNotNull(request);
                String prefix = version == ApiVersionEnum.V1 ? "/proxy/hazelcast/rest/maps/" : "/proxy/";
                assertTrue(request.getPath().startsWith(prefix + "submit-job?"));
                assertEquals("hocon", request.getRequestUrl().queryParameter("format"));
                assertEquals("任务 name", request.getRequestUrl().queryParameter("jobName"));
                assertEquals("Basic dXNlcjpzZWNyZXQ=", request.getHeader("Authorization"));
                assertEquals("env { label = \"中文\" }", request.getBody().readUtf8());
                server.enqueue(
                        new MockResponse().setBody("{\"jobId\":123,\"jobStatus\":\"FINISHED\",\"errorMsg\":null}"));
                assertEquals("FINISHED", client.getJobStatus("123").getJobStatus());
                request = server.takeRequest(1, TimeUnit.SECONDS);
                assertNotNull(request);
                assertEquals(prefix + (version == ApiVersionEnum.V1 ? "running-job/123" : "job-info/123"),
                        request.getPath());
            }
        }
    }

    @Test
    void testHttpErrorClassification() throws Exception {
        int[] statuses = {401, 403, 404, 429, 500, 502, 503, 504, 400};
        String[] kinds = {"AUTHENTICATION", "AUTHENTICATION", "NOT_FOUND", "TRANSIENT", "TRANSIENT", "TRANSIENT",
                "TRANSIENT", "TRANSIENT", "REMOTE_REJECTED"};
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            SeatunnelApiClient client =
                    new SeatunnelApiClient(server.url("/").toString(), ApiVersionEnum.V2, null, null);
            for (int i = 0; i < statuses.length; i++) {
                server.enqueue(new MockResponse().setResponseCode(statuses[i]).setBody("token-secret"));
                Exception error = assertThrows(Exception.class, () -> client.getJobStatus("123"));
                assertEquals("SeatunnelApiException", error.getClass().getSimpleName());
                assertTrue(error.getMessage().contains(kinds[i]));
                assertTrue(error.getMessage().contains(Integer.toString(statuses[i])));
                assertFalse(error.toString().contains("token-secret"));
                assertEquals(null, error.getCause());
            }
        }
    }

    @Test
    void testMalformedSubmitResponses() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            SeatunnelApiClient client =
                    new SeatunnelApiClient(server.url("/").toString(), ApiVersionEnum.V2, null, null);
            for (String body : new String[]{"", "not-json-token-secret", "null", "{}", "{\"jobId\":null}",
                    "{\"jobId\":\"\"}", "{\"jobId\":{}}"}) {
                server.enqueue(new MockResponse().setBody(body));
                Exception error = assertThrows(Exception.class, () -> client.submitJob("env {}", null));
                assertTrue(error.getMessage().contains("PROTOCOL"));
                assertFalse(error.toString().contains("token-secret"));
            }
        }
    }

    @Test
    void testMalformedStatusResponses() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            SeatunnelApiClient client =
                    new SeatunnelApiClient(server.url("/").toString(), ApiVersionEnum.V2, null, null);
            for (String body : new String[]{"{}", "{\"jobStatus\":null}", "{\"jobStatus\":\" \"}", "[]"}) {
                server.enqueue(new MockResponse().setBody(body));
                Exception error = assertThrows(Exception.class, () -> client.getJobStatus("123"));
                assertTrue(error.getMessage().contains("PROTOCOL"));
            }
        }
    }

    @Test
    void testSubmitResponseLossDoesNotRetry() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST));
            server.enqueue(new MockResponse().setBody("{\"jobId\":456}"));
            SeatunnelApiClient client =
                    new SeatunnelApiClient(server.url("/").toString(), ApiVersionEnum.V2, null, null);
            Exception error = assertThrows(Exception.class, () -> client.submitJob("env {}", null));
            assertTrue(error.getMessage().contains("TRANSIENT"));
            assertEquals(1, server.getRequestCount());
        }
    }

    @Test
    void testClientLogsExcludeResponseSecrets() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(SeatunnelApiClient.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setBody("{\"jobId\":123,\"token\":\"response-secret\"}"));
            SeatunnelApiClient client =
                    new SeatunnelApiClient(server.url("/").toString(), ApiVersionEnum.V2, null, null);
            assertEquals("123", client.submitJob("env {}", null));
            appender.list.forEach(event -> assertFalse(event.getFormattedMessage().contains("response-secret")));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
