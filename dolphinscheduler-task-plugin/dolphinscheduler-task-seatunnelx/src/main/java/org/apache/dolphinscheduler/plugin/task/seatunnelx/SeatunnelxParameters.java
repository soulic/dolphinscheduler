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

import org.apache.dolphinscheduler.common.utils.JSONUtils;
import org.apache.dolphinscheduler.plugin.task.api.TaskException;
import org.apache.dolphinscheduler.plugin.task.api.model.ResourceInfo;
import org.apache.dolphinscheduler.plugin.task.api.parameters.AbstractParameters;

import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.BooleanUtils;
import org.apache.commons.lang3.StringUtils;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * REST task configuration. Inline scripts and a single downloaded resource are mutually exclusive.
 * Missing new flags preserve legacy HOCON and stop-without-savepoint behavior.
 */
@Getter
@Setter
@NoArgsConstructor
public class SeatunnelxParameters extends AbstractParameters {

    private String apiUrl;
    private ApiVersionEnum apiVersion = ApiVersionEnum.V2;
    private Boolean useCustom;
    private String rawScript;
    private List<ResourceInfo> resourceList;
    private String username;
    private String password;
    private Integer pollInterval = 10;
    private String jobName;
    private Boolean enableParameterSubstitution = false;
    private Boolean stopWithSavePoint = false;

    /**
     * Shared Worker/channel parsing boundary. JSONUtils exceptions embed the original JSON and
     * Jackson cause, so neither may escape into scheduler logs when configuration is malformed.
     */
    static SeatunnelxParameters fromJson(String taskParams) {
        try {
            SeatunnelxParameters parameters = JSONUtils.parseObject(taskParams, SeatunnelxParameters.class);
            if (parameters != null) {
                return parameters;
            }
        } catch (RuntimeException e) {
            // Deliberately discard the input-bearing exception and its cause.
        }
        throw new TaskException("Invalid SeaTunnel API task parameter: taskParams");
    }

    /** Returns the legacy ten-second default for an omitted or explicitly null interval. */
    public Integer getPollInterval() {
        return pollInterval == null ? 10 : pollInterval;
    }

    @Override
    public boolean checkParameters() {
        return validationError() == null;
    }

    // Field names only: validation errors must never disclose credentials or script content.
    String validationError() {
        if (StringUtils.isBlank(apiUrl)) {
            return "apiUrl";
        }
        try {
            URI uri = new URI(apiUrl);
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                return "apiUrl";
            }
        } catch (URISyntaxException e) {
            return "apiUrl";
        }
        if (apiVersion == null) {
            return "apiVersion";
        }
        if (getPollInterval() < 1 || getPollInterval() > 86400) {
            return "pollInterval";
        }
        if (StringUtils.isNotBlank(username) != StringUtils.isNotBlank(password)) {
            return "username/password";
        }
        if (useCustom == null) {
            return "useCustom";
        }
        if (BooleanUtils.isTrue(useCustom)) {
            return StringUtils.isBlank(rawScript) ? "rawScript" : null;
        }
        if (CollectionUtils.isEmpty(resourceList) || resourceList.size() != 1
                || resourceList.get(0) == null || StringUtils.isBlank(resourceList.get(0).getResourceName())) {
            return "resourceList";
        }
        return null;
    }

    @Override
    public List<ResourceInfo> getResourceFilesList() {
        if (BooleanUtils.isFalse(useCustom) && CollectionUtils.isNotEmpty(resourceList)) {
            return resourceList;
        }
        return java.util.Collections.emptyList();
    }
}
