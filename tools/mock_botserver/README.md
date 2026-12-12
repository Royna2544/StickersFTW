# StickersFTW_BotServer import mock

The mock serves the BotServer v1 read routes used by Android’s **My Server**
mode. Its four static WebPs exercise Android’s actual download, decode and
conversion paths. It runs on loopback, needs no token and never contacts
Telegram. Publishing and deleting remote sets are outside its scope.

Run `python3 tools/mock_botserver/server.py` from the project root with
Python 3.10 or newer. The default host endpoint is `http://127.0.0.1:8080`.
For a manual AVD session, use `adb -e reverse tcp:18080 tcp:8080` and set
**Server URL** to `http://127.0.0.1:18080`. Use `--port` to change the host
port and adjust the mapping accordingly. The mock identifies itself as `mock_ftw_bot` and reports a started
chat only for user ID `12345`.

| Import name | Preview | Full downloads |
| --- | --- | --- |
| `MockPack` | Mock Pack, 3 stickers | All succeed |
| `BrokenPack` | Broken Pack, 3 stickers | All return 404 |
| `PartialPack` | Partial Pack, 4 stickers | Fourth returns 404 |
| `ShortPack` | Short Pack, 3 stickers | Third returns 404 |

Thumbnails remain available for every listed sticker. Unknown names return
a 404 JSON error. The mock accepts both values of `?force` and has no cache.

## Controlling a test

The following routes accept an empty POST. State is shared across clients.

| Route | Effect |
| --- | --- |
| `/_mock/reset` | Restore the initial packs, release requests and clear holds |
| `/_mock/update` | Add a fourth sticker to MockPack once |
| `/_mock/hold-preview` | Pause the next known set metadata response |
| `/_mock/hold` | Pause the next full sticker response |
| `/_mock/release` | Release requests and clear holds |

GET `/_mock/state` exposes `waitingPreview` and `waitingDownload`. Each
becomes true when its request arrives. Later requests can finish first.
A held response retains its original pack snapshot and sends a byte every
three seconds to avoid a client read timeout. It resumes after at most 90 seconds.

The HTTP contract tests run with `python3 -B tools/mock_botserver/test_server.py`
on an ephemeral port, independent of any AVD session.

## Android regression run

With a booted, disposable Android Studio emulator, an empty pack list and
port 8080 free, `tools/mock_botserver/run_avd.sh` builds and installs the two
debug APKs, starts the server, forwards device port 18080 with `adb reverse`
and runs the selected Android tests. It removes its mapping on exit and
refuses to replace an existing one. The script
targets an emulator only. Set `ANDROID_SERIAL` if several emulators are running.
The mock-backed classes require the instrumentation argument
`mockBotServer=true` and are skipped by ordinary connected test runs.
The test grants notification permission on Android 13 and later. Results are
written to `app/build/mock-avd-results.txt`.

The flow test changes the input during a held preview, imports a Telegram URL,
backgrounds the operation, returns through the launcher, checks both pack
screens, then reviews and applies a fourth sticker. Separate tests cover
download losses, failed overwrites, notification taps, progress,
and created-pack badges. The production server and Telegram are never needed.
