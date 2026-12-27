import { utils } from '@start9labs/start-sdk'
import { storeJson } from '../fileModels/store.json'
import { firstAccountArgs } from '../firstAccount'
import { sdk } from '../sdk'
import { dataDir, mounts, timezone, uiAddresses, uiPort } from '../utils'

const { InputSpec, Value } = sdk

/** Run the server CLI in a throwaway container on the package volume (the server must be stopped). */
async function cli(effects: Parameters<typeof uiAddresses>[0], args: string[], input?: string) {
  const chosen = (await storeJson.read((s) => s.publicUrl).once()) ?? ''
  const addresses = (await uiAddresses(effects).once()) ?? []
  const publicUrl = chosen || addresses[0] || `http://localhost:${uiPort}`
  return sdk.SubContainer.withTemp(effects, { imageId: 'main' }, mounts(), 'erv-cli', async (sub) => {
    const r = await sub.exec(
      ['/usr/local/bin/erv-run', ...args],
      { env: { ERV_DATA: dataDir, ERV_PUBLIC_URL: publicUrl, ERV_TIMEZONE: timezone }, input },
      120_000,
    )
    const out = `${r.stdout}`.trim()
    const err = `${r.stderr}`.trim()
    if (r.exitCode !== 0) throw new Error(err || out || `erv ${args[0]} failed`)
    return out
  })
}

export const createAdmin = sdk.Action.withInput(
  'create-admin',

  async () => ({
    name: 'Create First Account',
    description:
      'Make the first admin account (and its household), so you can sign in without a shell. Works once: after any account exists, invite people from the app instead.',
    warning: null,
    allowedStatuses: 'only-stopped',
    group: 'Access',
    visibility: 'enabled',
  }),

  InputSpec.of({
    username: Value.text({
      name: 'Username',
      description: 'Lowercase letters, digits, "-" or "_".',
      required: true,
      default: null,
      placeholder: 'sam',
      patterns: [{ regex: '^[a-z0-9_-]{1,64}$', description: 'Lowercase letters, digits, "-" or "_"' }],
    }),
    npub: Value.text({
      name: 'Your npub',
      description:
        'Needed to import: enter the public key your ERV app uses, because the import checks it. It also lets you sign in with that Nostr key. You get a password either way.',
      required: false,
      default: null,
      placeholder: 'npub1…',
      patterns: [{ regex: '^(npub1[02-9ac-hj-np-z]{58}|[0-9a-f]{64})$', description: 'An npub1… or 64-character hex key' }],
    }),
    household: Value.text({
      name: 'Household Name',
      description: 'The group you can share workouts, plans and equipment with, e.g. "Home". Your records stay private unless you share them.',
      required: true,
      default: 'Home',
      placeholder: 'Home',
      maxLength: 80,
    }),
  }),

  async () => null,

  async ({ effects, input }) => {
    const password = utils.getDefaultString({ charset: 'a-k,m-z,A-H,J-N,P-Z,2-9', len: 24 })
    await cli(effects, firstAccountArgs(input), `${password}\n`)
    return {
      version: '1',
      title: 'Account created',
      message: `Save this password now: it is shown only once. Start ERV, open the Web UI and sign in as "${input.username}" with it${input.npub ? ', or with your Nostr key' : ''}.`,
      result: { type: 'single', value: password, masked: true, copyable: true, qr: false },
    }
  },
)

export const reclaimAccount = sdk.Action.withInput(
  'reclaim-account',

  async () => ({
    name: 'Reset an Account',
    description:
      'For someone locked out: signs the account out everywhere and makes a one-time link (valid 24 hours) to set a new password.',
    warning: 'Every session and app token of this account stops working.',
    allowedStatuses: 'only-stopped',
    group: 'Access',
    visibility: 'enabled',
  }),

  InputSpec.of({
    username: Value.text({
      name: 'Username',
      description: 'The account to reset.',
      required: true,
      default: null,
      placeholder: 'sam',
    }),
  }),

  async () => null,

  async ({ effects, input }) => {
    const out = await cli(effects, ['reclaim', input.username])
    const link = out.split(/\s+/).find((w) => /^https?:\/\//.test(w)) ?? out
    return {
      version: '1',
      title: 'Reset link',
      message: 'Start ERV, then open this link (once, within 24 hours) to set a new password.',
      result: { type: 'single', value: link, masked: true, copyable: true, qr: true },
    }
  },
)
