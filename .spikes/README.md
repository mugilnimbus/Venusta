# Spikes

A spike is a small, time-boxed experiment that proves a design choice before it is built. Each spike has a folder here and a row below.

| Spike | Question | Result | Decision |
|---|---|---|---|
| [keystore-timing](keystore-timing/README.md) | How long does one row decrypt take with the Keystore key per row? | 12.5 ms per row with the Keystore key, 0.015 ms with a software data key | Ledger rows use a data key wrapped by the Keystore key (ADR 0010, Storage) |
| [tool-definitions](tool-definitions/README.md) | Does standard native tool calling work through the server with Gemma 4? | Server done | ADR 0012 |

Nimbus AI records its spikes in [its own repository](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime/blob/main/docs/project/SPIKES.md).
