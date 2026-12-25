# Seshat AI (سشات) — third-party notices

This project is licensed under the GNU Affero General Public License v3.0 (see LICENSE).
Source is published with every release.

Libraries used in this build:

- **pdfbox-android** (com.tom-roush:pdfbox-android 2.0.27.0) — Apache License 2.0.
  Used for PDF structure parsing, text-layer extraction and writing the output file.
- **AndroidX** (core-ktx, activity-compose, lifecycle) — Apache License 2.0.
- **Jetpack Compose** (UI, Material3) — Apache License 2.0.
- **Kotlin standard library and kotlinx-coroutines** — Apache License 2.0.

Page rendering for the in-app viewer uses the platform `android.graphics.pdf.PdfRenderer`
(part of Android, not a bundled library).

MuPDF is not used in this build. It may replace the PDF engine later; its licence is AGPLv3,
which this project's licence is compatible with.
