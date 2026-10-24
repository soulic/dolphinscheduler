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
import static org.apache.dolphinscheduler.plugin.task.api.TaskConstants.EXIT_CODE_KILL;
import static org.apache.dolphinscheduler.plugin.task.api.TaskConstants.EXIT_CODE_SUCCESS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.nullable;
import static org.mockito.Mockito.when;

import org.apache.dolphinscheduler.common.utils.JSONUtils;
import org.apache.dolphinscheduler.plugin.task.api.TaskCallBack;
import org.apache.dolphinscheduler.plugin.task.api.TaskException;
import org.apache.dolphinscheduler.plugin.task.api.TaskExecutionContext;
import org.apache.dolphinscheduler.plugin.task.api.enums.TaskExecutionStatus;
import org.apache.dolphinscheduler.plugin.task.api.model.Property;
import org.apache.dolphinscheduler.plugin.task.api.model.ResourceInfo;
import org.apache.dolphinscheduler.plugin.task.api.resource.ResourceContext;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

class SeatunnelxTaskTest {

    static class RecordingTask extends SeatunnelxTask {

        final List<Long> delays = new ArrayList<>();
        boolean interruptSleep;
        boolean advanceClock;
        long clock;

        long nanoTime() {
            return advanceClock ? clock : System.nanoTime();
        }

        RecordingTask(TaskExecutionContext context) {
            super(context);
        }

        @Override
        void sleepBeforeNextPoll(long delayMs) throws InterruptedException {
            delays.add(delayMs);
            if (advanceClock) {
                clock += TimeUnit.MILLISECONDS.toNanos(delayMs);
            }
            if (interruptSleep || Thread.currentThread().isInterrupted()) {
                throw new InterruptedException();
            }
        }
    }

    static RecordingTask trackingTask(MockWebServer server, String restoredId) {
        SeatunnelxParameters params = SeatunnelxParametersTest.validParameters();
        params.setApiUrl(server.url("/").toString());
        TaskExecutionContext context = new TaskExecutionContext();
        context.setTaskParams(JSONUtils.toJsonString(params));
        context.setAppIds(restoredId);
        RecordingTask task = new RecordingTask(context);
        task.init();
        if (restoredId != null) {
            task.setAppIds(restoredId);
        }
        return task;
    }

    static MockResponse status(String status) {
        return new MockResponse().setBody("{\"jobId\":\"123\",\"jobStatus\":\"" + status + "\"}");
    }

    @Test
    @Timeout(3)
    void testTransientQueryFailureDoesNotResubmit() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setBody("{\"jobId\":123}"));
            server.enqueue(new MockResponse().setResponseCode(503));
            server.enqueue(status("FINISHED"));
            RecordingTask task = trackingTask(server, null);
            task.handle(mock(TaskCallBack.class));
            assertEquals(EXIT_CODE_SUCCESS, task.getExitStatusCode());
            assertEquals(Arrays.asList(1000L), task.delays);
            assertEquals(3, server.getRequestCount());
            assertEquals("POST", server.takeRequest().getMethod());
            assertEquals("GET", server.takeRequest().getMethod());
            assertEquals("GET", server.takeRequest().getMethod());
        }
    }

    @Test
    @Timeout(3)
    void testConsecutiveFailuresExhaustRetryBudget() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            for (int i = 0; i < 4; i++) {
                server.enqueue(new MockResponse().setResponseCode(503));
            }
            RecordingTask task = trackingTask(server, "123");
            TaskException error = assertThrows(TaskException.class, task::trackApplicationStatus);
            assertTrue(error.getMessage().contains("may still be running"));
            assertEquals(Arrays.asList(1000L, 2000L, 4000L), task.delays);
            assertEquals(4, server.getRequestCount());
            assertEquals("123", task.getAppIds());
            assertEquals(EXIT_CODE_FAILURE, task.getExitStatusCode());
        }
    }

    @Test
    @Timeout(3)
    void testSuccessfulQueryResetsRetryBudget() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setResponseCode(503));
            server.enqueue(status("RUNNING"));
            server.enqueue(new MockResponse().setResponseCode(404));
            server.enqueue(status("FINISHED"));
            RecordingTask task = trackingTask(server, "123");
            task.trackApplicationStatus();
            assertEquals(EXIT_CODE_SUCCESS, task.getExitStatusCode());
            assertEquals(Arrays.asList(1000L, 10000L, 1000L), task.delays);
        }
    }

    @Test
    @Timeout(3)
    void testAuthenticationFailureDoesNotRetry() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setResponseCode(401));
            RecordingTask task = trackingTask(server, "123");
            assertThrows(TaskException.class, task::trackApplicationStatus);
            assertTrue(task.delays.isEmpty());
            assertEquals(1, server.getRequestCount());
        }
    }

    @Test
    @Timeout(3)
    void testRestoredApplicationOnlyQueries() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(status("FINISHED"));
            RecordingTask task = trackingTask(server, "123");
            task.handle(mock(TaskCallBack.class));
            assertEquals(EXIT_CODE_SUCCESS, task.getExitStatusCode());
            assertEquals(1, server.getRequestCount());
            assertEquals("GET", server.takeRequest().getMethod());
        }
    }

    @Test
    @Timeout(3)
    void testUnknowableAndMissingJobAreRetried() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setBody("{\"jobId\":\"123\"}"));
            server.enqueue(status("UNKNOWABLE"));
            server.enqueue(status("FINISHED"));
            RecordingTask task = trackingTask(server, "123");
            task.trackApplicationStatus();
            assertEquals(EXIT_CODE_SUCCESS, task.getExitStatusCode());
            assertEquals(Arrays.asList(1000L, 2000L), task.delays);
        }
    }

    @Test
    @Timeout(3)
    void testUnknownStatusFailsInsteadOfWaitingForever() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(status("NEW_UNKNOWN_STATUS"));
            RecordingTask task = trackingTask(server, "123");
            assertThrows(TaskException.class, task::trackApplicationStatus);
            assertTrue(task.delays.isEmpty());
        }
    }

    @Test
    @Timeout(3)
    void testTrackingPreservesThreadInterruption() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(status("RUNNING"));
            RecordingTask task = trackingTask(server, "123");
            task.interruptSleep = true;
            try {
                assertThrows(TaskException.class, task::trackApplicationStatus);
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
        }
    }

    @Test
    @Timeout(3)
    void testKnownTransitionStates() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            for (String state : new String[]{"INITIALIZING", "CREATED", "PENDING", "SCHEDULED", "RUNNING", "FAILING",
                    "DOING_SAVEPOINT", "CANCELING", "FINISHED"}) {
                server.enqueue(status(state));
            }
            RecordingTask task = trackingTask(server, "123");
            task.trackApplicationStatus();
            assertEquals(EXIT_CODE_SUCCESS, task.getExitStatusCode());
            assertEquals(8, task.delays.size());
        }
    }

    @Test
    void testRemoteFailureAndExternalCancellationAreFailures() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            for (String state : new String[]{"FAILED", "CANCELED", "SAVEPOINT_DONE"}) {
                server.enqueue(status(state));
                RecordingTask task = trackingTask(server, "123");
                task.trackApplicationStatus();
                assertEquals(EXIT_CODE_FAILURE, task.getExitStatusCode());
                assertTrue(task.delays.isEmpty());
            }
        }
    }

    @Test
    @Timeout(5)
    void testCancelRequiresTerminalConfirmation() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setBody("{\"jobId\":\"123\"}"));
            server.enqueue(status("RUNNING"));
            server.enqueue(status("CANCELED"));
            RecordingTask task = trackingTask(server, "123");
            task.cancelApplication();
            assertEquals(-1, task.getExitStatusCode());
            task.trackApplicationStatus();
            assertEquals(EXIT_CODE_KILL, task.getExitStatusCode());
            assertEquals(TaskExecutionStatus.KILL, task.getExitStatus());
            assertEquals(3, server.getRequestCount());
        }
    }

    @Test
    @Timeout(5)
    void testCancelDuringSubmitStopsPublishedJob() throws Exception {
        CountDownLatch submitted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Dispatcher() {

                @Override
                public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
                    if (request.getPath().startsWith("/submit-job")) {
                        submitted.countDown();
                        assertTrue(release.await(3, TimeUnit.SECONDS));
                        return new MockResponse().setBody("{\"jobId\":\"123\"}");
                    }
                    if (request.getPath().equals("/stop-job")) {
                        return new MockResponse().setBody("{\"jobId\":\"123\"}");
                    }
                    return status("CANCELED");
                }
            });
            server.start();
            RecordingTask task = trackingTask(server, null);
            Future<?> execution = executor.submit(() -> task.handle(mock(TaskCallBack.class)));
            assertTrue(submitted.await(3, TimeUnit.SECONDS));
            task.cancelApplication();
            release.countDown();
            execution.get(3, TimeUnit.SECONDS);
            assertEquals(EXIT_CODE_KILL, task.getExitStatusCode());
            assertEquals(3, server.getRequestCount());
            assertTrue(server.takeRequest().getPath().startsWith("/submit-job"));
            assertEquals("/stop-job", server.takeRequest().getPath());
            assertEquals("/job-info/123", server.takeRequest().getPath());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void testCancelRecoveredJob() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setBody("{\"jobId\":\"123\"}"));
            server.enqueue(status("CANCELED"));
            SeatunnelxParameters params = SeatunnelxParametersTest.validParameters();
            params.setApiUrl(server.url("/").toString());
            TaskExecutionContext context = new TaskExecutionContext();
            context.setTaskParams(JSONUtils.toJsonString(params));
            context.setAppIds("123");
            RecordingTask task = new RecordingTask(context);
            task.init();
            task.cancelApplication();
            task.handle(mock(TaskCallBack.class));
            assertEquals(EXIT_CODE_KILL, task.getExitStatusCode());
            assertEquals(2, server.getRequestCount());
            assertEquals("/stop-job", server.takeRequest().getPath());
        }
    }

    @Test
    void testCompletionWinsCancelRace() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(status("FINISHED"));
            server.enqueue(new MockResponse().setBody("{\"jobId\":\"123\"}"));
            RecordingTask task = trackingTask(server, "123");
            task.trackApplicationStatus();
            task.cancelApplication();
            assertEquals(EXIT_CODE_SUCCESS, task.getExitStatusCode());
            assertEquals(1, server.getRequestCount());
        }
    }

    @Test
    void testSavePointFlag() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setBody("{\"jobId\":\"123\"}"));
            server.enqueue(status("SAVEPOINT_DONE"));
            RecordingTask task = trackingTask(server, "123");
            ((SeatunnelxParameters) task.getParameters()).setStopWithSavePoint(true);
            task.cancelApplication();
            RecordedRequest request = server.takeRequest(1, TimeUnit.SECONDS);
            assertNotNull(request);
            assertTrue(request.getBody().readUtf8().contains("\"isStopWithSavePoint\":true"));
            task.trackApplicationStatus();
            assertEquals(EXIT_CODE_KILL, task.getExitStatusCode());
        }
    }

    @Test
    @Timeout(5)
    void testStopUnconfirmedDeadline() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.setDispatcher(new Dispatcher() {

                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    return request.getPath().equals("/stop-job")
                            ? new MockResponse().setBody("{\"jobId\":\"123\"}")
                            : status("RUNNING");
                }
            });
            RecordingTask task = trackingTask(server, "123");
            task.advanceClock = true;
            task.cancelApplication();
            TaskException error = assertThrows(TaskException.class, task::trackApplicationStatus);
            assertTrue(error.getMessage().contains("stop was not confirmed"));
            assertEquals(EXIT_CODE_FAILURE, task.getExitStatusCode());
            assertEquals("123", task.getAppIds());
            assertTrue(task.clock >= TimeUnit.SECONDS.toNanos(60));
        }
    }

    @Test
    void testCancelBeforeSubmissionDoesNotStartJob() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setBody("{\"jobId\":\"123\"}"));
            server.enqueue(status("FINISHED"));
            RecordingTask task = trackingTask(server, null);
            task.cancelApplication();
            task.handle(mock(TaskCallBack.class));
            assertEquals(EXIT_CODE_KILL, task.getExitStatusCode());
            assertEquals(0, server.getRequestCount());
        }
    }

    @Test
    @Timeout(5)
    void testCancelInterruptsInFlightStatusQuery() throws Exception {
        CountDownLatch queried = new CountDownLatch(1);
        AtomicInteger queries = new AtomicInteger();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Dispatcher() {

                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    if (request.getPath().equals("/stop-job")) {
                        return new MockResponse().setBody("{\"jobId\":\"123\"}");
                    }
                    if (queries.incrementAndGet() == 1) {
                        queried.countDown();
                        return status("RUNNING").setBodyDelay(2, TimeUnit.SECONDS);
                    }
                    return status("CANCELED");
                }
            });
            server.start();
            RecordingTask task = trackingTask(server, "123");
            Future<?> execution = executor.submit(task::trackApplicationStatus);
            assertTrue(queried.await(1, TimeUnit.SECONDS));
            task.cancelApplication();
            execution.get(1, TimeUnit.SECONDS);
            assertEquals(EXIT_CODE_KILL, task.getExitStatusCode());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void testCancelBeforeInitUsesRecoveredId() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setBody("{\"jobId\":\"123\"}"));
            server.enqueue(status("CANCELED"));
            SeatunnelxParameters params = SeatunnelxParametersTest.validParameters();
            params.setApiUrl(server.url("/").toString());
            TaskExecutionContext context = new TaskExecutionContext();
            context.setTaskParams(JSONUtils.toJsonString(params));
            context.setAppIds("123");
            RecordingTask task = new RecordingTask(context);
            task.cancelApplication();
            task.init();
            task.handle(mock(TaskCallBack.class));
            assertEquals(EXIT_CODE_KILL, task.getExitStatusCode());
            assertEquals("/stop-job", server.takeRequest().getPath());
        }
    }

    @Test
    void testMalformedTaskParamsNeverExposeSecrets() {
        for (String json : new String[]{
                "{\"password\":\"parse-secret\",\"rawScript\":\"token-secret\",\"pollInterval\":\"invalid\"}",
                "{\"password\":\"parse-secret\",\"rawScript\":\"token-secret\""}) {
            TaskExecutionContext context = new TaskExecutionContext();
            context.setTaskParams(json);
            RuntimeException initError = assertThrows(RuntimeException.class, () -> new SeatunnelxTask(context).init());
            RuntimeException channelError =
                    assertThrows(RuntimeException.class, () -> new SeatunnelxTaskChannel().parseParameters(json));
            for (RuntimeException error : Arrays.asList(initError, channelError)) {
                StringWriter trace = new StringWriter();
                error.printStackTrace(new PrintWriter(trace));
                assertFalse(trace.toString().contains("parse-secret"));
                assertFalse(trace.toString().contains("token-secret"));
                assertEquals(TaskException.class, error.getClass());
                assertEquals(null, error.getCause());
            }
        }
    }

    @Test
    @Timeout(6)
    void testCancellationBetweenPollDecisionAndWaitIsNotLost() throws Exception {
        CountDownLatch beforeWait = new CountDownLatch(1);
        CountDownLatch releaseWait = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(status("RUNNING"));
            server.enqueue(new MockResponse().setBody("{\"jobId\":\"123\"}"));
            server.enqueue(status("CANCELED"));
            SeatunnelxParameters params = SeatunnelxParametersTest.validParameters();
            params.setApiUrl(server.url("/").toString());
            params.setPollInterval(86400);
            TaskExecutionContext context = new TaskExecutionContext();
            context.setTaskParams(JSONUtils.toJsonString(params));
            context.setAppIds("123");
            SeatunnelxTask task = new SeatunnelxTask(context) {

                @Override
                void sleepBeforeNextPoll(long delayMs) throws InterruptedException {
                    beforeWait.countDown();
                    assertTrue(releaseWait.await(3, TimeUnit.SECONDS));
                    super.sleepBeforeNextPoll(delayMs);
                }
            };
            task.init();
            Future<?> execution = executor.submit(task::trackApplicationStatus);
            assertTrue(beforeWait.await(1, TimeUnit.SECONDS));
            task.cancelApplication();
            releaseWait.countDown();
            execution.get(3, TimeUnit.SECONDS);
            assertEquals(EXIT_CODE_KILL, task.getExitStatusCode());
        } finally {
            releaseWait.countDown();
            executor.shutdownNow();
        }
    }

    private static final String CONFIG =
            "env { label = \"中文\" }\npath = \"C:\\\\tmp\"\nday = \"${biz_date}\"\nother = ${hocon_var}";

    @Test
    void testInlineConfigParameterSubstitution() throws Exception {
        assertEquals(CONFIG.replace("${biz_date}", "2026-10-23"), submitConfig(true, true));
    }

    @Test
    void testResourceConfigParameterSubstitution() throws Exception {
        assertEquals(CONFIG.replace("${biz_date}", "2026-10-23"), submitConfig(false, true));
    }

    @Test
    void testSubstitutionDisabledPreservesHocon() throws Exception {
        assertEquals(CONFIG, submitConfig(true, false));
        assertEquals(CONFIG, submitConfig(false, null));
    }

    private String submitConfig(boolean custom, Boolean substitute) throws Exception {
        Path resourceFile = Files.createTempFile("seatunnelx-test", ".conf");
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setBody("{\"jobId\":\"123\"}"));
            SeatunnelxParameters params = SeatunnelxParametersTest.validParameters();
            params.setApiUrl(server.url("/").toString());
            params.setUseCustom(custom);
            params.setEnableParameterSubstitution(substitute);
            params.setRawScript(CONFIG);
            ResourceInfo resource = new ResourceInfo();
            resource.setResourceName("/config.conf");
            params.setResourceList(Collections.singletonList(resource));
            Files.write(resourceFile, CONFIG.getBytes(StandardCharsets.UTF_8));
            ResourceContext resources = new ResourceContext();
            resources.addResourceItem(new ResourceContext.ResourceItem("/config.conf", resourceFile.toString()));
            TaskExecutionContext context = new TaskExecutionContext();
            context.setTaskParams(JSONUtils.toJsonString(params));
            context.setResourceContext(resources);
            Property date = new Property();
            date.setValue("2026-10-23");
            context.setPrepareParamsMap(Collections.singletonMap("biz_date", date));
            SeatunnelxTask task = new SeatunnelxTask(context);
            task.init();
            task.submitApplication();
            RecordedRequest request = server.takeRequest(1, TimeUnit.SECONDS);
            assertNotNull(request);
            assertEquals("/submit-job?format=hocon", request.getPath());
            assertEquals("123", task.getAppIds());
            return request.getBody().readUtf8();
        } finally {
            Files.deleteIfExists(resourceFile);
        }
    }

    @Test
    void testMissingResourceHasActionableError() {
        SeatunnelxParameters params = SeatunnelxParametersTest.validParameters();
        params.setUseCustom(false);
        ResourceInfo resource = new ResourceInfo();
        resource.setResourceName("/missing.conf");
        params.setResourceList(Collections.singletonList(resource));
        SeatunnelxTask task = task(params);
        task.init();
        TaskException error = assertThrows(TaskException.class, task::submitApplication);
        assertTrue(error.getMessage().contains("resource"));
    }

    static SeatunnelxTask task(SeatunnelxParameters params) {
        TaskExecutionContext context = new TaskExecutionContext();
        context.setTaskParams(JSONUtils.toJsonString(params));
        return new SeatunnelxTask(context);
    }

    static void client(SeatunnelxTask task, SeatunnelApiClient client) throws Exception {
        Field field = SeatunnelxTask.class.getDeclaredField("seatunnelApiClient");
        field.setAccessible(true);
        field.set(task, client);
    }

    @Test
    void testLogsExcludeSecrets() throws Exception {
        SeatunnelxParameters params = SeatunnelxParametersTest.validParameters();
        params.setUsername("user");
        params.setPassword("api-secret");
        params.setRawScript("password = \"db-secret\"\ntoken = \"token-secret\"\naccess_key = \"key-secret\"");
        Logger logger = (Logger) LoggerFactory.getLogger(SeatunnelxTask.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            SeatunnelxTask task = task(params);
            task.init();
            SeatunnelApiClient client = mock(SeatunnelApiClient.class);
            when(client.submitJob(anyString(), nullable(String.class))).thenReturn("123");
            client(task, client);
            task.submitApplication();
            StringBuilder logs = new StringBuilder();
            appender.list.forEach(event -> logs.append(event.getFormattedMessage()));
            for (String secret : new String[]{"api-secret", "db-secret", "token-secret", "key-secret"}) {
                assertFalse(logs.toString().contains(secret), "log leaked " + secret);
            }
            assertEquals("123", task.getAppIds());
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
