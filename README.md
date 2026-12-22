# Hike Log

Android app that records waypoints with their times during a hike and saves the finished hike to a Google Sheets spreadsheet.

- Waypoints can be set from the lock screen, without unlocking the phone: tap the notification to enter a title right away, or its button to only save the time and position. On Android 16 and later, the running hike is a live update.
- One tap saves the time immediately. The name can follow later, and every entry can be edited.
- Everything is stored on the phone first, so no connection is needed on the way.
- Finished hikes are saved to the spreadsheet in the background as soon as there is a connection.
- Hikes that are already in the spreadsheet are shown in the app, also without a connection.
- Waypoints get their GPS position, and every hike can be shown on a map. Positions can be set and changed there later.
- A hike can be handed to Bergfex as a GPX file.
- Hikes in the spreadsheet can be edited in the app. Only the cells that you change are written.

## Install the app

Open the latest [release](https://github.com/Jakob-Lau/hike-log/releases/latest) on the phone, download `hike-log.apk` and open it. From version 1.1.0 on, the app tells you about new releases and installs them after a tap. Updates keep the recorded hikes.

## Connect a spreadsheet

Open **Settings** in the app, sign in with Google and choose the spreadsheet. The app can only open the file that you choose. The file has to be a Google Sheets spreadsheet, not an Excel file.

The spreadsheet needs one sheet per mountain and a sheet named `Template`:

| Case | Result |
| --- | --- |
| New mountain | A copy of `Template`, with times in column A and text in column B from row 11 on |
| Known mountain | The next free column of its sheet, with time and text in one cell |
| Positions | One column per hike, titled `GPS` and the date, to the right of all hikes. Positions stand in the same rows as the waypoints. |
| Several days | A blank row between days, a date such as `14. - 16.09.2023` and a duration such as `3 d` |

Existing hikes are not overwritten. The app does not change the overview sheet `Übersicht`.

## Positions and map

The app asks for the precise location when you start a hike. To save battery, it only uses GPS after you set a waypoint, for a few seconds and two minutes at most. The phone can be locked in the meantime. It saves the position of each waypoint, not the whole route. The line on the map therefore connects the waypoints directly.

Maps come from [OpenTopoMap](https://opentopomap.org) and [OpenStreetMap](https://www.openstreetmap.org/copyright). Parts that you have viewed stay on the phone for a while.

**Open in Bergfex** hands over a GPX file with the waypoints and a track. If Bergfex does not take it directly, save the file and choose **GPX importieren** in the Bergfex settings.

## Google Cloud project

Google only lets registered apps sign in, so the app needs a Google Cloud project once:

1. Create a project and enable the **Google Sheets API** and the **Google Picker API**.
2. Set up the **Google Auth Platform** with the audience **External**.
3. Under **Clients**, create a client of type **Android** with the package name `io.github.jakoblau.hikelog` and the SHA-1 fingerprint `FB:C0:A2:DD:9D:47:23:C8:57:2F:44:AD:2D:D8:03:2F:44:62:C3:D4`. No key has to be added to the app.
4. Under **Branding**, add the authorized domain `github.com`, the home page `https://github.com/Jakob-Lau/hike-log` and the privacy policy `https://github.com/Jakob-Lau/hike-log/blob/main/PRIVACY.md`.
5. Under **Audience**, publish the app. While it is in testing, only listed test users can sign in, and they have to do so again every seven days.

## Development

The app is written in Kotlin. It needs JDK 21 and the Android SDK.

```sh
./gradlew assembleDebug testDebugUnitTest
```

Google sign-in only works in builds with the release signature.

Commits follow [Conventional Commits](https://www.conventionalcommits.org), for example `feat: add altitude to waypoints`.

Merges to `main` and pull requests only build and test the app. Publishing a GitHub release with a tag such as `v1.0.0` builds the signed APK and attaches it to the release.

The release build needs two repository secrets: `SIGNING_KEYSTORE_BASE64`, a base64-encoded keystore with the alias `hike-log`, and `SIGNING_PASSWORD`, its password.
