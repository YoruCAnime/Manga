# MangaCracker for Windows

The phone app's code running as a Windows program: same sites, library, reader, videos, downloads, cutout and
settings, made to use little memory.

## Install

1. Download **MangaCracker-Windows-…zip** from the [Windows release](https://github.com/YoruCAnime/Manga/releases?q=windows).
2. Unzip it anywhere (for example `Documents\MangaCracker`) and run **MangaCracker.exe**. For a Desktop shortcut:
   right-click it › Send to › Desktop.
3. Once, for AVIF pages, GIFs and recording: install ffmpeg (`winget install Gyan.FFmpeg` in a terminal).

Windows 10 / 11, 64-bit. Sign-ins use Microsoft Edge (already in Windows). If Windows says "Windows protected your
PC" (the app isn't signed): More info › Run anyway. Your data stays in `%LOCALAPPDATA%\MangaCracker`, so a new
version is just unzipped over the old folder.

## Using it

Start it from MangaCracker.exe (or your shortcut). The title bar shows the version (MangaCracker 1.6.2).

- **Left rail**: Home, Library, Browse, Videos, Music, Updates, More (the phone's bottom bar).
- **Going back**: Esc, Alt+←, the mouse's back button, or the ← arrows. **F11** = full screen.
- **Tabs keep the list you came from**: right-click (or Ctrl / middle click) a title in a source's list or in the
  Videos tab and it opens as a tab in the strip at the top, without leaving the list. The list itself becomes the
  first tab (compass icon, the source's name) with its titles lined up right after it: click it to come back to the
  list exactly as you left it (search, filters, how far you scrolled).
- **Tags to leave out**: in a source's Filters (the sliders button beside the search box), the **Include / Exclude**
  switch over the tags says what a click does: Include = the tag must be there, Exclude = titles with it are left out.
  Your picks show in two rows (Include, Exclude); click one to take it off. The suggestions under the search box have
  an **✕ Exclude** button as well. Works on the sources that can leave tags out (hitomi.la, E-Hentai and most others).
- **Home**: the ⟳ button at the top right checks for new chapters and reloads the recommendations and rows. The
  "Popular on …" rows load as you scroll down to them, so opening the app doesn't ask every site at once.
  **Recommended for you** has a row of genre chips: *For you* (the mix), then the genres you read most. Click one for
  that genre from the sources you read; **★ Pin this genre** keeps it first and makes it lead the mix, **+ Add a genre**
  takes one you type. **↻ Refresh** brings other titles each time (further pages, the next genres down your list).
- **More › Settings › Display**: *Interface size* (Small / Normal / Large / Extra large) draws text, covers and buttons
  bigger or smaller; *Brighter small text* lightens the grey of dates, hints and counts; *Look* picks the app's
  colours: **Sakura Night** (violet night with cherry-blossom pink, the default), **Neon Akiba** (black-blue with
  cyan and hot pink), **Amethyst** (purple and peach) or **AniList Navy** (the look the app had before).
- The **GIF editor** opens with the size, speed, frame rate and loop kind you used last.
- **New in 1.5.0**: reading sources Omega Scans, Manga District, 8muses, Multporn (a new *Comics 18+* shelf in Browse)
  and wnacg (Chinese-language galleries); video sources Hentai AHO, Hentai Play and Gogoanime. Oppai Stream works again
  after the site was rebuilt. A site that turns a whole country away says so ("turn your VPN on") instead of an error code.
- **New in 1.6.2**: a jump in a video no longer lands on the end and stops when the site refuses or drops the new
  connection (plain MP4 sites such as Hentaigasm): the app asks again, and picks the video up where you were.
- **New in 1.6.1**: Incognito (More, or the reader's settings), the next chapter is fetched earlier, tag update.
- **New in 1.6.0**: the four looks above (section titles carry a small two-colour mark, picked pills glow in the
  look's two colours, covers are rounder); reading sources **HentaiEra** (Doujinshi 18+), **MangaPill** and
  **Weeb Central** (Manga); video sources **Hentai World** (new releases, most viewed, search, 108 tags) and **Hentai Stream** (about 1,500 series, 517 genres), both
  direct MP4; the GIF editor's arrow keys go round at the ends.
- **New in 1.5.4**: hentai music videos. Videos has a new **Music videos** group with **HMV Mania** (every video of
  the site, its Top 50, genres, makers; MP4 up to 1080p) and **Iwara** (Latest / Popular show the videos tagged HMV; a
  search or another tag covers the whole site: MMD, 3D, fap hero). Both play in the app's own player, so Record, GIF
  and Snapshot work on them like on every other site. Iwara hands out its 360p file; you can sign in with your own
  Iwara account in Settings › Logins & keys (the password goes to Iwara once and is not kept).
- **New in 1.5.1**: reading sources Hentai Webtoon (a small site), HentaiHere and Doujins.com (its free galleries).
- **Browse** is sorted into shelves: Manga, Manhwa 18+, Doujinshi 18+ and Pictures 18+ (the pills at the top show
  one shelf). **Videos** has Anime / Hentai / Music videos / 3D & animations / Live action above its list of sites. Some Live action
  sites ask for an age check in some countries (they then say to turn your VPN on) or a browser check (the app's check
  window); titles and tags that put a minor in a video (school girl, JK and the like) are never shown there.
- **Episodes / chapters in one click**: every video card has an **Episodes** button on its picture, and the whole
  name area under the picture opens the show too (the picture itself plays). On Home's Continue reading cards the
  cover and the list button open the title's page with every chapter; the rest of the card reads on.
- **Saved** (Library, fourth shelf): the ☆ next to an author, artist or circle on a title's page keeps them; "☆ Save"
  in a source's or the Videos tab's search keeps that search (a studio, a tag, some words). One click opens it again.
- **Reader**: pages sit in a centred column (Reader settings › *Page width*, up to the whole window).
  When there's room beside it, the chapter's pages show as small pictures on the right: the page you're on is outlined
  and stays in view, and a click goes straight to that page (Reader settings › *Page previews beside the pages*).
  ↓ ↑ or J K scroll a little, Page Down / Space and Page Up / Shift+Space a screen, Home / End; ← / P previous
  chapter, → / N next chapter. A bar at the bottom is always there: **‹ Previous chapter** · page and % of this
  chapter · **Next chapter ›** (greyed when there's no chapter that way), and the end of every chapter has the same
  two buttons.
  The **mouse wheel** scrolls the pages from anywhere in the window, the bars beside the page column too.
  E-Hentai / ExHentai: each page needs its own page load there, and the site only allows so many, so the page strip
  on the right shows a page's picture once you have reached it (it no longer takes page loads away from reading).
  A gallery's page has an **Uploader** line: the name opens everything they uploaded (☆ saves them).
  A round **back arrow** at the top left is always there: back to the title's chapters without opening the bar.
  **Saving** (one page, a whole chapter, or picked pages) runs in the background, so you can keep reading or leave
  the reader; a message says when it is done. Saved pictures are the best the site has: on the picture boards
  (Danbooru, Gelbooru) the full-size original instead of the reduced copy shown for reading.
  **Right-click** a page (or press and hold): a small menu opens right at the mouse - **Save image** (first), *Save a
  cutout of this character*, Copy image (to the clipboard).
  A character who runs over the end of a page (manhwa strips are cut anywhere) is cut out whole: the page before or
  after is put back on by itself.
  The cutout keeps the whole character (hair, face, legs) and leaves speech bubbles, captions and sound effects out;
  a bubble lying on top of the character stays whole. Edges are cut tight to the line art (no white rim). **Clean up**
  scans the cutout first and shows what it would change (red = white background left on, green = holes inside);
  Apply does it, Undo takes it back. **Draw around**: *Auto (recommended)* tightens the cutout round the character by
  itself (dark background scraps, bits of other panels go), or draw a rough loop around her - everything outside goes
  and the edge still follows her own lines. It needs a one-time 11 MB download the first time after 1.4.20.
- **Videos** play in mpv inside the window, with the controls under the picture: volume on the left (the app's own,
  remembered for every video); previous / −1s / play / +1s / next in the middle; speed, quality (Best = the highest the
  video has, 1080p on these sites, or one of the sizes it really has), Picture (saturation / contrast, remembered), snapshot, Record, GIF, **Loop** (blue while on: the video starts again at its end instead of going to the next episode; stays on until you switch it off), subtitles and full
  screen on the right. The title opens every episode of the show (so does the name on a Continue watching card; its
  picture plays). Keys: Space / K play-pause, ← → 1 s (keeps playing), [ ] one frame back / forward, J / L 10 s, ↑ ↓ volume, M mute, F full
  screen, N / P next / previous episode, R record, G GIF.
- **Anime** (Videos tab): **Anikoto** (1080p, Sub and Dub, subtitles in up to 9 languages),
  **AnimeHeaven** (720p, English subs in the picture, no dub) and **Anitaku** (newer shows, English subs, no dub). Latest lists new episodes; Popular and search list
  whole shows: click one for all its episodes with **Sub** / **Dub** filters. The player line under the title says
  which one plays ("Episode 5 · Dub · Anikoto").
- **Continue on <site>** (Videos tab): the site you have open (e.g. Anikoto) gets a row of just its own unfinished
  shows on top; "Continue watching on other sites" under it has the rest.
- **Recommended for you** (Videos tab, under Continue watching): picked from the genres of what you favourite, finish
  and watch for a while (quick peeks don't count), on every site you use plus similar sites you haven't tried;
  nothing you've seen, one card per show (seasons count as one). Refresh finds new ones (otherwise kept 3 hours).
  The picture plays it, the name opens the show. Code shared with the phone (`video/VideoRecommender.kt`).
- **Record**: press to start, press again to stop; the stretch is saved as an MP4 (graphics card encoder) in the
  recordings folder (Settings › Videos: recordings and snapshots folders, default Videos\MangaCracker and
  Pictures\MangaCracker\Snapshots).
- **GIF**: opens the GIF editor in place of the video, like ScreenToGif: **every frame from where you paused, in a row of
  boxes**, each with its own number (#) and time. **Delete what you don't want; whatever is left is your GIF**,
  and the preview above loops exactly that. No start or end to set. A click shows a frame and picks / unpicks it,
  sliding across boxes picks the run, the ✕ on a box deletes it; ← → step the shown frame (Shift 10); on the last frame a new press of → goes round to the first one, and ← on the first goes to the last (a key held down stops at the end); Home / End jump to the first / last frame. Buttons:
  **« Delete all before #N**, **Delete**, **Delete all after #N »** (from the frame you clicked last), **Select between**
  (click two frames, this picks all between them), None, **Delete frames [first #] to [last #]**, Undo (Ctrl+Z), Restore
  all; the Delete key deletes the picked frames, or the shown one (again = the next). You can delete anywhere, also in
  the middle: the rest stay in order and the GIF never blends across where they were. Numbers never change when frames
  go. The row is the 30 s from where you paused; for other frames, close it, go to that spot in the video and press GIF.
  Size (Tiny 2 MB / Small 5 MB / Big 10 MB / **480p** ~20 MB, the default / **720p** ~40 MB: the two "p" sizes keep
  their picture size and at least 20 fps, the file may end up a little over; the others shrink to fit), speed
  (0.25× to 2×: slow motion draws smooth in-between frames with RIFE, evenly spaced, also for crops of any shape),
  ping-pong, **Perfect loop** (it finds two frames in the part you kept that show the same picture with the
  motion going the same way, and the GIF runs from one to the other, so it wraps round without a jump and nothing is
  blended; every frame is compared with every other and the closest matching pair wins (one round, the smallest file), so trim a little more than one round and it cuts
  the rest off; the editor says which frames it used; slow motion draws its in-betweens across the wrap too; when no
  frame comes back it cuts at the two closest frames and says so), **Perfect loop + smooth** (the same loop, and
  the first quarter second is redrawn so the end slides into the start: the motion is moved, never faded, so even a
  match that is a little off has no small jump; skipped when the two frames are too far apart), **Ping-pong + smooth loop** (forward and back, slowing gently into each
  turn and out of it, so it loops with no jump and no bounce; a little longer than plain ping-pong), FPS (Auto /
  24 / 30 / 50: 50 makes smooth in-between frames), **✂ Crop** (a box over the preview: drag inside to move it, its
  edges / corners to size it, or outside to draw a new one; shapes Free / 1:1 / 4:3 / 16:9 / 9:16, its size in video
  pixels, No crop; the GIF is only that part, cut from the full-size video so it stays sharp), **Blur brush** (paint
  over the preview to blur what you want hidden: Thin / Medium / Thick / Huge, right-drag or Erase rubs it out, Light /
  Strong, Undo (also Ctrl+Z) / Clear; the preview shows it live, every frame of the GIF gets it, and it stays in place
  with a crop), then the phone's GIF
  engine. The finished GIF then plays in a
  box (at most its own size, with its size / frames / length): Show in folder, Copy (paste into Discord, a chat,
  Explorer), **Move to <folder>** (a folder the recordings folder links to with a Windows shortcut, e.g. "old": the
  GIF moves there and the other buttons follow it), **Delete** (not happy with it: the file goes and you're back in the editor with the same frames), Make
  another, Done.
  Slow motion and 50 fps get their in-between frames from **RIFE** (rife-ncnn-vulkan, rife-v4.6 model, on the
  graphics card; the same as the ScreenToGif AnimeGif presets): one run per GIF draws every pair of drawings' in-betweens.
  Scene cuts are never blended; fast action and a camera sliding past something near are not taken for cuts (a cut
  is one jump in a calm stretch), so they get in-betweens too instead of stalling then jumping. Shipped in `appResources/windows/rife` (not in git; copy `rife-ncnn-vulkan.exe`,
  `vcomp140.dll` and `rife-v4.6\` there); without it the built-in in-betweens are used.
- **Seek bar pictures**: point the mouse at the player's seek bar and a small picture of that moment shows above it,
  with its time, so you can find a scene without jumping around. Pictures come from the video's smallest size (quick:
  well under a second a picture on the sites, at once for downloads) and the ones already seen show straight away.
- **My GIFs & clips** (More): every GIF, snapshot and recording the player made, newest first, from the recordings and
  snapshots folders (Settings › Videos), and from folders those folders link to with a Windows shortcut (e.g. an
  "old - Shortcut" to where you keep older GIFs; those show the folder's name). Filters: All / GIFs / Snapshots / Clips, with the space they use. A GIF plays
  while the mouse is over it; the buttons on a picture copy it (paste into Discord, a chat or a folder), show it in
  Explorer or delete it (to the Recycle Bin). Click one to see it big: ← → (or the arrows on screen) go to the
  previous / next one, Delete deletes it, Esc goes back; clips play in Windows' own player.
- **Your stats** (More): your streak (days in a row you read or watched something), the last 7 days (chapters,
  reading time, videos, watching time, compared with the week before, and a bar for each day), an activity calendar
  of the last months, favourite manga and video genres, the titles you read most this month, and all-time totals.
  Reading time counts from the day you first open this version; the days before come from your history (chapters
  finished, videos watched).
- **Music** (own tab): type an anime and pick it from the suggestions (AniList, as you type: covers, format, year).
  Its page plays **every opening and ending in full**: **This season** or **All seasons** (the whole show in one
  list, season after season, each song once), all of them or only Openings / Endings, in order or **Shuffle**. The
  song list is MyAnimeList's (every OP / ED with its singer); each song plays in full from YouTube (YouTube Music's
  official audio first; covers, remixes and TV-size cuts are passed over), Opus 160 kbps, found when it starts. Below:
  **Soundtracks & albums**: official soundtracks and character-song albums from YouTube Music, and uploads from
  archive.org (FLAC or MP3, the quality on each track); open one or **Play all albums**. **Random anime songs**: the
  LISTEN.moe radio (Opus 192 kbps) with what's on now. A bar at the bottom (every screen but the reader and the video
  player) shows what plays, with previous / play-pause / next, stop, a line to jump in the song, **Loop** ("Loop all seasons" /
  "Loop all": after the last song back to the first, the default; "Loop 1 song"; "No loop") and the music **volume**
  (a slider in the bar). Switching tabs and coming back keeps the anime or album you had open. It keeps playing on other
  tabs and with the app in the background (also minimised); a video pauses it. Its own volume in Settings › Music.
- **Sounds while reading**: the 🎧 button in the reader (or Settings › Reader) plays a quiet loop under the pages:
  rain, café, fireplace, night crickets, or your own audio file (music: the Music tab). It fades out when you leave the
  reader and holds while the window is minimised; its own volume slider.
- **Sign-ins and Cloudflare checks** open a small Microsoft Edge window with the app's own profile (never your own
  Edge or Brave). Sign in there; the app picks the login up by itself. A login in your normal browser doesn't reach
  the app.
- **VPN with split tunnelling** (for sites that ask for an age check in your country, e.g. Rule34Video): add
  `MangaCracker App\app\MangaCracker.exe` to the VPN's list of apps (the place stays the same through updates),
  connect the VPN, then close and reopen MangaCracker (an app that was open before the VPN connected keeps going
  around it). The app uses plain IPv4 connections, which such VPNs need (else every list says "Cannot assign
  requested address").
- **Saved files**: pages and cutouts in a folder for each title (Save image, Save chapter and picked pages all go into
  the title's folder, named by chapter and page) inside the *Saved pages* folder of Settings › Downloads (default:
  Pictures\picif when you have that folder, else Pictures\MangaCracker), snapshots in Pictures\MangaCracker\Snapshots,
  backups in Downloads\MangaCracker. The app's own data (library, downloads, cookies, crash.log) is in
  %LOCALAPPDATA%\MangaCracker.
- **New chapters** are checked while the app is open; Windows notifications come from its tray icon.

## How it differs from the phone app

| Phone | Windows |
|---|---|
| Android web view (logins, Cloudflare, comix) | Microsoft Edge driven over DevTools (`platform/Edge.kt`, `ComixEdge.kt`): a visible app window for sign-ins, a headless phone-sized page for comix |
| ExoPlayer | libmpv in a native panel (`platform/Mpv.kt`); every request goes through a 127.0.0.1 relay that uses the site's own player client (`platform/StreamProxy.kt`), so cookies, keys and re-unlocking match the phone |
| Coil 2 + Android decoders | Coil 3 + Skia; AVIF (atsu) through ffmpeg (`platform/Avif.kt`) |
| WorkManager, notifications | coroutines while the app runs, tray notifications |
| MediaStore / share sheet | Pictures / Downloads folders, clipboard |
| ExoPlayer for sounds while reading | a second, sound-only mpv (`core/Ambient.kt`); the loops are unpacked to the app's data folder |
| Media3 HLS downloader | own HLS downloader: one variant, AES-128 pieces decrypted and joined into video.ts |

The shared code (every site, safety filters, library, downloads, backup, cutout, GIF engine) is the phone app's,
unchanged where possible: small stand-ins in `src/main/kotlin/android/...` (Context, Toast, Uri, LocalContext,
BackHandler) let those files compile as they are, so phone fixes can be copied over.

## Memory

Java runs with a 200 MB heap that shrinks when idle, the serial collector, the quick compiler only and small stacks
(`build.gradle.kts`). Pictures decode at the size they are shown; read-ahead pages only fill the disk cache;
`platform/MemoryKeeper` runs a quick collection past 280 MB so pictures held in native memory really go.
Measured (Task Manager working set): Home ~250 MB, Browse ~270 MB, reading ~300 MB, atsu's 900 x 16000 px strips
~500 MB while on screen, playing a 1080p video ~450-550 MB (mostly mpv).

## Building

- `Build and install.bat`: builds and installs to ONE fixed place, `MangaCracker App\app\MangaCracker.exe` (the
  Desktop shortcut, a VPN's app list or a firewall rule keep working after updates), **also while the app is open**:
  then the new build waits in `MangaCracker App
ext` (`current.txt` says so) and the running copy switches by itself
  at a quiet moment (minimized, or in front and untouched for 3 minutes on a calm screen; never while reading,
  watching, making a GIF or downloading), or at once from its "Update ready · Switch now" bar: it closes, a small
  hidden helper (`switch.ps1`, log in `switch.log`) swaps `next` in as `app` and starts it, on the same tab and in
  the same place (`platform/SelfUpdate.kt`). If the swap can't be done the copy in `next` starts instead, and moves
  into `app` at its next quiet moment.
- Needs JDK 21 (Gradle uses it) and Python (the copy step). Not in git, put them in `appResources\windows\` first:
  `libmpv-2.dll` (mpv's Windows build, 120 MB) and `rife\` (from the
  [rife-ncnn-vulkan release](https://github.com/nihui/rife-ncnn-vulkan/releases): `rife-ncnn-vulkan.exe`,
  `vcomp140.dll`, `rife-v4.6\`). ffmpeg is found on the PATH (winget's Gyan.FFmpeg).
- Icon: the phone app's (`appIcon/icon.ico` for the exe / shortcut, `src/main/resources/icon.png` for the window and
  tray), made from the phone's launcher layers.
- Tests: `gradlew test --tests '*SmokeTest'` (every site's first list), `*PageTest` (one page per site decoded),
  `-Psources=a,b` to pick sites.
- Off-screen runs: env `MC_OFFSCREEN=1` keeps the window far off the screen, never focused, no sound;
  `MC_OPEN=demo:read:atsu`, `demo:settings:<item>` opens Settings scrolled, `MC_READER_OPEN=bar|sounds` opens the
  reader's top bar / sounds sheet, `MC_DEMO_GIF=1` the GIF editor once a video plays.
- The phone's Home season effects are left out on purpose (not wanted on the PC).

## Not done yet

- Splitting giant strips (atsu) into pieces to bring their memory down.

## Tabs and who made it

- **Tabs:** right-click any manga, manhwa, doujin, chapter or video and choose *Open in new tab* (or Ctrl+click / middle-click). They sit in a strip along the top. On a title's page the same works on a tag, genre, artist, circle or uploader name: its list opens as a tab of its own.
- Only the tab on screen is loaded. The others keep your page or second, and come back after you restart the app.
- **Keys:** Ctrl+1 to 9 jump to a tab, Ctrl+Tab goes to the next, Ctrl+W closes, Ctrl+T keeps the page you're on as a tab.
- **Author, Artist, Circle:** shown on each title's page. Click a name to see their other works on that site.

## License

GPL-3.0 (see LICENSE). The Music tab uses [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor)
(GPL-3.0) for YouTube.
