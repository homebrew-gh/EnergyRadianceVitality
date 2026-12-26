# ERV's own server on Start9

How the new version is installed over the relay companion, filled and, if needed, undone (MILESTONES M7). The relays, Blossom and the
phone aren't changed by any step here, and the phone holds everything throughout.

## 1. Before installing

The old web app is replaced, so everything that needs it comes first.

1. On the phone, reupload the workout library to the relays, so the web export has all of it.
2. In the old web app, publish or finish any workout draft you want on the phone. Drafts are also in the web export.
3. The same day, make both exports: **Export everything** on the phone, and in the old web app's Settings. In the browser you use for
   building workouts, because drafts live there. Keep both zips.
4. Make a StartOS backup.
5. Check that your Nostr key is also in a signer (Amber or a browser extension).

## 2. Build and install

In a terminal, from the repository:

```bash
RELEASE_NOTES="ERV on its own server." ./packages/start9/build.sh
```

1. In StartOS, **Sideload** `packages/start9/erv-web_x86_64.s9pk`. It installs over the current ERV as an update.
2. Stop it if it is running, and run **Create First Account** with the npub the ERV app uses. Save the password it shows.
3. Start it, open the Web UI at its `https://` address, and sign in.
4. Open it at the other addresses you use (LAN IP, StartTunnel or a domain, Tor). Each needs its own sign-in.

## 3. Import

1. **Settings**, **Import**: choose both zips, then **Check the exports**. It changes nothing.
2. Compare the counts with the phone, and read what it lists under each heading.
3. **Import now**. Its report should match the check.
4. Import the same two files once more. Nothing should be added.
5. Make a StartOS backup.

## Until the phone connects (M6)

The phone records and keeps workouts as today. They reach this server when the new Android version connects, or sooner by importing a
fresh phone export the same way: nothing is doubled, and anything changed on the web since is kept and listed. What is made on the web
isn't on the phone until then.

## Going back

- **To the relay companion:** sideload the kept `packages/start9/erv-web_x86_64_0.1.2.37.s9pk` over this version. It finds its own files as it
  left them and ignores the new server's folder. After **Remove Old Key** it has to be set up again with the Nostr key. If StartOS refuses the
  older version, uninstall ERV, sideload it, and restore the StartOS backup from step 1.
- **From a later update of this server:** an older version may not open data a newer one has used. Uninstall, sideload the older
  `.s9pk`, and restore the StartOS backup made before the update. Every device then reloads, and a connected phone sends again whatever
  the backup was missing.

`packages/start9/scripts/test-image.sh` runs that restore on made-up data, onto an empty volume.
