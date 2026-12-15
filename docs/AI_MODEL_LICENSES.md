# Kord AI model licensing

This file records the model licenses relevant to the built-in stem-separation path.

## Default separator

- Model: UVR-MDX-NET-9482 (bundled ONNX weights).
- Model-weight license: MIT, as recorded by the model integration in `VocalTracker.kt`.
- Runtime: ONNX Runtime, MIT.
- App-side implementation: `VocalTracker.kt` is derived from Orchard and carries its AGPL-3.0-or-later notice. The app's overall source distribution is GPL-3.0; preserve the source and license notices when redistributing.
- Output: two stems (vocals and instrumental).

## Optional Demucs path

The currently configured `htdemucs` weights are marked CC BY-NC 4.0 (non-commercial). The Demucs code being MIT-licensed does not change the separate license of the trained weights. Kord therefore does not auto-download or select these weights by default. Do not distribute or use those weights commercially unless the rights holder grants permission or a separately verified permissive-weight model is substituted.

## General

A zero-cost download is not the same as a permissive license. Kord should verify the license of both model code and trained weights, keep attribution/NOTICE files, and avoid describing non-commercial-only weights as unrestricted.
