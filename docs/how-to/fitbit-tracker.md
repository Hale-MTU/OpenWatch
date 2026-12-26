# Connect a Fitbit tracker

> **Audience:** Anyone with a Fitbit tracker who wants to use it with OpenWatch. The tracker's key takes a Linux computer and a terminal.
> **Related:** [Supported devices](../features/devices.md#fitbit-trackers), [Permissions](../app/permissions.md), [fitbit-md-extractor](https://codeberg.org/mmarca-tech/fitbit-md-extractor).

OpenWatch talks to a Fitbit tracker with the tracker's own key, its **MD key**. The tracker gets that key when it is set up with the Fitbit app (now Google Health). There are two paths:

| Your tracker | Path | What you do |
|---|---|---|
| Is new, or works with the Fitbit app | [Path 1](#path-1-set-it-up-once-and-use-its-key) | Set it up once with the Fitbit app, get its key on a computer, enter the key in OpenWatch |
| Was factory reset, and you already have its key | [Path 2](#path-2-after-a-factory-reset) | Enter the same key in OpenWatch, save a file, have a computer answer it, load the answer |

**Do not reset a tracker that works.** Path 1 needs no reset, and a reset is the only reason for path 2.

This is experimental, and tried on one Fitbit Charge 6.

## What you need

- The tracker, charged and close to the phone.
- The Google account the tracker is set up on. Keep the tracker on that account: path 2 needs it there.
- A Linux computer with [fitbit-md-extractor](https://codeberg.org/mmarca-tech/fitbit-md-extractor). It runs the Fitbit app in an emulator, where you sign in yourself, and its first script installs what it needs. Your phone is not rooted or changed.

## Path 1: set it up once and use its key

You do this once per tracker.

1. **Set the tracker up with the Fitbit app** on your phone and let it sync. If it already works there, go on.
2. **Get its key.** Connect the phone to the computer with USB debugging on, which is only needed to copy the Fitbit app from it. Then, on the computer:

   ```bash
   git clone https://codeberg.org/mmarca-tech/fitbit-md-extractor
   cd fitbit-md-extractor
   ./run.sh
   ```

   When the emulator's window opens, sign in with the same Google account, wait for the Home screen, and press Enter in the terminal. The key is printed and saved in `out/md_keys.txt`. It looks like this, with 32 characters after the colon:

   ```
   MD-1234ABCD-00000000:0123456789ABCDEF0123456789ABCDEF
   ```

   You can turn USB debugging off again.
3. **Keep the Fitbit app away from the tracker.** Uninstall it from the phone, or take away its **Nearby devices** permission. A tracker may answer only one app. Leave the tracker on your account in the Fitbit app: path 2 needs it there.
4. **Pair the tracker in OpenWatch.** On Home, tap **Pair a watch**, pick the tracker and paste the key. If the file has several `MD-` lines, paste them all: the tracker says which is its own. When Android asks to pair, accept.
5. **Check it.** Open the tracker's screen in OpenWatch. Its heart rate and today's steps appear within seconds.

Keep `out/md_keys.txt` somewhere safe, and keep the emulator. After a factory reset you need both.

## Path 2: after a factory reset

A reset does not change the tracker's key, but it brings the setup screen back. The tracker then pairs with OpenWatch and shares nothing until Google's servers have answered a request it makes. OpenWatch has no internet access, so you carry the request to your computer and the answer back, as two files. This needs neither the Fitbit app on the phone nor USB debugging.

You need the key from path 1, and the emulator from path 1, still signed in.

1. **Forget the old pairing.** In Android's Bluetooth settings, forget the tracker if it is listed.
2. **Pair it in OpenWatch again,** with the same key, as in step 4 of path 1. The tracker keeps showing its setup screen. That is expected. If OpenWatch now lists the tracker twice, remove the old one.
3. **Get the computer ready,** so the answer does not have to wait. In the `fitbit-md-extractor` folder, run this; it starts the emulator and sends nothing:

   ```bash
   ./60_answer_setup.sh --check
   ```

4. **Save the request.** In OpenWatch, open the tracker's screen. Under **Finish its setup**, tap **Use a computer instead**, then **Save the tracker's request**. You get `fitbit-setup-request.bin`.
5. **Have it answered.** Copy the file to the computer and run the script with it:

   ```bash
   ./60_answer_setup.sh ~/Downloads/fitbit-setup-request.bin
   ```

   The answer is `out/fitbit-setup-answer.bin`.
6. **Load the answer.** Copy that file to the phone, and in OpenWatch, in the same place, tap **Load the answer** and pick it. Keep the tracker close; writing it takes about 15 seconds. OpenWatch then says **The tracker is set up**, and the setup screen is gone.
7. **Delete both files** from the phone and from the computer.

Do steps 4 to 6 in one go, within a few minutes. The tracker's clock is set to when the answer was made, so a late answer leaves it slow. One loaded three minutes after its request was taken; how long one stays good is not known.

**An answer works once.** After another reset, save a new request. An answer from an earlier reset is refused.

### Other ways after a reset

- **With the Fitbit app:** set the tracker up with it again, as in path 1. The key stays the same, so you do not need to get it again. If the tracker does not connect in OpenWatch afterwards, add it again with the same key.
- **With USB debugging, in one command:** do steps 1 and 2, open the tracker's screen in OpenWatch once, connect the phone to the computer with USB debugging on, and run `./60_answer_setup.sh` with no file. It carries both files itself, in under a minute, with nothing to tap on the phone.

## If something goes wrong

| What you see | What to do |
|---|---|
| Could not reach the tracker | Keep it close. Make sure the Fitbit app is not connected to it, on this phone or another. After a reset, forget it in Android's Bluetooth settings first |
| The tracker uses another key than the one you entered | Paste every `MD-` line of `out/md_keys.txt` |
| The tracker has no key yet | It was never set up with the Fitbit app. Start with path 1 |
| The key works, but the tracker did not pair with Android | Try again, and accept Android's pairing request when it appears |
| The tracker connects, but does not share what it measures | It is still in its setup: path 2 |
| The tracker did not take the answer | The answer was for an earlier request, or the tracker was too far away. Save a new request and have that one answered |
| Script: `no devices in core_device` | The tracker is not on the account in the emulator, or has not synced to it yet |
| Script: `not exactly one tracker on this account` | Name the one you reset: `TRACKER_NAME="Charge 6" ./60_answer_setup.sh …` |
| Script: `the stock app did not get an answer` | Check in the emulator that the app is still signed in and online, then try again |

If the pairing fails, **Show what happened** has its steps, with no key or address in them. You can add that to an issue.

## What leaves your phone and computer

- **The key** stays with you. Treat it like a password: with it, someone near the tracker can connect to it. OpenWatch keeps it encrypted.
- **The request** of path 2 goes to Google's servers, on your account, as the Fitbit app would send it. It can hold what the tracker recorded.
- **OpenWatch** sends nothing over the internet.

## What has been tried

All on one Charge 6, on 2026-12-26:

- Path 1, with a tracker set up with the Fitbit app: tried.
- Path 2 with files, and with USB debugging: tried once each.
- Not tried: setting a reset tracker up with the Fitbit app again while it is already in OpenWatch, and any other model.
