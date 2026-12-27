import { setupManifest } from '@start9labs/start-sdk'
import { installAlert, long, short, updateAlert } from './i18n'

export const manifest = setupManifest({
  // The relay companion's id, so this installs over it as an update.
  id: 'erv-web',
  title: 'ERV',
  license: 'MIT',
  packageRepo: 'https://github.com/homebrew-gh/EnergyRadianceVitality',
  upstreamRepo: 'https://github.com/homebrew-gh/EnergyRadianceVitality',
  marketingUrl: 'https://github.com/homebrew-gh/EnergyRadianceVitality',
  donationUrl: null,
  description: { short, long },
  volumes: ['main'],
  images: {
    main: {
      source: {
        dockerBuild: {
          dockerfile: 'packages/start9/image/Dockerfile',
          workdir: '../..',
        },
      },
      arch: ['x86_64', 'aarch64'],
    },
  },
  alerts: {
    install: installAlert,
    update: updateAlert,
    uninstall: null,
    restore: null,
    start: null,
    stop: null,
  },
  dependencies: {
    'maple-proxy': {
      description:
        'Optional. When installed, the AI coach can use it. What you send leaves this server for the Maple enclave and is billed to your Maple account.',
      optional: true,
      s9pk: null,
      metadata: {
        title: 'Maple Proxy',
        icon: '../assets/maple-proxy.svg',
      },
    },
  },
})
