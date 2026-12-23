<div align="center">
  <img src="fastlane/metadata/android/en-US/images/icon.png" alt="Look4Sat app icon" width="112" />

  <h1>Look4Sat — BA7OPF Orekit Edition</h1>

  <p><strong>Orekit-powered satellite tracking, native FT4/JTTY communications, and integrated radio &amp; antenna control for amateur satellite operators.</strong></p>

  <p>
    <a href="https://github.com/Iu-yang1/Look4Sat-BA7OPF-Orekit/releases/latest">
      <img src="https://img.shields.io/github/v/release/Iu-yang1/Look4Sat-BA7OPF-Orekit?label=latest%20release" alt="Latest release" />
    </a>
    <a href="https://github.com/Iu-yang1/Look4Sat-BA7OPF-Orekit/releases">
      <img src="https://img.shields.io/github/downloads/Iu-yang1/Look4Sat-BA7OPF-Orekit/total?label=downloads" alt="GitHub downloads" />
    </a>
    <a href="LICENSE">
      <img src="https://img.shields.io/github/license/Iu-yang1/Look4Sat-BA7OPF-Orekit" alt="GPL-3.0 license" />
    </a>
    <img src="https://img.shields.io/badge/Android-7.0%2B-3DDC84?logo=android&amp;logoColor=white" alt="Android 7.0 or later" />
  </p>
  <p>
    <a href="https://www.orekit.org/"><img src="https://img.shields.io/badge/Orbit%20engine-Orekit%2013.1.10-345F87" alt="Orekit 13.1.10" /></a>
    <img src="https://img.shields.io/badge/Digital%20modes-FT4%20%2F%20JTTY-345F87" alt="FT4 and JTTY" />
    <img src="https://img.shields.io/badge/Station%20control-CAT%20%2F%20Rotator-345F87" alt="Radio and rotator control" />
  </p>
  <p>
    <a href="https://github.com/Iu-yang1/Look4Sat-BA7OPF-Orekit/releases/latest"><strong>Download APK</strong></a>
    · <a href="https://github.com/Iu-yang1/Look4Sat-BA7OPF-Orekit/releases">All releases</a>
    · <a href="https://github.com/Iu-yang1/Look4Sat-BA7OPF-Orekit/issues">Report an issue</a>
    · <a href="https://github.com/Iu-yang1/uv-k1-k5v3-firmware-custom-look4sat">L4S firmware</a>
  </p>
</div>

> **About this repository:** An independently maintained fork of [atsunatsu/Look4Sat](https://github.com/atsunatsu/Look4Sat) (BA7OPF Edition), based on the original [Look4Sat by rt-bishop](https://github.com/rt-bishop/Look4Sat). This edition extends the original Android satellite tracker into a mobile amateur-radio operating station, combining orbital prediction, digital-mode communications, Doppler correction, antenna pointing and QSO logging in one application. It is not an official release of either upstream project or of Orekit.

## Screenshots

BA7OPF Orekit Edition — satellite operation, prediction and station management.

<p align="center">
  <img src="docs/screenshots/ft4-operation.jpg" width="24%" alt="FT4 satellite operation with spectrum, waterfall, GNSS timing and Doppler-corrected frequencies" />
  <img src="docs/screenshots/passes.jpg" width="24%" alt="Satellite pass list and polar tracks" />
  <img src="docs/screenshots/cat-control.webp" width="24%" alt="CAT radio model and connection settings" />
  <img src="docs/screenshots/logbook.jpg" width="24%" alt="Satellite QSO logbook and LoTW confirmations" />
</p>
<p align="center">
  <img src="docs/screenshots/sunlight-prediction.jpg" width="24%" alt="Satellite sunlight and eclipse prediction" />
  <img src="docs/screenshots/pass-schedule.webp" width="24%" alt="Upcoming passes and tracking schedule" />
  <img src="docs/screenshots/operating-tools.jpg" width="24%" alt="Operating tools including JTTY, FT4 and mutual pass prediction" />
</p>

## Features

### Orekit orbital and astronomical engine

- Calculate satellite orbits on-device using **[Orekit](https://www.orekit.org/) 13.1.10**, including SGP4/SDP4 propagation of TLE-compatible orbital elements.
- Use the IERS 2010 terrestrial reference frame, WGS84 Earth geometry, Earth orientation parameters (EOP), and consistent time-scale and reference-frame transformations.
- Calculate azimuth, elevation, slant range, range rate, ground tracks, footprints and Doppler-corrected frequencies from the propagated state.
- **NASA ISS OEM hybrid prediction:** consume NASA's CCSDS Orbit Ephemeris Message (OEM) for the ISS in the geocentric EME2000/J2000 frame. Use bounded OEM interpolation within valid ephemeris intervals and fall back to SGP4 outside them.
- Maintain cached astronomical data and ISS ephemerides for offline calculations; expose orbit-source and data-validity information where applicable.
- Predict full sunlight, penumbra and umbra over a configurable **1–365 day** interval. Find the longest continuous sunlight period and inspect individual intervals and illumination statistics.

### Native FT4 and JTTY satellite communications

- **FT4:** transmit and decode FT4 directly in the Android application through a native signal-processing backend, with a live spectrum, waterfall, time-slot progress, decoded messages and an assisted QSO workflow.
- Use GNSS-based time discipline on supported devices for slot-synchronized digital operation.
- **JTTY:** receive and transmit text messages with a native modem, live carrier search and tracking, selectable audio frequencies and configurable message templates.
- Integrate radio audio, CAT/PTT, satellite selection and independent uplink/downlink reference frequencies with the operating workbenches.
- Calculate Doppler compensation and frequency mapping for both normal and inverting linear transponders, with adjustable offsets.
- Decode CW using the integrated Morse decoder, operate the CW console with supported hardware, and receive SSTV images.

Digital transmission requires a compatible radio and correctly configured audio/PTT interfaces. FT4 and JTTY are separate native operating modes, not merely external decoder shortcuts.

### CAT radio control and Doppler tracking

- Connect compatible radios via **USB serial/OTG, Bluetooth SPP, raw TCP CAT or Hamlib `rigctld`**.
- Support a range of Icom, Yaesu and other radio profiles, including IC-9700, IC-705, FT-847, FT-817/818, FT-857/897 and FTX-1.
- Apply real-time uplink and downlink Doppler corrections, independent RX/TX reference frequencies and configurable tuning steps.
- Use frequency, mode, PTT, tone and status readback where supported by the selected radio and protocol.
- Support FTX-1 MAIN/SUB tuning and USB CAT operation with model-specific controls.
- Inspect and export connection and command diagnostics to troubleshoot CAT transport or protocol issues.

### Antenna rotator control

- Connect an azimuth/elevation rotator via USB serial, Bluetooth SPP, TCP or UDP, depending on the controller.
- Support **GS-232, EasyComm I/II/III, SPID ROT2PROG, Hamlib `rotctld`, PstRotator, SAEBRTRACK, OZ9AAR URC** and custom command templates.
- Automatically follow satellite passes, pre-position the antenna, stop movement and park the rotator.
- Manually set azimuth/elevation targets using the polar display or numeric entry, and view position feedback when available.
- Use configurable pointing ranges, including supported extended-azimuth rotators.

### L4S handheld radio integration

- Pair the application with the [Look4Sat L4S firmware for Quansheng UV-K1 / UV-K5 V3](https://github.com/Iu-yang1/uv-k1-k5v3-firmware-custom-look4sat) through USB CDC/Android OTG.
- Use independent RX/TX Doppler tracking for half-duplex handheld operation, configurable frequency steps, phone-based PTT and the integrated CW console.
- Manage satellite/transponder profiles with radio parameters and reference-frequency corrections, including JSON import/export.
- With compatible L4S V2 firmware, transfer multiple predicted pass ephemerides using the **L4E2** protocol for offline tracking and synchronize UTC automatically when connecting or reconnecting.
- Retain the online CAT control path for older compatible firmware without L4E2 support.

See the [L4S firmware releases](https://github.com/Iu-yang1/uv-k1-k5v3-firmware-custom-look4sat/releases) and matching application release notes for compatibility. Hardware-dependent features require suitable firmware, interfaces and radio setup.

### Satellite tracking and pass planning

- Track thousands of satellites using CelesTrak, SatNOGS, AMSAT and configurable orbital data sources.
- Import TLE and OMM/CSV mean-element data, configure custom sources, and manage source priority.
- Browse upcoming and active passes, including AOS/LOS, maximum elevation, duration, pass progress and polar tracks.
- Plan passes up to 10 days ahead, use the dedicated pass schedule and browse satellite positions on an interactive map or radar.
- Predict **mutual passes** between two stations, compare visibility and elevation curves, and inspect their ground tracks.
- Browse satellite transponders, uplink/downlink frequencies and AMSAT status reports.
- Use compact radar layouts for split-screen and small-window operation.

### Satellite logbook and grid maps

- Keep a local satellite QSO logbook with contact editing, search, filtering and ADIF-compatible import/export.
- Synchronize confirmed QSOs and worked/roamed grids with **ARRL Logbook of The World (LoTW)**; upload eligible contacts using an imported LoTW certificate.
- Connect to **Wavelog** for logbook synchronization and supported upload operations.
- Display Maidenhead/VUCC grid coverage, distinguish worked and roamed grids, and inspect contacts for individual grids.
- Overlay DXCC, WAPC, WAJA, WAZ and WAS award boundaries.
- Select map layers and manage multiple station locations and Maidenhead locators.

### Designed for portable and everyday operation

- Ad-free and offline-first, with local orbital calculations and cached data.
- Localized interface and adaptive layouts for phones and split-screen use.
- Configurable orbital and transponder data sources, application update checks, and local backup/restore.
- Network access is needed for fresh orbital data, online map layers and external services; previously downloaded data can be used offline within its validity limits.

## Getting started

1. Install the APK from [GitHub Releases](https://github.com/Iu-yang1/Look4Sat-BA7OPF-Orekit/releases/latest).
2. In **Settings**, configure your station coordinates or Maidenhead locator and update the orbital data sources.
3. Select a satellite and open its pass details, radar or transponder calculator.
4. For station automation, configure **CAT Radio Control** and the rotator connection as required, and confirm the radio's frequency mapping and antenna pointing.
5. For digital satellite QSOs, open **More → FT4** or **More → JTTY**, configure audio and PTT, and check the uplink/downlink reference frequencies. For FT4, verify time synchronization before operating.
6. Configure your logbook and optional LoTW/Wavelog integrations to record and synchronize contacts.

Keep orbital elements and astronomical data up to date. Prediction accuracy depends on the input ephemeris, its age, station coordinates and time quality. Operate only on appropriate satellite transponders and follow applicable operating guidelines.

## Download and compatibility

- **Download:** [Latest APK and release notes](https://github.com/Iu-yang1/Look4Sat-BA7OPF-Orekit/releases/latest).
- **Minimum Android version:** Android 7.0 (API 24).
- **Native Android ABIs:** `arm64-v8a` and `armeabi-v7a`.
- **Application ID:** `cn.ba7opf.look4sat.orekit`.

This edition installs separately from the original Look4Sat and BA7OPF Edition. It does not automatically migrate their local data. When upgrading from an older application ID, export a local backup in the old app, restore it in this edition and verify your data before uninstalling the old version. Password-protect backups containing credentials and keep them private.

## Data sources and attribution

- [Orekit](https://www.orekit.org/) and [Hipparchus](https://www.hipparchus.org/) — orbital mechanics, reference frames, astronomical calculations and numerical methods.
- [NASA ISS OEM](https://nasa-public-data.s3.amazonaws.com/iss-coords/current/ISS_OEM/ISS.OEM_J2K_EPH.txt) — direct ISS orbital ephemeris data.
- [CelesTrak](https://celestrak.org/) and [SatNOGS](https://satnogs.org/) — orbital elements and satellite/transmitter information.
- [AMSAT](https://www.amsat.org/) — amateur satellite information and status reports.
- [ARRL LoTW](https://lotw.arrl.org/) and [Wavelog](https://www.wavelog.org/) — optional QSO logging and confirmation services.
- [OpenStreetMap](https://www.openstreetmap.org/copyright) — map data attribution for the corresponding map layer.

External integrations are subject to their respective service availability, API limits, and terms.

## Build from source

The application uses Kotlin, Jetpack Compose, Gradle, Android NDK and native signal-processing libraries.

Current toolchain (see [Gradle version catalog](gradle/libs.versions.toml) and [native module configuration](core/ft4-native/build.gradle.kts)):

- JDK 21
- Android SDK Platform 37
- Android NDK `26.1.10909125`
- CMake `3.22.1`

Build a debug APK:

```bash
git clone https://github.com/Iu-yang1/Look4Sat-BA7OPF-Orekit.git
cd Look4Sat-BA7OPF-Orekit
./gradlew assembleDebug
```

Run unit tests:

```bash
./gradlew test
```

On Windows, use `gradlew.bat` in place of `./gradlew`. For release-specific build and hardware verification status, see the corresponding [release notes](https://github.com/Iu-yang1/Look4Sat-BA7OPF-Orekit/releases).

## Upstream projects and acknowledgements

This edition builds upon the work of:

- [rt-bishop/Look4Sat](https://github.com/rt-bishop/Look4Sat) — original Look4Sat application and satellite-tracking foundation.
- [atsunatsu/Look4Sat](https://github.com/atsunatsu/Look4Sat) — BA7OPF Edition and its amateur-radio operating tools.
- [Orekit](https://www.orekit.org/) and Hipparchus contributors — space-flight dynamics and mathematical libraries.
- [jl1nie/mfsk-core](https://github.com/jl1nie/mfsk-core) and the [WSJT-X](https://wsjt.sourceforge.io/wsjtx.html) development team — digital-mode algorithms and reference implementations.
- [JTTY-Go](https://github.com/Iu-yang1/JTTY-Go) — carrier search and tracking design references.
- [Hamlib](https://github.com/Hamlib/Hamlib) and the wider amateur-radio and open-source communities.

Thank you to the original authors, maintainers, contributors and satellite operators who make these tools and data available.

Third-party notices are included in the application's acknowledgements and source tree, including the [Orekit/Hipparchus notice](core/data/src/main/assets/licenses/Orekit-Hipparchus-NOTICE.txt) and [JTTY notice](core/ft4-native/src/main/resources/licenses/JTTY-NOTICE.txt).

## License

This project is licensed under the **GNU General Public License v3.0**. See [LICENSE](LICENSE). Third-party components retain their original licenses and attribution requirements.

<div align="center">
  <p><strong>Predict the pass. Track the satellite. Make the contact.</strong></p>
  <p>73!</p>
</div>
