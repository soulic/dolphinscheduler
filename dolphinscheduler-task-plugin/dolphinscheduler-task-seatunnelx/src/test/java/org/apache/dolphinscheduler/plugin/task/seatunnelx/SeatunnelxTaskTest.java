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
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.nullable;
import static org.mockito.Mockito.when;

import org.apache.dolphinscheduler.common.utils.JSONUtils;
import org.apache.dolphinscheduler.plugin.task.api.TaskException;
import org.apache.dolphinscheduler.plugin.task.api.TaskExecutionContext;
import org.apache.dolphinscheduler.plugin.task.api.model.Property;
import org.apache.dolphinscheduler.plugin.task.api.model.ResourceInfo;
import org.apache.dolphinscheduler.plugin.task.api.resource.ResourceContext;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

class SeatunnelxTaskTest {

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
