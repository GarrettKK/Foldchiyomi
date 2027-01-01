# Changelog

All notable changes to Foldchiyomi are documented here. For the changes it inherits from Mihon, see [Mihon's changelog](https://github.com/mihonapp/mihon/blob/main/CHANGELOG.md).

## [v1.10.0] - 2027-01-01

### Added
- **Dual page view: When unfolded in landscape** (thanks to [@daningalltombs](https://github.com/daningalltombs)). Two pages only on the inner screen held on its side; one page when it is upright, and on the cover screen either way up. "When unfolded" goes by width alone, so it also showed two pages upright, and "When wide" showed two on a cover screen turned on its side. Pick it under the reader's settings, **Dual page view**. The default is still "When unfolded".

## [v1.9.2] - 2027-01-01

### Fixed
- **Bubble zoom opening things that aren't bubbles**: a newspaper in someone's hands, the pattern of a kimono, a paper door. A bubble's lettering stands clear of its outline, while a texture runs right up to it, and that is now how the two are told apart. Measured on 214 manga pages with their text marked up: of the stops the swipe sequence made, 29% held no text before and 3% do now, and a tap that misses the bubbles opens something else about a quarter as often. Faces are most of what still gets through.
- **The swipe sequence skipping bubbles written top to bottom**, as Japanese and Chinese are. It looked for letters side by side in a row and passed over columns. On the same pages it now stops on 45% more bubbles.

## [v1.9.1] - 2026-12-29

### Fixed
- **The app crashed when a source answered with an HTTP error**, with extensions that read the error's status code: browsing or searching such a source closed the app instead of showing the error. The release build had stripped that part of the extension API as unused. It was there in earlier versions too.
- **Extensions that run JavaScript** would have crashed the same way: the script engine they call was stripped as well.

## [v1.9.0] - 2026-12-28

### Added
- **Bubble zoom size.** A slider for how large a bubble opens, from half the usual size to twice it: **Settings → Reader → Paged → Bubble zoom size**, or the reader's settings sheet. A bubble still never grows past the screen.
- **Single tap as a bubble zoom gesture**, next to double tap and long press. A tap on a bubble opens it; a tap anywhere else turns the page or opens the menu, as it always did.
- **Spine shadow.** A soft shadow along the seam of a two-page spread, so the pages read as a book lying open. Off by default: **Settings → Reader → Paged → Spine shadow**, or the reader's settings sheet.
- **Incognito mode from a source's menu.** The three-dot menu of an open source now turns incognito mode on and off for its extension: the same switch as on the extension's own page, where you'd look for it.

### Improved
- **Crop borders now works on two-page spreads.** The outer margins and the top and bottom are trimmed for the pair as a whole, so the artwork fills more of the screen; the seam stays in the middle, on the hinge. It was single-page only before.
- **Page turns commit more naturally** (thanks to [@arprge](https://github.com/arprge)). A slow, deliberate drag past about a third of the page now turns it instead of snapping back, the flick needed is the same on a wide unfolded screen as on a phone, and a cancelled turn no longer overshoots into the page on the other side.

### Fixed
- **The curl's corner when turning back at an angle** (thanks to [@arprge](https://github.com/arprge)). Pulling a page back diagonally could leave the corner stranded or whip it around; a single page let go at an angle now glides off along that angle.

## [v1.8.2] - 2026-10-27

### Fixed
- **The cover on the cover screen crashed the reader** when the phone took the outer screen back and offered it again, as around the notification shade or an app switch: the new window sometimes came before its display. It is now tried again a moment later instead.

## [v1.8.1] - 2026-10-27

### Fixed
- **The reader crashed on opening in 1.8.0**, on every device. The WebGPU library the build pulls in had been republished upstream with a native library that no longer matched its classes; the build now carries its own, checked copy.

## [v1.8.0] - 2026-10-27

### Added
- **The cover on the cover screen.** While the phone lies open, its outer screen shows the cover of what you're reading, like a book's cover facing out. Off by default: **Settings → Reader → Cover on the cover screen**. It uses Android 14's dual-screen mode, so it needs a foldable that offers its outer screen to apps; the phone takes the screen back when it folds or saves power.
- **Page turn sound.** A soft paper flip as a page turns over, off by default: **Settings → Reader → Paged → Page turn sound**, or the reader's settings sheet. It plays as a system sound, so silent mode mutes it.

## [v1.7.1] - 2026-10-16

### Fixed
- **Swiping through bubbles picked up faces, gloves and other white bits of the art.** A bubble found for the sequence now has to hold lettering: a few marks of about one height, side by side. Tapping a bubble is unchanged.
- **Swiping from a tapped bubble jumped elsewhere** when the sequence hadn't found that bubble itself. It is now placed in the order like the rest.
- **Swipe down for the next bubble**, up for the previous: reading runs down the page.

## [v1.7.0] - 2026-10-15

### Added
- **Swipe from bubble to bubble.** With a bubble open, swipe up for the next one and down for the previous, in reading order: right to left for manga, left to right for comics, panel by panel. Past the last one, it closes. The order is read off the page's panels, so an unusual layout can trip it; a tap on any bubble puts it right.
- **Bottom edge menu**, a new tap zone layout: only the bottom edge of the screen opens the menu, and a tap anywhere else does nothing. For reading with bubble zoom and no tap-to-turn, where a missed bubble used to bring the menu up.

## [v1.6.0] - 2026-10-15

### Added
- **Zoom to panel.** Settings → Reader → Paged → Zoom to panel, or the switch in the reader's sheet. The bubble gesture on artwork then zooms the page to frame the panel under it; another one zooms back out. It finds panels by the white gutters between them, so it skips borderless panels and dark pages, where it zooms in as usual.

### Improved
- **Tap another bubble while one is open** and it opens in its place. A tap on the open bubble, or anywhere else, closes it as before.
- **The icon's colours are inverted:** a light book on navy, rather than navy on paper.

### Fixed
- **Bubble zoom by long press opened the page menu instead.** A held finger jitters a pixel or two, which started a page turn a hair wide; that stopped the bubble opening. The press now takes the gesture and undoes the jitter.
- Zooming to a panel is paced like the double tap zoom, so the way in and the way out match at every animation speed setting.
- The bubble zoom gesture can be picked in the reader's own settings sheet too.

## [v1.5.0] - 2026-10-08

### Added
- **A new icon**, designed by a reader from the community: an open book of panels, with a speech bubble saying 折.
- **Shift spread pages.** A button in the reader's bottom bar, shown in two-page view, pairs the chapter's pages the other way round, for a chapter whose first page is half of a spread rather than a lone cover.
- **Fit height and original size apply to two-page spreads.** Pick them under scale type, and a spread grows past the screen's width, to pan.
- **Bubble zoom by long press.** Settings → Reader → Paged → Bubble zoom gesture. A long press that finds no bubble opens the page menu as before.

### Improved
- Bubble zoom opens faster, and follows the double tap animation speed setting: Fast and No animation apply to it too.
- In two-page view, a bubble cut by the seam between the pages now opens; before, touching the page's inner edge disqualified it.

## [v1.4.0] - 2026-10-02

### Added
- An empty library now shows how to read comics already on your phone, in three steps with a picture of the folder layout, and buttons to open Local source and the storage folder setting.

### Changed
- Reading modes have names that say what they're for: **Right to left (Manga)**, **Left to right (Comics)** and **Long strip (Webtoon)**.

## [v1.3.2] - 2026-10-01

### Fixed
- Reader settings that did nothing now work, or are hidden where they can't. Some were left over from Mihon's older readers and never reached Foldchiyomi's.
  - **Double tap to zoom** can be turned off in the paged reader too, and the webtoon switch now works. Bubble zoom still opens bubbles with it off.
  - **Double tap animation speed** applies.
  - **Animate page transitions** off turns page turns into a cut.
  - In the webtoon modes, tap zones, inverted tapping and crop borders follow the **Webtoon** section's settings, as the settings screen says they do.
  - Hidden while the high-quality renderer is on, since it has no use for them: splitting and rotating wide pages, webtoon side padding (the reader's own page width slider replaces it) and the menu-hide sensitivity. Scale type lists only the types it supports, and notes that a two-page spread always fits the screen.
  - **Dual page view** is in Settings → Reader → Paged as well as in the reader's sheet.

## [v1.3.1] - 2026-10-01

### Improved
- Bubble zoom works on Western comics. Their lettering is denser and runs into the bubble's outline, bubbles get joined together, and some have spiky outlines; most of those were skipped. On a page of *Batman: Year One*, 25 of 26 bubbles and narration boxes now open, up from 11, while lettering laid straight over artwork still doesn't.

### Fixed
- Turning a single page with a black reader background showed the back of the sheet almost black. It's paper-white again, with the print showing faintly through.

## [v1.3.0] - 2026-10-01

### Added
- Dual page view has a new **When unfolded** mode, now the default: two pages on a foldable's inner screen, one page on its cover screen, switching by itself as you fold and unfold. Pick it under the reader's settings, **Dual page view**.
- The first time you open a series, the reader asks how it reads: right to left for manga, left to right for comics, vertical or webtoon. The answer is saved for that series. Turn it off with **Don't ask again**, or under **Settings → Reader → Ask for each new series**.

## [v1.2.0] - 2026-10-01

### Improved
- Bubble zoom is sharper and cleaner. The bubble is enlarged with ArtCNN, a small neural network made for upscaling line art that runs on the phone's GPU, so lettering gets real edges instead of blur. The paper is cleaned to white and the ink to black, which clears up the grey haze and JPEG noise of low-quality scans. Colour is left alone.
- Bubble zoom can be turned off: **Settings → Reader → Paged → Bubble zoom**, or in the reader's own settings sheet.

## [v1.1.0] - 2026-10-01

### Added
- Bubble zoom: double-tap a speech bubble and it lifts off the page, enlarged and sharp, the way Google Play Books does it. Tap anywhere to put it back. Where the tap isn't on a bubble, double-tap zooms in as before.

## [v1.0.0] - 2026-09-30

First release. Based on Mihon 0.20.4 with its unreleased changes as of late September 2026.

### Added
- Interactive page curl, the default page transition. Grab a page by its edge or corner and it rolls over after your finger, showing the back of the sheet and casting shadows. It works in single-page and two-page spreads, backward, and right-to-left.
- Foldchiyomi identity: name, `app.foldchiyomi` package, the 折 icon and a monochrome themed icon.
- Signed releases on GitHub, with in-app update checks against this repository.

### Changed
- Two-page spreads are on by default.

### Removed
- Firebase analytics and crash reporting: never included in any build.

[v1.2.0]: https://github.com/GarrettKK/Foldchiyomi/releases/tag/v1.2.0
[v1.1.0]: https://github.com/GarrettKK/Foldchiyomi/releases/tag/v1.1.0
[v1.0.0]: https://github.com/GarrettKK/Foldchiyomi/releases/tag/v1.0.0
