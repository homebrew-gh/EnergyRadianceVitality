import assert from 'node:assert/strict'
import { createRequire } from 'node:module'
import { test } from 'node:test'

// The packed bundle, as StartOS reads it: `npm run build` first.
const { manifest } = createRequire(import.meta.url)('../javascript/index.js')

test('it updates the relay companion, and the companion can be put back', () => {
  assert.equal(manifest.id, 'erv-web')
  assert.match(manifest.version, /^1\.\d+\.\d+:\d+$/)
  assert.equal(manifest.canMigrateFrom, `<=${manifest.version}`)
  // Down to the last 0.1.2 build.
  assert.equal(manifest.canMigrateTo, `>=0.1.2:37 && <=${manifest.version}`)
})

test('Maple Proxy is the only dependency, and optional', () => {
  assert.deepEqual(Object.keys(manifest.dependencies), ['maple-proxy'])
  assert.equal(manifest.dependencies['maple-proxy'].optional, true)
})
