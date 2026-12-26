import { T } from '@start9labs/start-sdk'
import { mapleProxyInterfaceId, mapleProxyPackageId } from './maple'
import { sdk } from './sdk'

/** Optional, and only reported once installed, so StartOS doesn't flag it as missing. */
export const setDependencies = sdk.setupDependencies(async ({ effects }) => {
  const deps: T.CurrentDependenciesResult<any> = {}
  const installed = await sdk.serviceInterface
    .get(effects, { id: mapleProxyInterfaceId, packageId: mapleProxyPackageId }, (i) => !!i)
    .const()
  if (installed) deps[mapleProxyPackageId] = { kind: 'exists', versionRange: '*' }
  return deps
})
