# Replay roadmap

Each milestone should pass host tests, phone and watch builds, and the relevant
device checks before promotion. Version numbers after 0.9.4 are provisional.

| Milestone | Scope | Validation |
| --- | --- | --- |
| 0.9.4 | Android 8 dispatch, watch command ordering, branch CI | Cold start on API 26/27, watch renewal during playback preparation |
| 0.9.5 | Build reproducibility, signing and documentation | Upgrade in place, verify both certificates and the update manifest |
| 0.9.6 | Catalog memory and load times | Compare heap and latency on the same large library, switch accounts and sources |
| 0.9.7 | English and Spanish resources | Check plurals, parameters and layout on phone, watch, widgets and Auto |
| 0.9.8 | Auto navigation, offline filters and voice search | DHU and vehicle reconnect tests |
| 0.9.9 | Watch feedback, reconnection and lyrics | Measure battery use and ambient transitions |
| 0.10.0 | Additional languages and offline collections | Test RTL, storage limits and missing files |
| 1.0 | Stable release | Upgrade, data retention and cross-device regression pass |

The Android Auto lyrics experiment stays on `experimental/android-auto-lyrics`.
Keep it out of signed nightly releases. Evaluate static text in DHU before
considering any vehicle use.
