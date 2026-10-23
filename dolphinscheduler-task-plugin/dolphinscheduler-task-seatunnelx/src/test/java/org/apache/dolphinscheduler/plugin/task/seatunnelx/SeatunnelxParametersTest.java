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
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.apache.dolphinscheduler.common.utils.JSONUtils;
import org.apache.dolphinscheduler.plugin.task.api.model.ResourceInfo;

import java.util.Arrays;
import java.util.Collections;

import org.junit.jupiter.api.Test;

class SeatunnelxParametersTest {

    static SeatunnelxParameters validParameters() {
        SeatunnelxParameters params = new SeatunnelxParameters();
        params.setApiUrl("http://localhost:5801/proxy/");
        params.setUseCustom(true);
        params.setRawScript("env { job.mode = batch }");
        return params;
    }

    @Test
    void testLegacyDefaults() {
        SeatunnelxParameters params = JSONUtils.parseObject(
                "{\"apiUrl\":\"http://localhost:5801\",\"useCustom\":true,\"rawScript\":\"env {}\"}",
                SeatunnelxParameters.class);
        assertTrue(params.checkParameters());
        assertEquals(ApiVersionEnum.V2, params.getApiVersion());
        assertEquals(10, params.getPollInterval());
        assertTrue(JSONUtils.toJsonString(params).contains("\"enableParameterSubstitution\":false"));
        assertTrue(JSONUtils.toJsonString(params).contains("\"stopWithSavePoint\":false"));
        params.setPollInterval(null);
        assertTrue(params.checkParameters());
        assertEquals(10, params.getPollInterval());
    }

    @Test
    void testInvalidParameters() {
        for (String url : Arrays.asList("", "relative", "ftp://host", "http://user:secret@host",
                "http://host?token=secret", "http://host#fragment", "http:///path")) {
            SeatunnelxParameters params = validParameters();
            params.setApiUrl(url);
            assertFalse(params.checkParameters(), url);
        }
        for (int interval : new int[]{-1, 0, 86401, Integer.MAX_VALUE}) {
            SeatunnelxParameters params = validParameters();
            params.setPollInterval(interval);
            assertFalse(params.checkParameters(), "interval=" + interval);
        }
        SeatunnelxParameters params = validParameters();
        params.setApiVersion(null);
        assertFalse(params.checkParameters());
        params = validParameters();
        params.setUseCustom(null);
        assertFalse(params.checkParameters());
        params = validParameters();
        params.setRawScript(" ");
        assertFalse(params.checkParameters());
        params = validParameters();
        params.setUsername("user");
        assertFalse(params.checkParameters());
        params = validParameters();
        params.setPassword("secret");
        assertFalse(params.checkParameters());
        assertFalse(JSONUtils.parseObject("{\"apiUrl\":\"http://host\",\"useCustom\":true,"
                + "\"rawScript\":\"env {}\",\"apiVersion\":\"invalid\"}", SeatunnelxParameters.class)
                .checkParameters());
    }

    @Test
    void testResourceValidation() {
        SeatunnelxParameters params = validParameters();
        params.setUseCustom(false);
        assertFalse(params.checkParameters());
        params.setResourceList(Collections.emptyList());
        assertFalse(params.checkParameters());
        params.setResourceList(Collections.singletonList(null));
        assertFalse(params.checkParameters());
        ResourceInfo resource = new ResourceInfo();
        params.setResourceList(Collections.singletonList(resource));
        assertFalse(params.checkParameters());
        resource.setResourceName("/config.conf");
        assertTrue(params.checkParameters());
        params.setResourceList(Arrays.asList(resource, resource));
        assertFalse(params.checkParameters());
    }
}
