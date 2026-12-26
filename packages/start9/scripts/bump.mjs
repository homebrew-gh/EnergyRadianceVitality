// `bump.mjs <file> <version already built>` raises the package version past it.
// `bump.mjs --notes <file> <text>` sets the release notes.
import { readFileSync, writeFileSync } from 'node:fs'

const parts = (v) => v.split(/[.:]/).map(Number)
const above = (a, b) => {
  const [x, y] = [parts(a), parts(b)]
  const i = x.findIndex((n, k) => n !== y[k])
  return i >= 0 && x[i] > y[i]
}

/** `have` if it is already past `built`, else the next revision of `built`. */
export function next(have, built) {
  if (![have, built].every((v) => /^\d+\.\d+\.\d+:\d+$/.test(v))) throw new Error(`not a version: ${have} or ${built}`)
  return above(have, built) ? have : built.replace(/\d+$/, (n) => String(Number(n) + 1))
}

/** Replace exactly one match, or stop. */
function put(text, pattern, value) {
  if (!pattern.test(text)) throw new Error(`the version file has no ${pattern}`)
  return text.replace(pattern, (_, before) => before + value)
}
export const withVersion = (text, built) => put(text, /(version: )'[^']+'/, `'${next(text.match(/version: '([^']+)'/)?.[1] ?? '', built)}'`)
export const withNotes = (text, notes) => put(text, /(en_US:\s*)(?:'(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*")/, JSON.stringify(notes))

if (process.argv[1] === import.meta.filename) {
  const args = process.argv.slice(2)
  const notes = args[0] === '--notes'
  const [file, value] = notes ? args.slice(1) : args
  writeFileSync(file, (notes ? withNotes : withVersion)(readFileSync(file, 'utf8'), value))
}
