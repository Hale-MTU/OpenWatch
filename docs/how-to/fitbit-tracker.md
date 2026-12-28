# Connect a Fitbit tracker

> **Audience:** Anyone with a Fitbit tracker who wants to use it with OpenWatch. The tracker's key takes a computer with Windows, macOS or Linux.
> **Related:** [Supported devices](../features/devices.md#fitbit-trackers), [Permissions](../app/permissions.md), [fitbit-md-extractor](https://github.com/Hale-MTU/fitbit-md-key-extractor).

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
- A computer with the desktop app of [fitbit-md-extractor](https://github.com/Hale-MTU/fitbit-md-key-extractor/releases), for Windows, macOS and Linux. It runs the Fitbit app in an emulator inside its window, where you sign in yourself, and it installs what it needs, about 8 GB in all. Your phone is not rooted or changed.

The desktop app has no certificate, so the first start brings a warning; its release page says what to do. On Linux you can use the [scripts](#with-the-scripts-instead) in a terminal instead.

## Path 1: set it up once and use its key

You do this once per tracker.

1. **Set the tracker up with the Fitbit app** on your phone and let it sync. If it already works there, go on.
2. **Get its key.** On the computer, open the desktop app and pick **Get my tracker's key**. It goes through the steps with you: it installs the tools, starts the emulated phone, and copies the Fitbit app from your phone. For that, connect the phone with USB debugging on, which you can turn off again afterwards. Sign in on the emulated phone with the same Google account. Once your tracker shows up there, you get its key. It looks like this, with 32 characters after the colon:

   ```
   MD-1234ABCD-00000000:0123456789ABCDEF0123456789ABCDEF
   ```

   Save it to a file.
3. **Keep the Fitbit app away from the tracker.** Uninstall it from the phone, or take away its **Nearby devices** permission. A tracker may answer only one app. Leave the tracker on your account in the Fitbit app: path 2 needs it there.
4. **Pair the tracker in OpenWatch.** On Home, tap **Pair a watch**, pick the tracker and paste the key. If you got several `MD-` lines, paste them all: the tracker says which is its own. When Android asks to pair, accept.
5. **Check it.** Open the tracker's screen in OpenWatch. Its heart rate and today's steps appear within seconds.

Keep the key somewhere safe, and keep the emulator. After a factory reset you need both.

## Path 2: after a factory reset

A reset does not change the tracker's key, but it brings the setup screen back. The tracker then pairs with OpenWatch and shares nothing until Google's servers have answered a request it makes. OpenWatch has no internet access, so you carry the request to your computer and the answer back, as two files. This needs neither the Fitbit app on the phone nor USB debugging.

You need the key from path 1, and the emulator from path 1, still signed in.

1. **Forget the old pairing.** In Android's Bluetooth settings, forget the tracker if it is listed.
2. **Pair it in OpenWatch again,** with the same key, as in step 4 of path 1. The tracker keeps showing its setup screen. That is expected. If OpenWatch now lists the tracker twice, remove the old one.
3. **Get the computer ready,** so the answer does not have to wait. Open the desktop app, pick **Finish the setup after a reset**, and go on until it asks for the request.
4. **Save the request.** In OpenWatch, open the tracker's screen. Under **Finish its setup**, tap **Use a computer instead**, then **Save the tracker's request**. You get `fitbit-setup-request.bin`.
5. **Have it answered.** Copy the file to the computer, tap **Choose the request** in the desktop app, and save the answer.
6. **Load the answer.** Copy the answer to the phone, and in OpenWatch, in the same place, tap **Load the answer** and pick it. Keep the tracker close; writing it takes about 15 seconds. OpenWatch then says **The tracker is set up**, and the setup screen is gone.
7. **Delete both files** from the phone and from the computer.

Do steps 4 to 6 in one go, within a few minutes. The tracker's clock is set to when the answer was made, so a late answer leaves it slow. One loaded three minutes after its request was taken; how long one stays good is not known.

**An answer works once.** After another reset, save a new request. An answer from an earlier reset is refused.

### Other ways after a reset

- **With the Fitbit app:** set the tracker up with it again, as in path 1. The key stays the same, so you do not need to get it again. If the tracker does not connect in OpenWatch afterwards, add it again with the same key.
- **With USB debugging, and no files:** do steps 1 and 2, open the tracker's screen in OpenWatch once, connect the phone to the computer with USB debugging on, and in the desktop app tap **Finish the setup**. It carries both files itself, with nothing to tap on the phone.

## With the scripts instead

On Linux, the same steps work in a terminal:

```bash
git clone https://github.com/Hale-MTU/fitbit-md-key-extractor
cd fitbit-md-key-extractor
./run.sh                                                   # path 1: the key, also saved in out/md_keys.txt
./60_answer_setup.sh --check                               # path 2, step 3: starts the emulator, sends nothing
./60_answer_setup.sh ~/Downloads/fitbit-setup-request.bin  # path 2, step 5: the answer is out/fitbit-setup-answer.bin
./60_answer_setup.sh                                       # path 2 with USB debugging, and no files
```

`run.sh` opens the emulator in a window. Sign in there, wait for the Home screen, and press Enter in the terminal.

## What else it can do

Four switches on the tracker's screen in OpenWatch, each off until you turn it on. The first three keep OpenWatch connected to the tracker, which uses more battery on both.

- **Record all day** writes its heart rate, steps, distance and calories as the day goes, the heart rate more often while a workout seems to be on, and an estimated night in the morning.
- **Phone notifications** shows the phone's notifications and calls on the tracker, from the apps you choose under **Apps that notify**. On that page, **Send notifications to the watch** has to be on too, and the phone has to allow OpenWatch to read notifications.
- **Phone GPS for workouts** gives a workout on the tracker the phone's position, and tells the tracker now and then about where it is, so that its own GPS starts sooner. Allow the location all the time if you start workouts with the phone locked. On a Charge 6, choose **Phone** under **GPS** in the tracker's own **Settings**: as it comes, it may use its own GPS instead.
- **Directions from CoMaps** shows each new turn on the tracker while the CoMaps app guides you. It asks for CoMaps' permission.

**Find tracker**, a button on the same screen, has the tracker buzz for up to a minute while it is in range.

More on each is under [Fitbit trackers](../features/devices.md#fitbit-trackers).

## If something goes wrong

| What you see | What to do |
|---|---|
| Could not reach the tracker | Keep it close. Make sure the Fitbit app is not connected to it, on this phone or another. After a reset, forget it in Android's Bluetooth settings first |
| The tracker uses another key than the one you entered | Paste every `MD-` line you got |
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
- **Notifications, directions and the phone's position** go to the tracker over Bluetooth, only with their switches on.
- **OpenWatch** sends nothing over the internet.

## What has been tried

All on one Charge 6, on 2026-12-26:

- Path 1, with a tracker set up with the Fitbit app: tried, with the scripts and with the desktop app on Linux.
- Path 2 with files, and with USB debugging: tried once each, with the scripts.
- Not tried: path 2 with the desktop app, and any of its steps on Windows or macOS.
- Phone notifications, on 2026-12-27: shown, brought up to date and taken down, and a button pressed on the tracker carried out on the phone. Not tried: calls.
- Not tried: phone GPS, whose format was read from the Fitbit app, directions, and Find tracker.
- Not tried: setting a reset tracker up with the Fitbit app again while it is already in OpenWatch, and any other model.
