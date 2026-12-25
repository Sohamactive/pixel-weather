# Pixel Weather (Android Native App + Live Animated Home-Screen Widget)

A native Kotlin Android app & resizable live animated home-screen widget faithfully porting the 4-ink ordered-dither engine from [chatcn.dev/docs/components/pixel-weather](https://chatcn.dev/docs/components/pixel-weather), powered by live [Open-Meteo](https://open-meteo.com/) forecasts (no API key required).

![Pixel Weather 6-scene preview](preview-sheet.png)

## Features (v1.4)
- **Full-bleed floating overlays:** City/condition and temperature stay on by default; feels-like, hi/lo, wind, humidity, rain chance, AQI, and local time can be toggled as compact ink-outlined stats over the landscape. No separate bottom bars.
- **Live animated widget:** 12-frame `ViewFlipper` loop at `flipInterval="100"` (~10 FPS) using `RGB_565` bitmaps, XML rounded-corner clipping, and a static fallback if a launcher rejects the Binder payload.
- **Smooth in-app motion:** `PixelWeatherView` renders off the UI thread at Choreographer-paced 30–60 FPS with cached sky/mountain/cottage layers when the hour is unchanged.
- **Automatic Sync:** Updates widgets immediately on any in-app change plus automatic 15-minute WorkManager weather sync and a separate offline-safe sky/hour tick.
- **Authentic pixel-art UI:** Silkscreen type, custom checkbox/switch/seekbar/radio drawables, and a double-bordered city-search dialog — no Material pills or default dialog chrome.
- **Air Quality:** US/EU AQI and PM2.5 from the free Open-Meteo Air Quality API, with graceful fallback so weather still loads if AQI fails.
- **Optional 4-Ink Palette Themes:** Dynamic Sky (default), Game Boy DMG, Amber CRT, and E-Ink Mono — selectable in the app and per widget, rendered through the existing 4-ink engine.

## Build
```bash
./gradlew assembleDebug testDebugUnitTest
```

GitHub Actions runs the same unit tests and debug assemble on every push and pull request, and uploads the debug APK as a workflow artifact. Pushing or merging to `main` automatically builds the APK and creates or updates the latest GitHub Release (`v<versionName>`) with `PixelWeather-v<versionName>.apk` attached. Pull requests do not publish a release.

## Credits
Original Pixel Weather web component and 4-ink dither engine by Aaditya Chowdhury ([chatcn.dev/docs/components/pixel-weather](https://chatcn.dev/docs/components/pixel-weather)). Weather and air-quality data by [Open-Meteo](https://open-meteo.com/). Air-quality forecasts include CAMS ENSEMBLE data.
