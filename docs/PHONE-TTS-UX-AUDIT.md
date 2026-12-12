# PhoneTTS UI and functional audit

## Implemented changes

- Benchmark results use a phone-width layout with distinct RTF and throughput, outcome filtering, technical details, and individual or failed-only retests. The run retains its original estimate and displays actual elapsed time.
- The Home voice picker and tournament roster share a searchable sheet. The tournament supports filtered bulk selection, estimated setup workload, separate judging and preparation counts, and anonymous clips with a shared player, pause, restart and seeking. A/B auditions either cached clip. Mix previews the blend and both source voices.
- The reader brings synthesis speed, pitch-preserving playback tempo, export cleanup and EQ into one audio sheet. It shows a saved document name where available. The Library provides a direct resume action and bookmark access.
- Voices separates the Hugging Face, Recommended and Piper catalogs. Downloaded has benchmark status filters, and both Browse and Downloaded use bounded filter sheets. The download log has search and expandable entries.
- Navigation keeps the hamburger at the leading edge. Stats labels counters and measurement scope, and Help links to the relevant voice workflows.

## Confirmed defects

- The benchmark writer keyed samples by engine and device. Stats then chose one installed model label per engine. That path mixed distinct model variants and could label all Piper measurements with one variant's name. Downloaded and Hugging Face speed consumers also used that engine-level history. All those consumers now require appropriately attributed data.
- Tournament preparation previously awaited each automatic clip's complete playback before enabling a normal vote. Preparation and playback now run independently. Playing another ready clip cancels the previous audition, and a vote can advance the match while playback is active.

## Unconfirmed cases

The source explains how the screenshot could show an RTF of 0.29 and 50 Piper samples under the failing Mera variant, but the original on-device record set was unavailable. The attribution of that specific historical record and the cause of the MMS Arabic failure remain unverified. The Browse and Stats diagnostic readers share a durable log. The original device's counts could not be recreated from source alone.

## Existing functionality retained

Tournament look-ahead, bounded caching, byes, technical disqualifications and result export already existed. The reader already tracked sentence position, highlighted current text, and supported resume, bookmarks, native synthesis parameters, audio export and a sleep timer. Model imports already used a fail-closed resolver and an optional manual engine assignment. Model file backup and full app-data backup use different existing paths.

## Data preservation and measurement context

Successful standardized benchmarks now use a versioned series key built from the installation ID, engine, repository and revision where known, variant, selected asset names, default speaker, sample rate and inference defaults. Renaming a display label does not change that key. Ordinary playback, A/B and tournament generation continue to use their own measurements. The series still carries device name and time via the existing benchmark record format.

Legacy benchmark entries remain in the same store and backup format, and Stats labels them as legacy engine history. No attempt was made to distribute their samples among models. A newer failed standardized benchmark suppresses that series from the fast filter while the earlier successes remain visible. Latest failure timestamps are per-installation preferences. Successful series and legacy series are included in the existing history backup. The separate latest-failure markers remain local to the device.

Favorites, blended voices, document text, bookmark IDs, resume positions and existing storage locations use their existing stores. Stable installed IDs distinguish current instances. A different set of local weights reinstalled under the same installation ID with identical file names and metadata is still indistinguishable without content hashing or a persistent installation identifier.

## Verification

Gradle verification ran with Java 17 and the Cloud Android SDK. The Android unit suites use Robolectric. This covered compact and landscape layout, navigation reachability, the voice picker under IME insets, library bookmark wiring, playback and operation cancellation.

| Check | Result |
| --- | --- |
| GitHub debug APK | Built |
| Play debug APK | Built |
| GitHub debug unit tests | 124 passed |
| Play debug unit tests | 124 passed |
| Core tests | 905 passed |
| Integration tests | 6 passed, 7 opt-in real-model cases skipped |
| ktlint and Detekt | Passed |

Added regressions cover installation, rename and revision benchmark identity, preservation of legacy history after a failure, strict eligibility at RTF 1, immediate sample switching, voting during playback, pause and seek, and round counts for 8, 32 and 57 entries. Existing cases cover stale playback callbacks, cancellation, cache reuse, and disqualification outcomes. The opt-in integrations require model bundles or native dependencies and were left disabled. Physical-device listening and manual Android screen review remain open.

## Remaining limitations

- No Android handset or emulator was attached to the Cloud workspace. AudioTrack timing, thermal effects, native model compatibility, and large live downloads remain device checks. Tournament seeks use buffered PCM positions rather than word alignment. Switching between clips resumes a cached position when one is available.
- Real-time eligibility uses a successful current standardized benchmark for the model's default voice. The picker labels the scope and excludes unknown and failed series. This measurement cannot predict model load or thermal behavior for another speaker or workload.
- Experimental installs and manual engine selection remain available. A recognized extension and a benchmark failure each represent separate facts. Permanent incompatibility requires evidence about the runtime or graph contract.
- The table records remaining design work explicitly. Optional charts, whole-tournament save and resume, comprehensive filter unification, and advanced library organization are deferred. They need additional UX or persistence work.

## Appendix A issue traceability

Delivered indicates a concrete change or existing behavior verified by inspection. Partial indicates an open acceptance criterion. Open indicates a pending follow-up.

| Issue IDs | Status | Evidence and remaining work |
| --- | --- | --- |
| BM-01, BM-02, BM-03, BM-05, BM-06, BM-07, BM-08, BM-09, BM-10, BM-11 | Delivered | Mobile result cards keep the model name with its metrics and show installation IDs for duplicate names. Details and errors are selectable, and timing separates elapsed time from the original estimate. |
| BM-04, BM-12, BM-14 | Partial | Names wrap and benchmark histories use exact series keys. Retest one result or all failures. An initial benchmark run still starts with the full catalog. |
| BM-13, BM-15, BM-16 | Open | Engine family badges, a real-time reference visualization, and relocating the optional trend section remain open. |
| HM-01, HM-02 | Delivered | The reader retrieves the saved document title when available. The import action has a spoken label. |
| HM-03, HM-04, HM-05, HM-06, HM-08 | Partial | The reader exposes its title and audio settings and keeps import and edit visible. A full dirty-state indicator, contextual cursor guidance and complete action regrouping remain open. |
| HM-07 | Open | The reader keeps the PhoneTTS app title. |
| VS-01, VS-02, VS-03, VS-04, VS-08, VS-10, VS-12, VS-13 | Delivered | The full-height shared voice sheet has a single searchable list, inline Home previews, independent selection and favorite indicators, and a strict measured RTF filter with bulk selection in tournament setup. |
| VS-05, VS-06, VS-07, VS-11, VS-14 | Partial | Rows show model, voice, language and current test state. The selector lists installed, resolved voices. Unresolved bundles and pre-download format hints are available in model management and Browse. |
| VS-09 | Open | The flat list carries the owning model on each row. Sticky engine grouping remains deferred. |
| PB-03, PB-04, PB-09 | Delivered | Sentence navigation and highlighting use the existing reader transport. Audio settings now include both speed mechanisms and processing. |
| PB-01, PB-02, PB-05, PB-06, PB-07, PB-08, PB-10 | Partial | The transport distinguishes preparation, generation ahead and playback, and preserves the sleep timer and estimated listening duration. Exact elapsed playback duration, clearer range labels, direct timer access and a segmentation audit remain open. |
| NV-02, NV-05 | Delivered | Secondary destinations remain reachable through Settings and the drawer. The hamburger appears in the leading position in each shared header. |
| NV-01, NV-03, NV-04 | Partial | The existing bottom bar and drawer remain available, including their duplicate primary destinations. Broader title and drawer presentation changes remain open. |
| LB-02, LB-03, LB-04, LB-08, LB-09, LB-10 | Delivered | Library rows show the current document, a saved date, a one-tap resume action and direct access to existing bookmarks. Titles wrap. |
| LB-05, LB-11, LB-13 | Partial | The existing content-derived document ID avoids duplicate saves of the same text. Explicit save semantics and clearer selected-sort and date labels can be improved. |
| LB-01, LB-06, LB-07, LB-12 | Open | Listening-duration estimates, bulk management, collections and additional sort orders remain open. |
| VB-01, VB-02, VB-03, VB-04, VB-05, VB-06, VB-07, VB-08, VB-09, VB-11, VB-12 | Delivered | Use the visible catalog switcher, searchable language menu and compact filter sheet. Hugging Face identifies repository ownership, distinguishes repository size from download size and labels Android format detection as preliminary. |
| VB-10 | Partial | Estimated catalog throughput uses explicit units and remains separate from measured installed-model RTF. A dedicated include-unknown toggle remains open. |
| DG-01, DG-02, DG-04 | Delivered | The searchable download log separates transfer failures from downloads requiring an engine and expands technical details on demand. |
| DG-03 | Partial | Browse offers resumable download recovery and Downloaded retains manual engine assignment. A resolution action attached to each diagnostic type remains open. |
| DL-01, DL-06, DL-08, DL-09, DL-11, DL-12 | Delivered | Disk and RAM have separately labeled values. Storage and advanced filters open in bounded sheets. Inventory filters expose current benchmark and resolution status. |
| DL-02, DL-03, DL-04, DL-05, DL-07, DL-10 | Partial | Unresolved downloads have status labels and a clearer bulk action. Existing storage migration and backup are retained. System engine accounting, uniform unresolved cards and filter input behavior need further work. |
| MX-01, MX-02, MX-03, MX-05 | Delivered | Mix shows labeled endpoints, can play either source or the blend, accepts custom preview text and identifies where a saved mix appears. |
| MX-04 | Partial | Searchable model options disambiguate matching display names with variant, repository or installation metadata when available. |
| AB-02 | Delivered | A/B uses shared searchable model and voice controls and either generated side can play independently. |
| AB-01, AB-03 | Partial | Selecting a model seeds its default voice. A distinct voice control remains available even when the voice list has a single entry. |
| AB-04, AB-05 | Open | An A/B setup duration estimate and swap action remain open. |
| TR-01, TR-02, TR-03, TR-04, TR-05, TR-07, TR-08, TR-10, TR-11, TR-12, TR-14, TR-15, TR-16, TR-17, TR-18 | Delivered | Tournament setup supports search, multi-select and measured RTF bulk selection. Judging has separate progress, anonymous controls and interruptible audio. Results identify the winner, document elimination ordering and can apply a voice to Home. |
| TR-06, TR-09, TR-13 | Partial | Search includes language, and test failures are visible. The existing flag applies to a model and deletion is confined to results. Cancel ends the run. Whole-tournament pause or crash recovery remains open. |
| ST-02, ST-03, ST-09 | Delivered | Reader audio settings provide both speed mechanisms, scoped processing controls, a short preview and processing reset. |
| ST-01, ST-04, ST-05, ST-08 | Partial | Audio settings are shared and model-file tools have a dedicated sheet. Application data and model-file backup paths remain in their existing destinations. Further Settings and support consolidation remains open. |
| ST-06, ST-07 | Open | Inline reading scale preview and a direct automation documentation action remain open. |
| SS-02, SS-04, SS-05, SS-06, SS-07, SS-09, SS-10, SS-11 | Delivered | Stats uses localized counts, a searchable model inventory, exact attributed benchmark histories, measured throughput, successful sample timestamps and a marker for a later failed attempt. |
| SS-01, SS-03, SS-08 | Partial | Counters and download outcomes are labeled. Browse and Stats read the same download diagnostics store, with different summary scopes. No original user log was available to verify the reported counts. |
| SS-12 | Open | Favorite and flagged totals do not open filtered inventories. |
| HP-01, HP-02, HP-04, HP-05, HP-08, HP-10, HP-12, HP-13 | Delivered | Help has expandable topics, direct Browse and Downloads actions, a prominent error log and tutorial, and qualified runtime compatibility guidance. |
| HP-06, HP-07, HP-09, HP-11 | Partial | Runtime caveats and targeted troubleshooting are documented. Engine-provided import metadata, uniformly formatted file lists and per-error contextual routing remain open. |
| HP-03 | Open | Full-text Help search remains open. |
| AU-01, AU-02, AU-03, AU-04 | Delivered | A shared reader audio sheet provides independent synthesis and playback speed, export processing, a scoped preview, and a reset of processing preferences. |
| GL-04, GL-06, GL-08, GL-09, GL-13, GL-16, GL-17, GL-19 | Delivered | New layouts progressively expose technical details, isolate catalog controls, and present workflow-appropriate progress and follow-up actions. |
| GL-01, GL-02, GL-03, GL-05, GL-07, GL-10, GL-11, GL-12, GL-14, GL-15, GL-18 | Partial | The release shares picker and sheet components in key workflows. Full component consolidation, accessibility device checks, status taxonomy and uniform progress across every operation remain open. |
