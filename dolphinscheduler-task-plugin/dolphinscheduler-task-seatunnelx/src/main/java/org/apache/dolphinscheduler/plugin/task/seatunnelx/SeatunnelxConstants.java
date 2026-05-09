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

public class SeatunnelxConstants {

    private SeatunnelxConstants() {
        throw new IllegalStateException("Utility class");
    }

    public static final String SUBMIT_JOB = "submit-job";
    public static final String STOP_JOB = "stop-job";
    public static final String JOB_INFO = "job-info";
    public static final String RUNNING_JOB = "running-job";
    public static final String FINISHED_JOBS = "finished-jobs";
    public static final String FORMART = "format";
    public static final String FORMART_HOCON = "hocon";

    public static final String JOB_ID = "jobId";
    public static final String JOB_NAME = "jobName";
    public static final String JOB_STATUS = "jobStatus";
    public static final String ERROR_MSG = "errorMsg";
    public static final String IS_START_WITH_SAVE_POINT = "isStartWithSavePoint";
    public static final String IS_STOP_WITH_SAVE_POINT = "isStopWithSavePoint";

    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_FINISHED = "FINISHED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_CANCELED = "CANCELED";
    public static final String STATUS_UNKNOWABLE = "UNKNOWABLE";

    public static final int DEFAULT_POLL_INTERVAL_MS = 10_000;

}
