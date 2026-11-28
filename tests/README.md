# Independent integration verification

Run from PowerShell:

```powershell
.\tests\run-integration.ps1
```

The runner compiles the production `HttpServer`, `FileRepository`, `ShareStore`
and `ThumbnailProvider`
unchanged, using a real `org.json` runtime from the Gradle cache. Only Android
platform adapters are substituted. Image adapters use real JDK ImageIO decoding,
scaling and JPEG encoding; the video frame adapter never fabricates a success.
Positive video thumbnail checks run on the real Android emulator. Tests create
their own files below `tests/runs/` and use actual TCP HTTP requests against an
ephemeral local port. They never connect to or install on a phone.

If the default portable JDK or JSON cache is unavailable, pass explicit paths:

```powershell
.\tests\run-integration.ps1 -Jdk 'C:\path\to\jdk17' -JsonJar 'C:\path\to\json.jar'
```

The current suite checks password and administrator access, protection of nested
shares, password/session revocation, recursive search, type filters, name/time/size
sorting, Unicode file names, media byte ranges, traversal and origin checks,
new folders, interrupted upload cleanup, upload collision and replacement,
renaming, recursive deletion, shared-root moves/deletion, recursive ZIP downloads,
the default 5 GiB cap and aggregate cap enforcement, unsharing, and stopping the
server with an idle connection. A machine-readable report is saved in each run's
`integration-results.json`.

Further checks cover actual recursive folder sizes, inline SVG sandboxing,
blocked-share identifiers, service restart, and classification preview followed
by real moves with same-name collision avoidance and synchronized shared paths.
Symbolic link checks skip explicitly when Windows does not grant link creation.
The complete-search regression creates 50,001 unmatched zero-byte files followed
by a child folder containing the target; it verifies that the target is found
after the old traversal limit. This makes a full run take about a minute on NTFS.
That one large-directory request permits up to 180 seconds when an emulator or
antivirus is active; ordinary test requests retain a 60-second read timeout.

The test covers HTTP behavior and Java storage logic. It does not simulate Android
storage permission UX, foreground service restrictions, browser codec support, or
audible media output; those require device/emulator and browser verification.

For visual browser verification with the same real HTTP implementation:

```powershell
.\tests\run-integration.ps1 -Preview -PreviewPort 18080
```

Open `http://127.0.0.1:18080`. The temporary fixture includes two real generated PNGs,
a playable two-second PCM WAV, documents, nested folders and a password-protected
child share. Its administrator password is `preview-admin-8080`; the protected
share password is `preview-share-8080`. These passwords and samples exist only in
the JVM test process. Using the preview page's **关闭服务** action stops the process.
The preview helper is under `tests/` and is never packaged in the APK.

Version 1.0.1 adds recursive file-only category checks (including `.EXE` and
`.exe`), type/search intersections, category sorting, and thumbnail authorization,
bounded JPEG output, cache access control, invalid-media and path checks. The
preview now includes two different real PNGs, two playable MP4 paths and deep
EXE samples for category and previous/next media verification.

`tests/native-smoke.ps1` verifies the APK on an already running isolated API 26
emulator. It rejects physical-device serials. It installs the APK, grants storage
permissions, checks automatic foreground service startup, shares real emulator
storage, searches a child file, uploads bytes, and checks a ranged response. It
also pushes generated PNG/JPEG and emulator-recorded MP4 fixtures, verifies EXE
categories with uppercase/lowercase deep paths and their search intersection,
and decodes all returned thumbnails to check their JPEG format, bounded size,
EXIF rotation and actual API 26 video frame extraction.
It also requests a 320-pixel image thumbnail to cover larger tiles, records the
installed package version, and verifies that a 1.0.2 APK serves its tile controls.
It writes screenshots and a JSON report under `tests/runs/`. The optional
`tests/fixtures/playback-test.mp4` is a three-second screen recording made only
in the isolated emulator for browser decoding/seek checks, never user content.
Its default APK is `dist/手机共享-1.0.2.apk`; override with `-Apk` when needed.

Version 1.0.2 adds browser tile/list view switching and tile thumbnail sizing.
Its Android backend is unchanged from the 1.0.1 build that passed 63 integration
checks (one Windows symbolic-link permission skip). This evidence retains its
original execution timestamp; it is not presented as a new full-suite run.
The 1.0.2 acceptance additionally installs 1.0.1 with configured test settings,
upgrades it in place, verifies persistence and real image/video thumbnails on
API 26, and checks the tile controls in desktop/mobile browsers.

Regenerate the asymmetric PNG and orientation-6 JPEG fixtures with:

```powershell
.\tests\run-integration.ps1 -PrepareMediaFixtures
```

The JPEG contains a real APP1 EXIF tag. These files are generated locally from
test graphics and are never sourced from a person's photos. The native runner
uses `18081 -> 8080` forwarding and the actual listener Host header; browser
verification can use a separate `8080 -> 8080` forward on an unused host port.
Only serial-specific emulator forwards should be added or removed.
