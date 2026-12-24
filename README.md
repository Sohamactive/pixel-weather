# Pixel Weather (Android)

Native Android app and resizable home-screen widget faithfully porting the 4-ink ordered-dither Pixel Weather component from [chatcn.dev]
Built with AI-assisted coding by porting the Pixel Weather engine from chatcn.dev to native Android (Kotlin)
(https://chatcn.dev/docs/components/pixel-weather).

![Pixel Weather 6-scene preview](preview-sheet.png)
![Pixel Weather v1.2 widget sizes preview](widget-v1.2-preview.png)

## Features
- **4-ink ordered-dither engine:** Ported from `chatcn.dev` (`CW = 276`, `CH = 284`) with OKLab palette interpolation across 13 clear-day time stops and 5 weather overrides (overcast, wet, drying, snowy, foggy).
- **Live Open-Meteo forecasts:** Hourly & 7-day weather + worldwide city search via Open-Meteo Geocoding with no API key required, plus optional GPS with reverse-geocoded city names.
- **Minimal, resizable home-screen widgets:** Clean pixel landscape + temperature + city/condition + 24-hour bar strip across 2×2, 4×2, 4×3, and 5×2 sizes, with per-widget customization and tap-to-refresh.
- **Tap for full Weather Stats:** Tapping any widget opens the interactive 24-hour sky scrubber, live-updating 2×3 stats grid (Feels Like, High/Low, Humidity, Wind, Rain Chance, Sunrise/Sunset/UV), hourly strip, and 7-day forecast.

## Build
Open in Android Studio (AGP 8.7+, JDK 17, Android SDK 35) or run:
```bash
gradle assembleDebug
gradle testDebugUnitTest
```

## Credits
Original Pixel Weather web component and 4-ink dither engine by Aaditya Chowdhury ([chatcn.dev/docs/components/pixel-weather](https://chatcn.dev/docs/components/pixel-weather)). Weather data by [Open-Meteo](https://open-meteo.com/).
