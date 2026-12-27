import { rm, stat } from 'node:fs/promises'

/**
 * What 0.1 kept beside where the new server's folder is now: the sealed nsec with the relay addresses
 * and AI settings, and the key of its cookies.
 */
const OLD = ['state.json', 'cookie.key']

/** Removes them, and nothing else. `path` gives a file's place on the volume; answers how many went. */
export async function removeOldFiles(path: (name: string) => string, saved: boolean): Promise<number> {
  if (!saved) throw new Error('Nothing was removed. Save your key somewhere else first, then turn the switch on.')
  let removed = 0
  for (const name of OLD) {
    const there = await stat(path(name)).then(
      () => true,
      () => false,
    )
    if (!there) continue
    await rm(path(name))
    removed++
  }
  return removed
}
