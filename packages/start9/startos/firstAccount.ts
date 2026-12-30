const slugOf = (title: string) =>
  title
    .trim()
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 48) || 'home'

export const FIRST_ACCOUNT_TASK_REASON = 'Create your account before starting ERV.'

export const FIRST_ACCOUNT_MESSAGE =
  'Save both in your password manager now, in an entry named ERV. The password is shown only once. Then start ERV, open the Web UI and sign in.'

/** `erv bootstrap` for the first account. The password goes in on stdin; the key is an extra. */
export const firstAccountArgs = (a: { username: string; household: string; npub: string | null }): string[] => [
  ...['bootstrap', '--username', a.username, '--household', slugOf(a.household), '--title', a.household.trim()],
  '--password-stdin',
  ...(a.npub ? ['--npub', a.npub] : []),
]

/** Action result showing the username and generated password as two copyable values. */
export const firstAccountResult = (username: string, password: string) => ({
  version: '1' as const,
  title: 'Account created',
  message: FIRST_ACCOUNT_MESSAGE,
  result: {
    type: 'group' as const,
    value: [
      {
        type: 'single' as const,
        name: 'Username',
        description: null,
        value: username,
        masked: false,
        copyable: true,
        qr: false,
      },
      {
        type: 'single' as const,
        name: 'Password',
        description: null,
        value: password,
        masked: true,
        copyable: true,
        qr: false,
      },
    ],
  },
})
