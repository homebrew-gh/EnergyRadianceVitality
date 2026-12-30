import { VersionInfo } from '@start9labs/start-sdk'

/** `build.sh` raises the number after the colon when a package of this version was already built. */
export const v_1_0_0_0 = VersionInfo.of({
  version: '1.0.0:5',
  releaseNotes: {
    en_US:
      "Updated first time onboarding.",
  },
  migrations: {
    // 0.1 kept its records on relays, and its sealed key and settings in files beside where the new
    // server makes its folder. Neither version reads the other's files, so there is nothing to change
    // on the way up, or on the way back. The Remove Old Key action ends the way back.
    up: async () => {},
    down: async () => {},
  },
})
