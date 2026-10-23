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

import lombok.Getter;

/** A safe protocol error: never stores response bodies, credentials or unsafe underlying causes. */
@Getter
public class SeatunnelApiException extends Exception {

    public enum ErrorKind {
        TRANSIENT, AUTHENTICATION, NOT_FOUND, PROTOCOL, REMOTE_REJECTED
    }

    private final ErrorKind kind;
    private final Integer statusCode;

    public SeatunnelApiException(ErrorKind kind, Integer statusCode) {
        super("SeaTunnel API error: kind=" + kind + (statusCode == null ? "" : ", HTTP=" + statusCode));
        this.kind = kind;
        this.statusCode = statusCode;
    }
}
