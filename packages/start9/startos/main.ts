import { storeJson } from './fileModels/store.json'
import { i18n } from './i18n'
import { mapleProxyHost, mapleProxyInterfaceId, mapleProxyPackageId } from './maple'
import { sdk } from './sdk'
import { mounts, timezone, uiAddresses, uiPort } from './utils'

export const main = sdk.setupMain(async ({ effects }) => {
  console.info(i18n('Starting ERV'))

  // Reading both with const() restarts the server when either changes.
  const chosen = (await storeJson.read((s) => s.publicUrl).const(effects)) ?? ''
  const addresses = (await uiAddresses(effects).const()) ?? []
  const publicUrl = chosen || addresses[0] || `http://localhost:${uiPort}`
  // The server answers at every address StartOS gives the web UI (LAN, StartTunnel, Tor, …);
  // the chosen one is only what links (invitations, password resets) are built from.
  const also = addresses.filter((a) => a !== publicUrl)
  console.info(`Link address: ${publicUrl}; also answering at: ${also.join(', ') || 'none'}`)

  // The server refuses private addresses unless they are listed.
  const maple = await sdk.serviceInterface
    .get(effects, { id: mapleProxyInterfaceId, packageId: mapleProxyPackageId }, (i) => !!i)
    .const()

  const subcontainer = await sdk.SubContainer.of(
    effects,
    { imageId: 'main' },
    mounts(),
    'erv-sub',
  )

  return sdk.Daemons.of(effects).addDaemon('primary', {
    subcontainer,
    exec: {
      command: ['/usr/local/bin/erv-run', 'serve'],
      env: {
        ERV_PUBLIC_URL: publicUrl,
        ERV_ALSO_URLS: also.join(','),
        ERV_TIMEZONE: timezone,
        ...(maple ? { ERV_OUTBOUND_ALLOW: mapleProxyHost } : {}),
      },
    },
    ready: {
      display: i18n('Web UI'),
      fn: async () => {
        try {
          const res = await fetch(`http://localhost:${uiPort}/api/v1/health`)
          return res.ok
            ? { result: 'success', message: i18n('The ERV web UI is ready') }
            : { result: 'failure', message: i18n('The ERV web UI is not ready') }
        } catch {
          return { result: 'starting', message: i18n('Starting ERV') }
        }
      },
    },
    requires: [],
  })
})
