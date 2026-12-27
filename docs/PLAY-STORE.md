# RideScreen AA on Google Play — status and checklist

Two builds come from the same code (Gradle product flavors, dimension `store`):

| | `github` | `play` |
|---|---|---|
| applicationId | `dev.zanderp.opencfmoto` (unchanged, installs over v1/v1.1) | `app.ridescreen` |
| versionCode | `102` (phone and watch) | phone `102001`, watch `102501`; `-PplayBuild=N` for the next uploads |
| Updates | in-app check against GitHub Releases | Google Play only (self-update is against Play policy) |
| Tips | Ko-fi link (+ original author's Ko-fi) | none; `-PplayTips=true` shows the maintainer's Ko-fi only |
| Trip video | finds the clips in the gallery (`READ_MEDIA_VIDEO`) | the rider picks them in the system file picker, no permission |
| Crash detector | alarm, SMS and call | alarm only (`SEND_SMS` and `CALL_PHONE` are not in the build) |
| ABIs | arm64-v8a APK | all (AAB, Play splits it) |
| Signing | debug key | upload key outside the repository; Play signs with its own key |

The two can't replace each other: Play re-signs with its own key. The Play build warns if the other one is installed
(`OtherCopy`) and offers to restore its full backup (Settings ▸ Privacy and backups).

## Building the bundles

The upload key lives in `~/RideScreen-firma/` on the maintainer's PC (`play-upload.p12` + `play-upload.properties` with
`storeFile`, `storePassword`, `keyAlias`). Never in the repository, in CI or in a chat. Another file: `-PplayKeyFile=…`.

```
gradlew :app:bundlePlayRelease :wear:bundlePlayRelease -PappVersion=3.1 -PversionSuffix= -PplayBuild=1
```

Without the key file the bundles are signed with the debug key, and Play refuses them.

## Tips and the payments policy

Google's [payments FAQ](https://support.google.com/googleplay/android-developer/answer/10281818) lets a tip that goes in full
to the creator and unlocks nothing stay outside Play Billing. In August 2026, though, Google refused AnkiDroid's updates over
an in-app donation link and wrote that donations are only for validated tax-exempt organisations
([ankidroid/Anki-Android#21656](https://github.com/ankidroid/Anki-Android/issues/21656)). The tip argument was not tested
there. So the button stays out until Google support answers in writing. Never link to it from the store listing.

## Pending
- [x] Play Console account, verified on 24 Dec 2026; app created as a draft (`app.ridescreen`, free, default language es-ES).
- [ ] Upload key.
- [ ] Listing (texts in `docs/store/`, checked by `docs/store/check.py`), icon 512 px, feature graphic 1024 × 500, screenshots
      (phone and Wear OS), privacy policy URL.
- [ ] Data safety, content rating, target audience (18+), ads (none), health (heart rate) declarations.
- [ ] Permission declarations with a video: background location; foreground services (connectedDevice, location,
      mediaProjection, microphone, dataSync, health on the watch); full-screen intent.
- [ ] Closed test with 12+ testers for 14 days in a row (personal accounts created after 13 Nov 2023), then ask for production.
- [ ] Moving a real phone from the GitHub build to the Play build with the full backup.
