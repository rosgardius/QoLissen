## New
- Series, authors, genres, narrators and playlists can open on a screen of their own instead of expanding in the list: with the total and remaining listening time and, for a series, downloading it as a whole. Turn it on in Settings → Appearance
- The main screen shows under the library title how many books, series, authors, genres, narrators or playlists the list holds, depending on the grouping
- Speed change by WSOLA: QoLissen can change the playback speed with the WSOLA algorithm instead of Sonic. Use it if you hear distortion in the music of books and podcasts. Turn it on in Settings → Playback
- The Downloads screen with the tabs Queue and Downloaded. The first shows how the download goes and pauses or cancels the whole queue or one book; the second shows the size of each book and how many of its chapters are downloaded, with Download the rest, Delete and Delete all (the delete buttons are labelled for screen readers); a swipe turns the tabs too. It opens from the settings, from the notification and from the download bar above the mini player on the main screen and the group screens
- The download notification has Pause, Continue and Cancel; a pause stays after the app is closed, and a new download ends it
- A long press on a book in the lists and on a card of "Continue listening" opens its actions: download the book, download the rest, download its series, cancel or delete its download, as its state allows; a long press on a series downloads it. A screen reader also has each of them among the actions of the row
- Audio ahead when streaming: QoLissen can keep up to an hour of the book ahead on the device, so that a short loss of the network does not stop listening: it is kept in the cache and is not fetched again after a restart of the app. It starts after the first minute of listening. Set it in “Settings → Playback”
## Changed
- The update download shows its progress in steps of 1 % every half second instead of 5 %
- Downloads wait in one queue and go one book at a time; a queue left when the app was closed continues the next time it is opened
- Downloads survive a lost network or server: they wait, say why in the notification and continue from where they stopped instead of starting the book over. If there is no connection for 6 hours, the download stops and a notification tells when the server answers again
- Downloaded chapters can be played offline right away, without waiting for the whole book, also in a book already open in the "Downloaded only" mode; a book that failed or was stopped keeps the chapters it got
- The download notification shows which book of the queue is downloading, how much of the queue is done in megabytes and the speed; a download that would not fit into the storage stops before it starts. The notification is shown on the lock screen
- The update download notification is shown on the lock screen
- A book downloads several files at once, as many as make it faster (up to 4); the chapters of the playing book go first
- A cancelled download deletes the parts of files it did not finish; chapters already downloaded stay
- Download progress counts each book whole, with what is already on the device: after a pause it goes on from where it stopped instead of starting from zero
- Parts of a book whose download failed before a single chapter was ready are deleted when downloads end, so they no longer take space unseen
- When the network drops while listening, the player waits for it for up to 10 minutes and plays on by itself instead of stopping with an error
