# ERV

Your workouts, cardio, recovery and health logs, on a server you own.

Full setup guide: [scrappletown.com/get-started](https://scrappletown.com/get-started)

## New here

1. Before starting ERV, run **Create First Account** and choose a username. Leave the **npub** empty unless you already use Nostr.
2. Save both the username and password it shows in your password manager, in an entry named **ERV**. **The password is shown only once.**
3. Start ERV, open the **Web UI** at an `https://` address, and sign in with the saved username and password.
4. Make a backup: in StartOS, open **System**, then **Backups**, and choose **Create**.
5. To connect your phone:
   1. Trust this server's certificate on the phone (and set up StartTunnel + WireGuard for use away from home): [scrappletown.com/start9](https://scrappletown.com/start9/)
   2. Install the ERV Android app.
   3. In StartOS, open **ERV** and choose **Interfaces**.
   4. Find the `https://` address marked **Private** under your StartTunnel gateway. If you don't use StartTunnel, find the `.local` one.
   5. Click **QR** next to it and scan the code in the ERV app, then sign in with your saved username and password. (This is a different code from WireGuard's.)

If a browser warns about the address, that device doesn't trust this server's certificate yet. The steps are in [Start9's guide](https://docs.start9.com/start-os/trust-ca.html).

## Coming from ERV 0.1

1. **Before updating**, use **Export everything** in the web app's Settings and in the phone's. Keep both zips, and make a StartOS backup.
2. Update, stop ERV if it is running, and run **Create First Account** with the **npub** your ERV app uses. An import checks it. Save the username and password it shows.
3. Start ERV, sign in over `https://`, and import both zips (below). Make a StartOS backup.
4. Update the Android app, open **Settings → Your Server**, scan ERV's QR code from **Interfaces**, sign in, check the counts, and tap **Connect**. Newer workouts merge without duplicates and private data stops going to relays.
5. When everything is there and your Nostr key is safe in a signer app, run **Remove Old Key**.

## Import

Open **Settings**, then **Import**, and choose the zip from the phone's **Export everything** and the one from the old web app. **Check the exports** shows what would come in and changes nothing. You can import newer exports later: nothing is doubled, and anything you changed here is kept.

Both zips hold your health records in plain text. Keep them private.

## Addresses

ERV works at every address StartOS gives its Web UI: `.local` and the LAN IP at home, StartTunnel or a domain away from home, Tor (in Tor Browser). Use the `https://` ones: browsers won't keep you signed in over plain `http://`. You sign in once at each. **Choose Link Address** only picks which one goes into invitation and password-reset links.

## AI coach

In **Settings** choose Maple, your own agent, or off. For Maple, install Maple Proxy on this server first.

## Locked out

On your server, stop ERV, run **Reset an Account**, start it again and open the link it gives you within 24 hours. Your records stay as they are.

## Backups

StartOS backups carry everything: the database, recordings, photos and settings. After a restore, every device reloads from the server.
