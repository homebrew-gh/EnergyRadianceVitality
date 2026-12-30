import { VersionInfo } from '@start9labs/start-sdk'

/** `build.sh` raises the number after the colon when a package of this version was already built. */
export const v_1_0_0_0 = VersionInfo.of({
  version: '1.0.0:4',
  releaseNotes: {
    en_US:
      'Shared first-time onboarding: fresh installs prompt to run Create First Account, Create First Account shows both username and password as copyable values, web sign-in leads with password with a getting-started checklist and Change password in Settings, and StartOS instructions reflect phone-to-server sync.',
  },
  migrations: {
    // 0.1 kept its records on relays, and its sealed key and settings in files beside where the new
    // server makes its folder. Neither version reads the other's files, so there is nothing to change
    // on the way up, or on the way back. The Remove Old Key action ends the way back.
    up: async () => {},
    down: async () => {},
  },
})
