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
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.nullable;
import static org.mockito.Mockito.when;

import org.apache.dolphinscheduler.common.utils.JSONUtils;
import org.apache.dolphinscheduler.plugin.task.api.TaskExecutionContext;

import java.lang.reflect.Field;

import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

class SeatunnelxTaskTest {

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
