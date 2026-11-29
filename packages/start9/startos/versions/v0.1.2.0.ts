import { IMPOSSIBLE, VersionInfo } from '@start9labs/start-sdk'

export const v_0_1_2_0 = VersionInfo.of({
  version: '0.1.2:35',
  releaseNotes: {
    en_US:
      'Fixed workout library bug',
  },
  migrations: {
    up: async () => {},
    down: IMPOSSIBLE,
  },
})
