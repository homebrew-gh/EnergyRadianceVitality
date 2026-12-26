import { T } from '@start9labs/start-sdk'
import { sdk } from './sdk'
import { dataDir, mounts } from './utils'

/** A consistent copy of the database, made with the server stopped and carried in the backup. */
const snapshot = `${dataDir}/backups/startos-backup.db`

async function run(effects: T.Effects, script: string) {
  await sdk.SubContainer.withTemp(effects, { imageId: 'main' }, mounts(), 'erv-backup', async (sub) => {
    await sub.execFail(['/bin/sh', '-c', script], { env: { ERV_DATA: dataDir } }, 600_000)
  })
}

/**
 * The whole `main` volume is backed up (database, files, secrets, package settings). Before the
 * copy, `erv backup` writes a clean database snapshot. After a restore, `erv restore`
 * puts that snapshot back, which starts a new sync epoch so every phone and browser resyncs
 * instead of trusting change-feed cursors from after the backup (BACKEND §7).
 */
export const { createBackup, restoreInit } = sdk.setupBackups(async () =>
  sdk.Backups.ofVolumes('main')
    .setPreBackup(async (effects) => {
      await run(
        effects,
        `set -e
if [ -f "${dataDir}/erv.db" ]; then
  p=$(/usr/local/bin/erv-run backup)
  mv -f "$p" "${snapshot}"
fi`,
      )
    })
    .setPostRestore(async (effects) => {
      await run(
        effects,
        `set -e
if [ -f "${snapshot}" ]; then
  /usr/local/bin/erv-run restore --from "${snapshot}"
fi`,
      )
    }),
)
