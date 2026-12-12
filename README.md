Label Printer for Android
=========================

Prints from an Android phone straight to a ZPL or TSPL label printer over the
network, such as the Westinghouse WHTP203e (ZPL) or the Phomemo D530 Pro
(TSPL). It needs no computer: the phone sends the same ZPL or TSPL as
[LPrint](https://github.com/michaelrsweet/lprint) (and this fork of it, which
sends each ZPL label inline in `^GFA`) to the printer's port 9100.

- **Print from any app**: every saved printer appears in Android's Print
  dialog. This is a standard Android print service.
- **Share a PDF or image** to *Label Printer* (or pick one in the app) and
  it shows a **preview of the exact labels** that will print, dithered to
  1-bit at the printer's resolution, one label per PDF page, before you
  press Print. Long PDFs show the first label while the rest render. Choose
  how many copies of each label to print.
- **Saved printers**: find printers on the network or add one by address.
  Each keeps its own label size, darkness and orientation; one is the
  default, which the app opens with.
- White margins are trimmed and landscape pages turned, so a shipping label
  on a letter-size PDF fills the 4x6 label. Both can be turned off.
- Label sizes from 4x6 down to 2x1 in, or a custom size, with adjustable
  darkness.
- **Printer problems are reported**: before each job the app asks a ZPL
  printer for its status (`~HS`), so a printer that's out of labels, paused
  or has its head open gives a clear message instead of a job that
  silently doesn't print. (TSPL printers don't answer `~HS`.)
- **Set up as it's added**: a printer added from **Find printers…** or by
  its address is asked what it is, and its language, resolution and model
  name are filled in. A ZPL printer answers `~HI` with its model and
  resolution. A TSPL printer answers `~HI` with `Cmd error`, and its model
  comes from TSPL's `~!T`; TSPL printers don't report their resolution, so
  it's told from the model where it can be (the Phomemo D530 Pro is 300 dpi,
  and TSC numbers its models by resolution: TE210 203 dpi, TE310 300 dpi,
  MH640 600 dpi), and otherwise left for you to choose. Printers that say
  they're office printers aren't asked, as they'd print the question.
  **Check printer** asks again.
- 203, 300 and 600 dpi printers.
- **Print speed** per printer. A printer that turns out to speak TSPL is set
  to 2 in/s: at its own speed the D530 Pro leaves white flecks in grays.
- Per printer: how it finds each label (gaps or marks as LPrint sends them,
  standard ZPL gaps, or a continuous roll), and an alignment nudge in mm
  for printers that print slightly off-center.

- **Labels from other apps**: [Label Maker](https://github.com/MooseOnTehLoose/LabelMaker)
  (or any app) can send a PDF of labels it has laid out at an exact size;
  they're printed as they are, not trimmed or turned. Once they're
  printed, or the preview is cancelled, you're back in that app, which is
  told how many were printed. Labels shared or opened from another app go
  back to it the same way. See `PrintLabelsIntent.kt` for how to send them. Other apps can also read
  the saved printers' names, resolutions and loaded label sizes (never
  their addresses), so labels are laid out for the right printer: see
  `PrintersProvider.kt`.
- **Updates**: once a day the app asks GitHub whether there's a newer
  release and offers to download it (or skip that version). Nothing about
  you or your phone is sent. Turn it off, or check now, from the menu.
  On a pre-release you're offered newer pre-releases; on a stable release,
  only stable ones.

Requires Android 11 or later. The phone must be on the same network as the
printer.


Installing
----------

1. Download the APK from the [Releases](https://github.com/MooseOnTehLoose/ZplLabelPrint/releases)
   page, or build it (see below).
2. Copy it to the phone and open it, allowing installs from that source when
   asked. Or, with USB debugging on: `adb install app/build/outputs/apk/debug/app-debug.apk`
3. Open **Label Printer** and tap **Find printers…** (or **Add by
   address** and enter its IP). It's asked what it is and set up to match:
   check the resolution it reports, which a TSPL printer may leave to you.
4. Tap **Turn on the print service** and switch on *Label Printer*.
5. Tap **Print a test label** to check that the label lines up and the
   darkness is right.


Building
--------

You need a JDK (17 or later) and the Android SDK (platform 36).

    echo "sdk.dir=$HOME/Android/Sdk" > local.properties
    ./gradlew assembleDebug        # APK in app/build/outputs/apk/debug/
    ./gradlew testDebugUnitTest    # unit tests: ZPL and TSPL encoders, dither, parsing, discovery
    ./gradlew connectedDebugAndroidTest  # on a device or emulator: PDF rendering, saved printers

Release builds (`./gradlew assembleRelease`) are signed with the key
described in `~/Android/keys/zplprint-release.properties` (or the file given
with `-Pzplprint.signing=<file>`), which holds `storeFile`, `storePassword`,
`keyAlias` and `keyPassword`, or in the environment variables
`ZPLPRINT_STORE_FILE`, `ZPLPRINT_STORE_PASSWORD`, `ZPLPRINT_KEY_ALIAS` and
`ZPLPRINT_KEY_PASSWORD`. Without either they're built unsigned.

On GitHub, every push and pull request is built and tested
(`.github/workflows/ci.yml`), including the on-device tests on an emulator.

Releases are built by GitHub too (`.github/workflows/release.yml`). Set
`versionName` and `versionCode`, commit and push, then push a tag with the
release notes as its message:

    git tag -a v0.1.0-beta.3 --cleanup=verbatim -F notes.md
    git push origin v0.1.0-beta.3

The workflow checks that the tag matches `versionName`, runs the tests,
signs the APK with the key kept in the repository's `release` environment
secrets (which only `v*` tags can use), checks that it's signed with the
release certificate, and publishes it. Tags with a `-` (such as
`-beta.3`) are published as pre-releases.


How it works
------------

| File | What it does |
|------|--------------|
| `zpl/ZplEncoder.kt` | A port of `lprint-zpl.c`: job and label commands, `^GFA` with ZPL ASCII compression |
| `tspl/TsplEncoder.kt` | A port of `lprint-tspl.c`: `SIZE`, `DIRECTION`, `GAP`, `DENSITY`, `SPEED`, `CLS`, an uncompressed `BITMAP`, `PRINT 1,1` |
| `zpl/Dither.kt` | A port of LPrint's dither (`lprint-common.c`) with PAPPL's clustered-dot matrix, and LPrint's gamma for 300 and 600 dpi |
| `LabelRenderer.kt` | Renders PDF pages (`PdfRenderer`) and images to label size: trim, rotate, fit |
| `PrinterClient.kt` | Raw TCP to port 9100, and the `~HI` identification and `~HS` status queries |
| `PrinterProfile.kt` | Saved printers and the default |
| `PrinterFinder.kt` | Finds printers: Bonjour (`_pdl-datastream._tcp`) and a port-9100 sweep of the subnet |
| `PrintLabelsIntent.kt`, `PrintersProvider.kt` | Labels from other apps, and the saved printers they can see |
| `LabelPrintService.kt` | The Android print service |
| `MainActivity.kt` | Printers, settings, preview, test label, and printing files |

`LPrintCompatibilityTest` checks the encoder against real output from this
fork's LPrint (`src/test/resources/lprint-sample-label.zpl`). The app's
bytes are identical, except for LPrint's `~HQES` status queries, which the
WHTP203e ignores. `TsplEncoderTest` checks the TSPL encoder against the bytes
`lprint-tspl.c` produces with LPrint's settings for the D530 Pro
(`tspl_300dpi`, gap labels, darkness 50 %, which is `DENSITY 8`), and
`DitherTest` checks the dither dot for dot against what LPrint's own
`lprintDitherLine()` produced (`src/test/resources/dither-*`).

Darkness is saved as ZPL's 0-30. A TSPL printer gets the same share of its
`DENSITY` 0-15, as LPrint converts its percentage: 15 is `~SD15` and
`DENSITY 8`. LPrint prints ZPL upside down (`^POI`) and TSPL the right way
up (`DIRECTION 0,0`), so changing a printer's language sets that too. Speed
is sent where LPrint sends it: `^PRn,n,n` after `^MTD`, and `SPEED n` after
`DENSITY`.

For ZPL the app sends the same setup commands as LPrint: `^MMT` (tear-off), `~SD`
darkness, `^POI` (printed upside down, which you can turn off), `^MTD`
(direct thermal) and `^MNM`. Note that LPrint sends `^MNM` (black-mark
sensing) for gap labels, and the app copies it because that is what is known
to work on the WHTP203e. The usual gap-sensing command would be `^MNY`.


Finding printers
----------------

**Find printers…** looks two ways at once, for about six seconds:

- **Bonjour**: printers announcing `_pdl-datastream._tcp`. Their record says
  which page languages they take, so office printers that don't list ZPL
  are marked "a document printer, not ZPL" and listed last.
- **A sweep of the Wi-Fi subnet** (up to 254 addresses) for anything
  listening on port 9100. This finds printers like the WHTP203e that don't
  announce themselves. It only connects and disconnects, so it never makes
  an office printer print a stray page. To name what it finds, it reads the
  title of the device's web page on port 80 (the WHTP203e's page is
  "WHTP203e Print Server", so it's saved as "WHTP203e").

**If the printer's address changes**: most routers hand out addresses that
can change, for example after a power cut. When a saved printer can't be
reached, run **Find printers…** again: a printer found at a new address
under the same name is shown as "saved as … at (old address)", and tapping
it offers to update the saved printer. To stop the address changing at all,
reserve it for the printer in the router's DHCP settings (often called a
"DHCP reservation" or "static lease").


License
-------

Apache License 2.0. The ZPL and TSPL encoders and dithering are ported from
[LPrint](https://github.com/michaelrsweet/lprint) by Michael R Sweet; see
`NOTICE`.
