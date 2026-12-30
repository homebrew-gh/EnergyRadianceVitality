import assert from 'node:assert/strict'
import { test } from 'node:test'
import { FIRST_ACCOUNT_MESSAGE, FIRST_ACCOUNT_TASK_REASON, firstAccountArgs, firstAccountResult } from '../startos/firstAccount.ts'

const npub = 'a'.repeat(64)

test('the first account always gets a password', () => {
  for (const key of [null, npub]) {
    const args = firstAccountArgs({ username: 'sam', household: 'The Lake House', npub: key })
    assert.ok(args.includes('--password-stdin'), `npub: ${key}`)
    assert.equal(args[args.indexOf('--household') + 1], 'the-lake-house')
    assert.equal(args[args.indexOf('--title') + 1], 'The Lake House')
  }
})

test('an npub is linked when there is one', () => {
  const args = firstAccountArgs({ username: 'sam', household: 'Home', npub })
  assert.equal(args[args.indexOf('--npub') + 1], npub)
  assert.ok(!firstAccountArgs({ username: 'sam', household: 'Home', npub: null }).includes('--npub'))
})

test('first account result shows username and masked password as two copyable values', () => {
  assert.equal(FIRST_ACCOUNT_TASK_REASON, 'Create your account before starting ERV.')
  const res = firstAccountResult('sam', 'SecretPass12345678901234')
  assert.equal(res.message, FIRST_ACCOUNT_MESSAGE)
  assert.equal(res.result.type, 'group')
  assert.equal(res.result.value.length, 2)
  const [user, pass] = res.result.value
  assert.equal(user.name, 'Username')
  assert.equal(user.value, 'sam')
  assert.equal(user.masked, false)
  assert.equal(user.copyable, true)
  assert.equal(pass.name, 'Password')
  assert.equal(pass.value, 'SecretPass12345678901234')
  assert.equal(pass.masked, true)
  assert.equal(pass.copyable, true)
})
