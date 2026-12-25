# Showcase automation

The Python clients drive an already running Android emulator or iOS Simulator
session using the same [ui-test-actions v5.9.0](https://github.com/ui-test-actions/ui-test-actions/releases/tag/v5.9.0)
commit as its server, `08b217d7d09cf1504d99a7dc920212b2a0a669c5`. Both apps use
`io.github.nativra.sample`. The shared Xcode scheme and
framework are named `Nativra`.

Use a session configured by the runner operator for this sample build. The
existing `build-native-libs.yml` automation profiles run standalone journeys with
their own pins. The migration and qualification matrix is in the
[port record](../../docs/development/showcase-port-20261202.md).

## Drive a session

Set `UITA_CLIENT` to the pinned SDK checkout, `SHOWCASE_CONNECTION` to the
runner's connection JSON and `SHOWCASE_TOKEN_FILE` to the private token file.
Keep these files outside the repository. Pass `--access-file` when the session
operator supplies a private access file. Use a unique `SHOWCASE_OUTPUT`
directory for each run and attempt. Seed the renamed synthetic fixtures in
[fixtures](../fixtures) when testing the document or image picker.

```sh
python3 -B showcase/automation/check_dispatch.py --client-dir "$UITA_CLIENT"

python3 -B showcase/automation/smoke.py \
  --client-dir "$UITA_CLIENT" --connection "$SHOWCASE_CONNECTION" \
  --token-file "$SHOWCASE_TOKEN_FILE" --platform android \
  --output "$SHOWCASE_OUTPUT/smoke"

python3 -B showcase/automation/tour.py \
  --client-dir "$UITA_CLIENT" --connection "$SHOWCASE_CONNECTION" \
  --token-file "$SHOWCASE_TOKEN_FILE" --platform android \
  --device api35-phone --output-root "$SHOWCASE_OUTPUT"

python3 -B showcase/automation/functional.py \
  --client-dir "$UITA_CLIENT" --connection "$SHOWCASE_CONNECTION" \
  --token-file "$SHOWCASE_TOKEN_FILE" --platform android \
  --device api35-phone --output-root "$SHOWCASE_OUTPUT"
```

Use `api35-tablet` for Android tablets. Use `iphone-simulator` or
`ipad-simulator` with `--platform ios`. List suite groups without a connection
using `python3 -B showcase/automation/functional.py --list-groups`. Append
`--group system` to the functional command to run just that group, or use
`--flows permission-camera,file-saver` to select specific flows. The old
`--only` flag is an alias for `--flows`. With both selectors, the named flows
must belong to the selected group. Selection follows suite order.

Permission flows on Android clear the disposable Showcase app's state before
launch, so grants and denial flags from earlier flows cannot affect the checks.
The seeded files stay in shared storage.

The runner checkpoints each completed flow in `functional-<device>.json`.
Exit code 0 means all selected applicable flows passed. Exit code 1 means at
least one selected flow failed or was blocked. On a closed session or HTTP 530,
the runner exits 2 and reports which flow to resume. Run the same selection
with `--resume-from <flow>` to continue from that flow, inclusive. Use a fresh
output directory for a new session and keep the old checkpoint with its own
capture paths. Group invocations using the same session and output directory
merge their completed flow results. The workflow accepts 1–60 session minutes
counted after readiness.

Use `record.py` for reviewed captures and `record_functional.py` for reviewed
assertions. Both take the platform, hosted run, attempt and job. Record each
session's output with the matching run metadata.

## Desktop and Browser verification

Run `python3 -B showcase/automation/desktop.py` on a hosted Linux, macOS or
Windows runner with JDK 17 and the repository build prerequisites. The runner
uses the pinned Gradle wrapper, selects the existing Showcase UI test class
and requires a fresh JUnit report with both executed tests. It uses Xvfb on
Linux when `DISPLAY` is unset. The tests exercise Home search and navigation
to Known Limitations, and progress-dialog presentation and dismissal.

On a hosted runner, build both web distributions with the pinned wrapper and
install Python Playwright in a disposable environment. Install its Chromium
browser or pass `--chromium /path/to/chromium` for an existing browser.

```sh
./gradlew :sample:web-js:jsBrowserDistribution :sample:web-wasm:wasmJsBrowserDistribution
python3 -B showcase/automation/browser.py \
  --js sample/web-js/build/dist/js/productionExecutable \
  --wasm sample/web-wasm/build/dist/wasmJs/productionExecutable \
  --output "$SHOWCASE_OUTPUT/browser"
```

The browser runner serves the two distributions on separate loopback origins.
It uses the bounds from Compose's screen-reader DOM for real pointer clicks on
the canvas. Each target must open Adaptive Buttons from Home and update the
counter twice. Keep the per-target PNG and console verdict with the run.

## Validate the contract

```sh
python3 -B showcase/generate_coverage.py
python3 -B showcase/audit_public_api.py
python3 -B showcase/automation/check_flows.py
python3 -B showcase/automation/check_coverage.py
python3 -B -m unittest discover -s showcase
```

The coverage generator preserves recorded evidence and the API auditor writes a
source inventory. Review the underlying declaration for Kotlin visibility and
target-specific behavior.
