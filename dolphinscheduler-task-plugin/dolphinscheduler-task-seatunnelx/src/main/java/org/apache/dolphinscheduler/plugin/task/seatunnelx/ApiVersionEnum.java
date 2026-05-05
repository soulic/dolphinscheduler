package org.apache.dolphinscheduler.plugin.task.seatunnelx;

import lombok.Getter;

@Getter
public enum ApiVersionEnum {
    V1("/hazelcast/rest/maps/"),
    V2("/");

    private final String pathPrefix;

    ApiVersionEnum(String pathPrefix) {
        this.pathPrefix = pathPrefix;
    }
}
