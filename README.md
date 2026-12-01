# Test TV – LAN screen mirroring (Android TV receiver + Windows sender)

Same-VLAN only. Nothing leaves your local network; the TV rejects clients outside its own subnet.

## How it works
1. Open **Test TV** on the TV: it shows a 4-digit code and its IP.
2. On the PC run the sender, press **Find TV** (or type the IP), enter the code, **Start**.
3. The TV shows your Windows desktop. The PC's MAC is remembered, so next time **no code is needed**.
4. Press **Back** on the TV remote to disconnect.

Not Win+K: stock Android cannot register as a Miracast receiver, so Windows' built-in
"Connect" list will not show this TV. Use the sender app instead.

## Build the TV app
1. Install Android Studio, then File > Open > select this `testtv` folder. Let Gradle sync.
2. Build > Build APK(s). Output: `app/build/outputs/apk/debug/app-debug.apk`.
3. Install on the TV (enable Developer options > USB/Network debugging on the TV):
   ```
   adb connect <TV_IP>:5555
   adb install app-debug.apk
   ```
   or copy the APK with a USB drive and open it with a file manager.

## Run the sender (Windows)
1. Install Python 3.9+ and ffmpeg (`winget install Gyan.FFmpeg`), or put ffmpeg.exe next to the script.
2. `python sender\testtv_sender.py`
3. Optional: `pip install pyinstaller` then `pyinstaller --onefile --noconsole sender\testtv_sender.py` for a single .exe.

## Trusted PCs (no code)
- Automatic: after one successful pairing with the code, the PC's MAC is saved on the TV.
- Manual: add the PC's MAC to `TRUSTED_MACS` in `Config.kt` (the PC's MAC, not the TV's).
- Your TV MAC `7C:82:74:8D:5F:5F` is used by the sender to check that the static IP really belongs
  to the TV before sending anything (disable with the checkbox if the TV is behind a router).

## Network
- TCP 50505 (stream) and UDP 50506 (discovery broadcast) between PC and TV. Wi-Fi client isolation
  or a firewall between the two will block it. With a static IP you can skip discovery.

## Security notes
- The MAC a PC sends is self-reported, so anyone on the VLAN who knows a trusted MAC can spoof it.
  If that matters, change trust to a shared secret (HMAC) instead of MAC.
- Wrong codes: 3 failures lock that IP for 60 s; 5 total failures rotate the code.
- Video is not encrypted (plain TCP on the LAN).

## Limits
No audio, no remote control back to the PC, one PC at a time, 1080p max (720p/30 recommended on 2 GB RAM).
