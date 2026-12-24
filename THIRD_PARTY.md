# Third-party components and data

| What | Used for | License |
|---|---|---|
| [LiteRT 1.4.2](https://github.com/google-ai-edge/LiteRT), by Google. Unmodified | Running the depth model | Apache 2.0 |
| [MediaPipe selfie multiclass 256×256](https://ai.google.dev/edge/mediapipe/solutions/vision/image_segmenter), by Google. Weights stored as int8; the calculation is still float32 | Cutting out the person in the lock screen photo | Apache 2.0 |
| [GeoNames](https://www.geonames.org). Filtered and shortened by `tools/ciudades.py` | List of cities stored inside the app | CC BY 4.0 |
| [MET Norway](https://api.met.no) | Weather forecast, requested by the app | CC BY 4.0 |
| [Open-Meteo](https://open-meteo.com) | Weather forecast, if you choose it in Settings; temperatures are rounded | CC BY 4.0 |
| [Kotlin standard library](https://kotlinlang.org), by JetBrains | Included in the APK | Apache 2.0 |

The Apache 2.0 text is in [`app/src/depth/assets/depth-LICENSE-Apache-2.0.txt`](app/src/depth/assets/depth-LICENSE-Apache-2.0.txt).

Huawei, EMUI, Honor, MagicOS and Android are trademarks of their owners. They are mentioned only to describe compatibility.
