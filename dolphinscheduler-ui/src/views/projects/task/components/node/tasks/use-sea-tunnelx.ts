import { reactive } from 'vue'
import * as Fields from '../fields/index'
import type { IJsonItem, INodeData, ITaskData } from '../types'

export function useSeaTunnelApi({
  projectCode,
  from = 0,
  readonly,
  data
}: {
  projectCode: number
  from?: number
  readonly?: boolean
  data?: ITaskData
}) {
  const model = reactive({
    name: '',
    taskType: 'SEATUNNELX',
    flag: 'YES',
    description: '',
    timeoutFlag: false,
    localParams: [],
    environmentCode: null,
    failRetryInterval: 1,
    failRetryTimes: 0,
    workerGroup: 'default',
    cpuQuota: -1,
    memoryMax: -1,
    delayTime: 0,
    timeout: 30,
    timeoutNotifyStrategy: ['WARN'],
    apiUrl: '',
    apiVersion: 'V2',
    useCustom: true,
    enableParameterSubstitution: false,
    stopWithSavePoint: false,
    rawScript:
      '{\n' +
      '  "env": {\n' +
      '    "job.mode": "batch"\n' +
      '  },\n' +
      '  "source": [\n' +
      '    {\n' +
      '      "plugin_name": "FakeSource",\n' +
      '      "result_table_name": "fake",\n' +
      '      "row.num": 16\n' +
      '    }\n' +
      '  ],\n' +
      '  "sink": [\n' +
      '    {\n' +
      '      "plugin_name": "Console",\n' +
      '      "source_table_name": ["fake"]\n' +
      '    }\n' +
      '  ]\n' +
      '}',
    resourceFiles: [],
    username: '',
    password: '',
    pollInterval: 10,
    jobName: ''
  } as INodeData)

  return {
    json: [
      Fields.useName(from),
      ...Fields.useTaskDefinition({ projectCode, from, readonly, data, model }),
      Fields.useRunFlag(),
      Fields.useDescription(),
      Fields.useTaskPriority(),
      Fields.useWorkerGroup(projectCode),
      Fields.useEnvironmentName(model, !data?.id),
      ...Fields.useTaskGroup(model, projectCode),
      ...Fields.useFailed(),
      ...Fields.useResourceLimit(),
      Fields.useDelayTime(model),
      ...Fields.useTimeoutAlarm(model),
      ...Fields.useSeaTunnelApi(model),
      Fields.usePreTasks()
    ] as IJsonItem[],
    model
  }
}
