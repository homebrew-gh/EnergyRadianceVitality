import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
// @ts-ignore: plain JavaScript, used by build.sh
import { next, withNotes, withVersion } from '../scripts/bump.mjs'

const file = readFileSync(new URL('../startos/versions/v1.0.0.0.ts', import.meta.url), 'utf8')
const version = (t: string) => t.match(/version: '([^']+)'/)![1]

test('a version that was already built goes up by one revision', () => {
  assert.equal(next('1.0.0:0', '1.0.0:0'), '1.0.0:1')
  assert.equal(next('1.0.0:0', '1.0.0:9'), '1.0.0:10')
})

test('a version that is already higher stays', () => {
  assert.equal(next('1.1.0:0', '1.0.9:12'), '1.1.0:0')
  assert.equal(next('1.0.10:0', '1.0.9:3'), '1.0.10:0')
})

test('the real version file is changed in place', () => {
  const v = version(file)
  assert.equal(version(withVersion(file, v)), next(v, v))
  const noted = withNotes(file, `It's "quoted" and $& twice`)
  assert.ok(noted.includes(JSON.stringify(`It's "quoted" and $& twice`)))
  assert.equal(version(noted), v)
  assert.ok(withNotes(noted, 'Again.').includes('"Again."'))
  assert.throws(() => withVersion('nothing here', '1.0.0:0'))
})
