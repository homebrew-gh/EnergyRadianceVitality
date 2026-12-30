import { createAdmin } from '../actions/accounts'
import { FIRST_ACCOUNT_TASK_REASON } from '../firstAccount'
import { sdk } from '../sdk'
import { setDependencies } from '../dependencies'
import { setInterfaces } from '../interfaces'
import { versionGraph } from '../versions'
import { actions } from '../actions'
import { restoreInit } from '../backups'

const promptFirstAccount = sdk.setupOnInit(async (effects, kind) => {
  if (kind !== 'install') return
  await sdk.action.createOwnTask(effects, createAdmin, 'critical', {
    reason: FIRST_ACCOUNT_TASK_REASON,
  })
})

export const init = sdk.setupInit(
  restoreInit,
  versionGraph,
  setInterfaces,
  setDependencies,
  actions,
  promptFirstAccount,
)

export const uninit = sdk.setupUninit(versionGraph)
