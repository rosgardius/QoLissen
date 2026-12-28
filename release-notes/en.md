## Fixed
- Swiping the paused player away no longer turns the position on the server back to where the book was stopped on the phone, while it was listened to on another device
- Playback after a long pause, from the lock screen, a headset or the widget too, goes on from the position reached on another device. Before, only opening the app did that
- The same with Downloaded only on, and when the server did not answer in time as playback started
- The end of a download no longer turns the position on the phone back to where it was when the download began
- Moving the position slider with a screen reader goes from the current position again. Before, once it had crossed into the next chapter, the slider jumped around and switched chapters
- When the chapter changes while a finger holds the slider, the seek stays in the chapter where it began

## Lissen 1.14.1 -> 1.14.3
- The sleep timer can stop at the end of the next chapter or after several chapters. Moving to another chapter by hand counts them anew, and auto-skip skips the ends of the chapters before the last one
- The settings of the player have the switch Mark as finished. It works offline too, and the mark stays when the book is listened to again, until it is turned off
- The end of a chapter in an MP3 with a variable bitrate is no longer cut off after a seek
- After a change of the server address the app connects to the new one at once
- The app no longer crashes when it is opened from an outdated launch of a widget
- Translations are updated
