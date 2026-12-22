# Hike Log

Android app that records waypoints with their times during a hike and saves the finished hike to a Google Sheets spreadsheet.

- One tap saves the time immediately. The name can follow later, and every entry can be edited.
- Everything is stored on the phone first, so no connection is needed on the way.
- Finished hikes are uploaded in the background as soon as there is a connection.

## Set up the spreadsheet

The app talks to a small script inside your spreadsheet. Try it with a copy of the spreadsheet first. An Excel file has to be converted with **File > Save as Google Sheets**, because only Google Sheets can run scripts.

1. Open the spreadsheet on a computer and choose **Extensions > Apps Script**.
2. Add a script file named `HikeLog`, paste the content of [`sheet-script/HikeLog.gs`](sheet-script/HikeLog.gs) and save. Leave existing scripts as they are.
3. Select the function `setUpHikeLog`, click **Run** and allow access. Google warns that it hasn't verified the script; you can continue through **Advanced**.
4. Copy the key from the execution log.
5. Choose **Deploy > New deployment**, type **Web app**, execute as **Me**, access **Anyone**. Copy the URL that ends with `/exec`.
6. Enter the URL and the key in the app under **Settings** and tap **Save and test connection**.

The app doesn't sign in to Google, which is why access has to be open to anyone. Requests without the key are rejected, so keep the URL and the key private.

After changing the script, choose **Deploy > Manage deployments > Edit** and select **New version**. The URL stays the same.

### Expected layout

The spreadsheet needs a sheet `Template` and an overview `Übersicht`. Both names can be changed at the top of the script.

| Case | Result |
| --- | --- |
| New mountain | A copy of `Template`, with times in column A and text in column B from row 11 on |
| Known mountain | The next free column of its sheet, with time and text in one cell |
| Several days | A blank row between days, a date such as `14. - 16.09.2023` and a duration such as `3 d` |

Existing hikes are not overwritten. The script also appends a row to the overview. If you already have a function that updates the overview, enter its name as `UPDATE_FUNCTION`; it then runs after every hike instead.

## Install the app

Open the latest [release](https://github.com/Jakob-Lau/hike-log/releases/latest) on the phone, download `hike-log.apk` and open it. New versions install over the old one and keep the recorded hikes.

## Development

The app is written in Kotlin without runtime libraries. It needs JDK 21 and the Android SDK.

```sh
./gradlew testDebugUnitTest assembleDebug
node --test sheet-script/HikeLog.test.js
```

Commits follow [Conventional Commits](https://www.conventionalcommits.org), for example `feat: add altitude to waypoints`.

Merges to `main` and pull requests only build and test the app. Publishing a GitHub release with a tag such as `v1.0.0` builds the signed APK and attaches it to the release.

The release build needs two repository secrets: `SIGNING_KEYSTORE_BASE64`, a base64-encoded keystore with the alias `hike-log`, and `SIGNING_PASSWORD`, its password.
