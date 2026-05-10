import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { useResources, useCustomParams } from '.'
import type { IJsonItem } from '../types'

export function useSeaTunnelApi(model: { [field: string]: any }): IJsonItem[] {
  const { t } = useI18n()

  const configEditorSpan = computed(() => (model.useCustom ? 24 : 0))
  const resourceEditorSpan = computed(() => (model.useCustom ? 0 : 24))

  return [
    {
      type: 'input',
      field: 'apiUrl',
      name: t('project.node.sea_tunnel_api_url'),
      span: 24,
      props: {
        placeholder: t('project.node.sea_tunnel_api_url_tips')
      },
      validate: {
        trigger: ['input', 'blur'],
        required: true,
        message: t('project.node.sea_tunnel_api_url_tips')
      }
    },
    {
      type: 'select',
      field: 'apiVersion',
      name: t('project.node.sea_tunnel_api_version'),
      span: 12,
      options: API_VERSION_OPTIONS
    },
    {
      type: 'input',
      field: 'jobName',
      name: t('project.node.sea_tunnel_job_name'),
      span: 12,
      props: {
        placeholder: t('project.node.sea_tunnel_job_name_tips')
      }
    },
    {
      type: 'switch',
      field: 'useCustom',
      name: t('project.node.custom_config')
    },
    {
      type: 'editor',
      field: 'rawScript',
      name: t('project.node.script'),
      span: configEditorSpan,
      validate: {
        trigger: ['input', 'trigger'],
        required: model.useCustom,
        validator(validate: any, value: string) {
          if (model.useCustom && !value) {
            return new Error(t('project.node.script_tips'))
          }
        }
      }
    },
    useResources(resourceEditorSpan, true, 1),
    {
      type: 'input',
      field: 'username',
      name: t('project.node.sea_tunnel_username'),
      span: 12,
      props: {
        placeholder: t('project.node.sea_tunnel_username_tips')
      }
    },
    {
      type: 'input',
      field: 'password',
      name: t('project.node.sea_tunnel_password'),
      span: 12,
      props: {
        type: 'password',
        placeholder: t('project.node.sea_tunnel_password_tips')
      }
    },
    {
      type: 'input-number',
      field: 'pollInterval',
      name: t('project.node.sea_tunnel_poll_interval'),
      span: 12,
      props: {
        min: 1,
        placeholder: t('project.node.sea_tunnel_poll_interval_tips')
      }
    },
    ...useCustomParams({ model, field: 'localParams', isSimple: true })
  ]
}

export const API_VERSION_OPTIONS = [
  {
    label: 'V2',
    value: 'V2'
  },
  {
    label: 'V1',
    value: 'V1'
  }
]
