# ERV

Your workouts, plans, routines, equipment, goals and body records, on your own StartOS server.

The Android app doesn't connect here yet: it works with your relays as before, and keeps everything itself. What it records comes over
later, and what you change here doesn't reach it yet.

## New here

1. Before starting the service, run **Create First Account**. It shows your password once, so save it. With your **npub** you can also sign
   in with your Nostr key.
2. Start the service, open the **Web UI** and sign in.

## Coming from ERV 0.1

1. **Before updating**, use **Export everything** in the web app's Settings and in the phone's. Keep both zips, and make a StartOS backup.
2. Update, and run **Create First Account** with the **npub** your ERV app uses. An import checks it.
3. Start the service, sign in, and import both zips (below).
4. When everything is there and your Nostr key is safe in a signer app, run **Remove Old Key**.

If a browser warns about the address, that device doesn't trust this server's certificate yet. The steps are in
[Start9's guide](https://docs.start9.com/start-os/trust-ca.html).

## Import

Open **Settings**, then **Import**, and choose the zip from the phone's **Export everything** and the one from the old web app. **Check the exports** shows what would come in and changes nothing. You can import newer exports later: nothing is doubled, and anything you
changed here is kept.

Both zips hold your health records in plain text. Keep them private.

## Addresses

ERV works at every address StartOS gives its Web UI: `.local` and the LAN IP at home, StartTunnel or a domain away from home, Tor (in Tor
Browser). Use the `https://` ones: browsers won't keep you signed in over plain `http://`. You sign in once at each. **Choose Link
Address** only picks which one goes into invitation and password-reset links.

## AI coach

In **Settings** choose Maple, your own agent, or off. For Maple, install Maple Proxy on this server first.

## Locked out

Stop the service and run **Reset an Account**. It signs that account out everywhere and gives a one-time link to set a new password. Start
the service and open the link within 24 hours.

## Backups

StartOS backups carry everything: the database, recordings, photos and settings. After a restore, every device reloads from the server.
