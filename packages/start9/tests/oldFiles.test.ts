import assert from 'node:assert/strict'
import { mkdir, mkdtemp, readdir, rm, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { test } from 'node:test'
import { removeOldFiles } from '../startos/oldFiles.ts'

test("only the old version's files are removed, and only when the key is saved elsewhere", async () => {
  const dir = await mkdtemp(join(tmpdir(), 'erv-old-'))
  const path = (name: string) => join(dir, name)
  try {
    for (const name of ['cookie.key', 'state.json', 'startos.json']) await writeFile(path(name), 'made up')
    await mkdir(path('server'))
    await writeFile(path('server/erv.db'), 'made up')

    await assert.rejects(removeOldFiles(path, false), /Nothing was removed/)
    assert.equal((await readdir(dir)).length, 4)

    assert.equal(await removeOldFiles(path, true), 2)
    assert.deepEqual((await readdir(dir)).sort(), ['server', 'startos.json'])
    assert.deepEqual(await readdir(path('server')), ['erv.db'])
    assert.equal(await removeOldFiles(path, true), 0)
  } finally {
    await rm(dir, { recursive: true })
  }
})
