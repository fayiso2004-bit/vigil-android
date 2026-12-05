VIGIL APP (Android) - version 0.3.6

BUILD (one button, no Android Studio)
 1. Make a free GitHub account, create a new repository, and upload everything in this folder
    (keep the hidden .github folder and app/vigil-debug.keystore). If the repository is private, the phone must be signed in to GitHub to download the APK.
 2. In the repository: Actions tab -> "Build APK" -> Run workflow. Wait about 5 minutes for the green tick.
    That one button builds, signs and publishes the APK. (Uploading a change also starts it by itself.)
 3. On your ANDROID PHONE open the repository -> Releases -> "Vigil app (latest)" -> tap vigil.apk -> Install
    (allow "install unknown apps" if asked). Needs Android 8 or newer.
    New builds install over the old one and keep the pairing, because every build uses the same signing key.
 If the run turns red, open it, copy the error text and send it to me.

HOW PEOPLE GET THE APP
 Android: the vigil.apk link above (or send that file by WhatsApp). The app is not on Google Play.
 iPhone: send the link page (https://fayiso2004-bit.github.io/vigil-android/ after you turn on GitHub Pages: Settings -> Pages -> main -> /docs).
    It has one button per phone. iPhone: Install on iPhone (Share -> Add to Home Screen). The scanner works with no terminal (capture mode).
    With a terminal, tap the menu (top left) in the scanner and type its address, or open https://<terminal address>:8443 in Safari on the same Wi-Fi.

FIRST USE
 1. Install the Pi side first (vigil-pi-stage-c) and get its 6-digit pairing code.
 2. Open Vigil. Pair screen: type the terminal address (https://192.168.x.x - port 8443 is added for you) and the code.
 3. Scan screen: hold a barcode or the printed code lines in the frame. Green = allowed, red = rejected,
    amber = no answer from the terminal (nothing was allowed).
 4. Menu (top left) -> choose a PIN the first time -> Admin: terminal status, recent scans, allowed list, phones,
    hardware test, settings, about.
 No terminal yet? "Use capture mode" on the Pair screen shows exactly what the camera reads.

FACE CHECK (when the terminal has face match on): scan the back, a short beep, then turn the card over and show the photo side while the
 person looks at the terminal camera. The app then gives ONE verdict. On a mismatch staff choose ALLOW ANYWAY or DO NOT ALLOW. The terminal
 shows green and buzzes only after that answer. The app and terminal must both be the new version (link version 3).

SET THE TERMINAL'S TIME (admin phones): Menu -> Admin -> Settings -> Terminal time. Type a date and time, or tap "Use this phone's time".
If the phone and terminal clocks differ so much that the app shows "Clocks differ", an admin phone has a button there that sets the
terminal to this phone's time (only do that if this phone shows the right time). Settings also has the duplicate-scan window, the
face match strictness (only when face match is on) and how long the scan log is kept. Needs the new terminal software (run install.sh again).

BACK BUTTON: closes a result or capture screen, then goes back one screen at a time, and exits the app only from the scan screen.
Leaving the app locks the admin area again.

NOT VERIFIED
 This app could not be compiled or run where it was written (no Android build tools there). It was checked by careful
 reading and a separate review, and its signing code was checked against the Pi's in another language. If the GitHub
 build prints an error, send me the error text and I will fix it. Also not done: fonts are the phone's condensed system font
 (not Barlow Condensed), text is in the code not resource files, landscape is locked off, the APK is debug-signed,
 iPhone uses the docs/ web app (no face check, no admin area yet, no vibration or torch on most iPhones; untested on a real iPhone), and the phone-to-terminal link is Wi-Fi only (no Bluetooth link; the Bluetooth gun is on the terminal).
