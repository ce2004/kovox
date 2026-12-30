# Kovox

Kovox is a fast screen reader for Android with its own touch handling and speech. Its gestures work the way VoiceOver's do on an iPhone, including the rotor. It needs Android 7 or later.

## Install

1. On the phone, download [Kovox.apk](https://github.com/ce2004/kovox/releases/latest/download/Kovox.apk) and open it. That link always gives the newest version. Android will ask you to allow installs from your browser or file manager.
2. Open Settings, Accessibility, and turn Kovox on. Turn off any other screen reader, since two will talk over each other.
3. If Android says the setting is restricted, open the app info screen for Kovox, choose More options, then Allow restricted settings, and try again.

## Main gestures

- Touch or drag: hear what is under your finger
- Flick right or left: next or previous item
- Double tap: activate
- Double tap and hold: long press
- Turn two fingers: change the rotor setting
- Flick up or down: move by the rotor setting, or change its value. While typing, with the rotor on Characters or Words, this moves the cursor back or forward and says what is just before it
- Double tap a text field you are typing in: jump the cursor to the start, and again to the end
- Two-finger tap: pause or resume speech
- Two-finger double tap: answer or end a call, play or pause
- Two-finger triple tap: item chooser. Type part of a name to jump to anything on the screen
- Two-finger double tap and hold: name a button that has no label
- Two-finger double tap with one finger at each side of the screen: braille screen input
- Two-finger swipe up: read from the top
- Two-finger swipe down: read from here
- Two-finger scrub: back
- Three-finger swipe: scroll
- Three-finger double tap: speech on or off
- Three-finger triple tap: screen curtain, which blacks out the screen while Kovox keeps working
- Three-finger quadruple tap: copy the last thing Kovox said
- Four-finger tap: first or last item
- Slide up from the bottom edge: Home at the second tone, app switcher at the third
- Slide down from the top edge: notifications at the second tone, quick settings at the third

## Settings

Turn the rotor to Settings, its last choice, and stay there for a second. From the first choice that is one turn left. A menu opens with a Back button, what's new, updates, and every setting with a short description. Flick up or down on a setting to change it, or double tap a switch. Back stays at the top of the screen and closes the menu. The timing of taps and holds is under Advanced settings.

The rotor starts with Characters, Words, Braille Screen Input (in a text field or on the home screen), Headings, Links, Speaking Rate, Pitch, TTS Engine, TTS Voice, Audio Ducking and Speech History. In a text field it also has Select Characters, Select Words and Edit. Under Rotor, Configure rotor chooses what is on the rotor and in what order. When an item has actions, the rotor goes to Actions by itself, and back to your choice when you move on. Turn to Actions Automatically switches that off. The same heading has the rotor's sounds, vibration, how far to turn, and what it says.

Practice gestures, near the top of the menu, says what each gesture does without doing it. Scrub with two fingers twice in a row to finish.

## Editing text

In a text field, turn the rotor to Select Characters or Select Words and flick down to select forward, or up to select back. Then turn to Edit, flick to Copy, Cut, Paste, Select all or Select word, and double tap.

## Speech

- Speech History on the rotor goes back through the last things Kovox said, 50 unless you change Speech History Size in the settings menu. Double tap copies the one you hear. The list is also under Speech in the settings menu. It stays in memory only, and leaves out typing, keyboard keys and what you touch on the lock screen.
- Pronunciations, under Speech in the settings menu, changes how a word is said.
- Switch Languages reads text in another language with a voice for that language, if your speech engine has one downloaded. Languages are recognised on the phone.

## Languages

Kovox speaks English, Brazilian Portuguese, Spanish, French, German and Italian, and follows your phone's language. Kovox Language in the settings menu, under Speech, changes that. To add or fix a translation, see the files named by language, such as `pt.txt`, in `res/raw`: each line is the English, a tab, then the translation.

## Unlocking with your fingerprint

If the reader is under the screen, slide a finger around the lower middle of the lock screen until Kovox says "Fingerprint reader". Lift, then touch there. Before Android 13, touch it within 4 seconds. If your reader is on the side or back, you can turn off Fingerprint Reader Under the Screen in the settings menu.

## Making it yours

The settings menu also has:

- What Kovox says: item types, hints, punctuation, capital letters, phonetic letters, numbers, emoji, position in lists and actions
- Typing: what is spoken as you type and delete, and when password characters are spoken. At first that is only with headphones
- Notifications and alerts: when notifications are read, how much of them, and apps that are never read
- Gestures: Change gestures sets what each tap and swipe with two, three or four fingers does. One-finger gestures and the rotor always stay the same
- Sound and vibration: which sounds play, how loud they are, and how strong vibration is
- More: save your settings, labels and pronunciations to a file, and load them on another phone

## Volume

Kovox has its own volume, separate from media, on Android 8 or later. The volume buttons change media. Hold one finger on the screen to change Kovox's volume instead, or two fingers for the ringer. All three can be changed under Audio in the settings menu, where you can also combine media and accessibility volume so they move together.

## Braille screen input

Move to a text field and turn the rotor to Braille Screen Input. It opens after half a second. You can also double tap with two fingers, one at each side of the screen. Press dots 4, 5 and 6 together, then dots 1, 2 and 3. Kovox says "Dot positions calibrated" and you can type. Hold the phone sideways with the screen facing away, or lay it flat on a table. Pinch or turn the rotor to close.

- Swipe right or left: space or delete
- Swipe up or down: move the cursor back or forward
- Two-finger swipe right or left: new line or delete word
- Two-finger swipe up: send
- Two-finger swipe down: read everything typed
- Three-finger swipe right or left: contracted braille on or off
- Three-finger swipe up: calibrate again

On the home screen, with any launcher, the same thing opens apps. Type part of an app's name, swipe up or down through the matches, and swipe right with two fingers to open the one you hear.

Anywhere else, double tap with a finger at each side to find something on the screen the same way. Swiping right with two fingers moves to it.

To recalibrate while typing, press dots 4, 5 and 6 and then 1, 2 and 3 again. Kovox uses the motion sensor to tell whether the screen is facing away or the phone is flat, and says so if you pick it up or put it down. Each way keeps its own dot positions until you close it.

Every swipe can be changed under Braille screen input in the settings menu. It types Unified English Braille, uncontracted at first. Password fields need Android 13 or later.

## Updates

Kovox checks this page for a new release every minute while the phone is awake, and sends a notification when there is one. You can change how often it checks, or turn the notification off, in the settings menu. Open the settings menu, then:

- Double tap Check for updates, and double tap it again to install what it finds
- Open What's new to hear the changes

Nothing installs until you ask, unless you turn on Automatic Updates in the settings menu. It is off by default and needs Android 12 or later. Speech stops for a moment while Android swaps the app, then Kovox says its new version number. Your settings are kept.

## Feedback

Send feedback is at the top of the settings menu. Choose Send feedback, Report a bug or Other, and write your message. It goes privately to the maker of Kovox. It includes your email address only if you type one, and your Kovox version, Android version and phone model only if that switch is on. Messages are deleted after 90 days. The program that receives them is server/feedback.py.

## Build

You need Windows, a Microsoft JDK, and the Android SDK build tools and platform. By default build.ps1 looks for the SDK in the android-sdk folder of your user folder, and for the JDK in Program Files\Microsoft or the jdk folder of your user folder.

Run build.ps1. It makes Kovox.apk. If there is no signing key it creates one in the signing folder. A copy signed with your own key can't update from the releases here.

## Release a new version

1. Change the number in the VERSION file.
2. Add what's new under that number at the top of res/raw/changes.txt. Kovox reads these lines aloud, so write them as plain sentences.
3. Commit the changes and run release.ps1.
