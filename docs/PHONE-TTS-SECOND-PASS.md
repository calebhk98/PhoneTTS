# PhoneTTS second implementation pass

The baseline is main at `a85c4d2` (PR #194). The repository contains the previous implementation report and its grouped 179-ID traceability table in [the first-pass audit](PHONE-TTS-UX-AUDIT.md). The follow-up brief was supplied in chat. A standalone copy of the original audit specification and its full Appendix A definitions were unavailable. The [application specification](SPEC.md) and source informed this review, with the prior table and the follow-up brief providing the issue-by-issue scope.

## Independent review

| Area | Findings |
| --- | --- |
| Benchmark identity and units | The standardized writer, Stats, picker, comparison estimate and Downloaded used the versioned installation key. Android generation throughput and RTF are reciprocal measurements. Earlier engine-wide records cannot identify which Piper variant produced a sample. The previous pass preserved those records. |
| Fast filter | The picker cached performance against the model list. Benchmark writes left that list unchanged, so completion, failure and a later successful retry could leave a displayed picker stale. A legacy-only install legitimately had no eligible RTF values. The generic empty state covered both situations. |
| Tournament setup | The old sheet only changed its local selection set until the separate Add action. Closing the picker discarded the set. The start control could also scroll below a large roster. Source confirms those paths. The original handset's exact sequence and data were unavailable. |
| Blinding and playback | The active card uses anonymous slots. The tournament controller lets either ready sample play, cancels the old audition when switching, and invalidates its playback callbacks when voting or seeking. Foreground and look-ahead generation share a serialized engine path. |
| Home and Library | Home's import button previously conveyed its purpose through its spoken label and icon. The pass adds a visible Import label. Library's saved resume position is a sentence index. The first-pass row supplied a resume action and left overall document progress unspecified. |
| Favorites and previews | Home exposes independent row actions for preview and favoriting. Preview synthesizes the requested model and voice without committing it as the active reader voice. Tournament's Favorites filter reads the same saved voice IDs. |
| Settings audio | Settings previously shared the reader's post-processing controls. Voice synthesis parameters and sample preview were only exposed from Home. |
| Layout and navigation | The shared screen header places the hamburger on the leading edge. That confirms placement in screens using it. Overall hierarchy still varies between screens and needs individual verification. |

## REG-01 and REG-02

| Regression | Reproduction and root cause | Correction and evidence |
| --- | --- | --- |
| REG-01 | On an installation with only engine-level samples, open Home or Tournament and turn on RTF < 1. That history cannot establish current per-model eligibility. With the old memoization, recording a current result while the picker was open also left the roster unchanged until recomposition with a new model list or reopen. | [BenchmarkHistory](../core/src/main/kotlin/com/phonetts/core/metrics/BenchmarkHistory.kt) publishes writes. The [shared picker](../app/src/main/kotlin/com/phonetts/app/ui/pickers/ModelVoicePickers.kt) distinguishes older data, absent tests, latest failures, measured slow models, and additional filters excluding matches. Open Benchmarks offers untested, failed-only, individually selected, and full runs. The Compose workflow registers models sharing an engine and weight filename, persists RTF 0.25, checks the open UI, reloads the same preferences, tests 1.00 and 1.01, records a failure, and restores eligibility with a new RTF 0.99. |
| REG-02 | In Tournament, open Choose voices, tap two rows, then close the sheet. Those selections were stored in the sheet until Add selected. The previous source wired Add to the controller, so the evidence does not establish a failure when that action successfully ran on the original handset. | [CompareScreen](../app/src/main/kotlin/com/phonetts/app/compare/CompareScreen.kt) and [TournamentController](../app/src/main/kotlin/com/phonetts/app/compare/TournamentController.kt) use the same committed roster for checkmarks, setup counts, and startup. The Start action is docked and supplies a reason when blocked. The Compose regression chooses a fast voice and an untested voice, searches after a selection, reopens the sheet, verifies the roster, presses Start, and waits for the fake engine to reach judging. Controller tests exercise interruption, seeking, voting and a second run. |

## Data migration and scope

- The current RTF filter uses a successful standardized benchmark for a model's default voice. Other speakers appear with that model's explicitly labeled reference measurement. Tournament admission only requires an installed, selectable voice and valid sample text.
- A later failure hides a previous success from current eligibility. Both outcomes survive backup and the original success remains in Stats. An equal timestamp favors the failure. A later success re-enables the model.
- Bundle imports include a versioned fingerprint of relative file names, byte sizes and modification times. Replacing normal weights makes a new series. Renaming a display label leaves the series intact. Metadata-only fingerprints cannot detect edits that preserve all those attributes and do not observe raw filesystem changes until the catalog is refreshed. Reinstalling or moving a bundle can change its timestamps and require a new benchmark.
- Engine-level and pre-fingerprint samples remain in Stats and backups. For file-backed models, rerun older exact benchmarks because no previous asset fingerprint can establish whether the weights still match. Fileless engine descriptors retain the existing series scheme.
- Restore keys retain the original device label and model-series key. They do not compare runtimes or distinguish multiple phones with the identical platform-reported model name. A pre-update failure-only entry without an indexed success is still readable on its original device by exact key. New attempts index failures for export.
- The backup adds an optional failure field to schema version 1. An older version 1 file still reads. When restoring history over an already-known series, a local failure retains precedence until a newer success. Whole app-data and model-file backups use their existing separate flows.
- Library reading counts are additive metadata. Older visible rows calculate them on an I/O worker as needed. The reading position reports a synthesis chunk, which can be smaller than a linguistic sentence. The duration is an estimate at normal speed.

## Developer device checks

1. On the upgraded installation, open Home → Choose voice → **RTF < 1**. Older-only history should lead to **Open benchmarks**. Run **Benchmark untested** or **Choose models** for a subset. Return using the back arrow and confirm that a successful result strictly below 1 appears. Retest a failed model and inspect Stats for the earlier history.
2. From Voices → Compare → Tournament, select two distinct usable voices, including an untested voice or two speakers from one model. Close the sheet, check the count and Start button, and start. Change search or Favorites before starting and confirm hidden picks remain on the roster.
3. Play one ready blind clip, switch to the other within three seconds, return to the first, pause, restart or seek, then vote during playback. Confirm that audio never overlaps, look-ahead continues, and the next matchup remains blind.
4. Test a known favorite, an unresolved model and a failed benchmark. Compare the picker and Downloaded labels. In Home and Settings, adjust synthesis speed and pitch-preserving playback tempo, preview the current voice, and verify that only the intended output changes.
5. Open an existing library document, resume it, verify the saved position and estimated duration, then import another document. Test A/B swap after generating clips, and use a technical search term such as `lexicon.txt` in Help.


## Updated issue traceability

The first-pass table expands to 102 delivered, 62 partial and 15 open. This pass uses **Resolved**, **Partial**, **Open**, **Deferred** for optional enhancements and **Superseded**. Prior deliveries without a dedicated new test were reviewed against the available evidence. The table records source verification separately from new implementation and device testing. Where the original issue definition was unavailable, the first-pass description or follow-up acceptance criteria supply the scope.

| Result | Count |
| --- | ---: |
| Fully resolved | 125 |
| Partially resolved | 51 |
| Open | 1 |
| Deferred optional enhancements | 4 |
| Superseded | 0 |
| **Total** | **181** |

| Issue IDs | Result | Basis | Evidence or remaining limitation |
| --- | --- | --- | --- |
| BM-01, BM-02, BM-03, BM-06, BM-07, BM-08, BM-09, BM-10, BM-11 | Resolved | Previously inspected | Mobile result cards keep the model name with its metrics and show installation IDs for duplicate names. Details and errors are selectable, and timing separates elapsed time from the original estimate. |
| BM-05 | Resolved | Extended | Exact series, asset metadata, preserved historical rows, latest outcome and backup round trip. |
| BM-04, BM-14 | Partial | Extended | Phone-width labels and engine family wrap. Canonical naming for all unknown-source variants still depends on available repository data. |
| BM-12 | Resolved | New | Select installed models in the shared list or run untested, failed-only, all, or individual retests. |
| BM-13 | Resolved | New | Results show the descriptor's engine identifier and disambiguate colliding model labels. |
| BM-15 | Deferred | Optional | A separate chart would duplicate current RTF/throughput cards. An accessible real-time reference chart remains possible. |
| BM-16 | Resolved | New | Speed trend is reachable above the result list. |
| HM-01 | Resolved | Previously inspected | The reader retrieves the saved document title when available. The import action has a spoken label. |
| HM-02 | Resolved | New | Home has a visible Import action and the same Home title as its navigation destination. |
| HM-03 | Partial | Extended | Unsaved text is labeled. Editing a saved document creates different content identity. No persistent draft-to-source association exists. |
| HM-04, HM-05, HM-06, HM-08 | Partial | Existing partial | The reader exposes its title and audio settings and keeps import and edit visible. A full dirty-state indicator, contextual cursor guidance and complete action regrouping remain open. |
| HM-07 | Resolved | New | Home has a visible Import action and the same Home title as its navigation destination. |
| VS-01, VS-02, VS-04, VS-08, VS-10, VS-12 | Resolved | Previously inspected | The full-height shared voice sheet has a single searchable list, inline Home previews, independent selection and favorite indicators, and a strict measured RTF filter with bulk selection in tournament setup. |
| VS-03 | Partial | Existing verified | Home's embedded previews preserve the active reading selection. A/B and tournament audition generated clips rather than providing pre-selection previews in their sheets. |
| VS-13 | Resolved | Extended | Reactive current measurement filter, strict RTF threshold, recovery and open-picker integration regression. |
| VS-05, VS-07 | Partial | Extended | Configurable shared picker now serves Home, A/B, Tournament and Benchmarks. Mix retains separate selectors. Sticky engine grouping remains absent. |
| VS-06, VS-14 | Partial | Extended | Download inventory identifies unresolved and explicitly unsupported records. Picker status is standardized benchmark evidence. System providers lack a generic storage capability, and ordinary generation success is not persisted as unified status. |
| VS-11 | Partial | Existing verified | Shared picker identifies colliding variants by installation ID. Separate engine-family and source metadata are not presented consistently in every selected summary. |
| VS-09 | Partial | Extended | Configurable shared picker now serves Home, A/B, Tournament and Benchmarks. Mix retains separate selectors. Sticky engine grouping remains absent. |
| PB-03, PB-04, PB-09 | Resolved | Previously inspected | Sentence navigation and highlighting use the existing reader transport. Audio settings now include both speed mechanisms and processing. |
| PB-01, PB-05, PB-07 | Resolved | New | Elapsed and final total appear when the duration is known. Audio controls identify synthesis and playback ranges. Generate without playing is explicit. |
| PB-02, PB-06, PB-08, PB-10 | Partial | Extended | The existing transport and sleep timer remain. Playback options provides timer access. A direct timer shortcut, explicit buffering state and full synthesis-chunk terminology remain open. |
| NV-02, NV-05 | Resolved | Previously inspected | Secondary destinations remain reachable through Settings and the drawer. The hamburger appears in the leading position in each shared header. |
| NV-01 | Partial | Existing partial | The existing bottom bar and drawer remain available, including their duplicate primary destinations. Broader title and drawer presentation changes remain open. |
| NV-03, NV-04 | Partial | Extended | Home title and return-to-source Benchmark navigation now match their destinations. Drawer hierarchy still repeats primary destinations. |
| LB-02 | Resolved | New | Estimated listening time, visible saved chunk progress, explicit already-saved behavior, and a shortest-first sort. |
| LB-03, LB-04, LB-08, LB-09, LB-10 | Resolved | Previously inspected | Library rows show the current document, a saved date, a one-tap resume action and direct access to existing bookmarks. Titles wrap. |
| LB-05 | Resolved | New | Estimated listening time, visible saved chunk progress, explicit already-saved behavior, and a shortest-first sort. |
| LB-11, LB-13 | Partial | Extended | Sort choice is shown in the button and saved dates are labeled. Per-row last-read timestamps remain unavailable. |
| LB-01, LB-12 | Resolved | New | Estimated listening time, visible saved chunk progress, explicit already-saved behavior, and a shortest-first sort. |
| LB-06, LB-07 | Deferred | Optional | Bulk deletion needs coordinated resume/bookmark impact handling. Collections need durable membership and backup changes. |
| VB-01, VB-02, VB-03, VB-04, VB-05, VB-06, VB-07, VB-08, VB-09, VB-11, VB-12 | Resolved | Previously inspected | Use the visible catalog switcher, searchable language menu and compact filter sheet. Hugging Face identifies repository ownership, distinguishes repository size from download size and labels Android format detection as preliminary. |
| VB-10 | Partial | Existing partial | Estimated catalog throughput uses explicit units and remains separate from measured installed-model RTF. A dedicated include-unknown toggle remains open. |
| DG-01, DG-02, DG-04 | Resolved | Previously inspected | The searchable download log separates transfer failures from downloads requiring an engine and expands technical details on demand. |
| DG-03 | Resolved | New | Expanded diagnostics can resume a live failed request, return to a repository search, or open Downloaded. |
| DL-01, DL-06, DL-08, DL-09, DL-11, DL-12 | Resolved | Previously inspected | Disk and RAM have separately labeled values. Storage and advanced filters open in bounded sheets. Inventory filters expose current benchmark and resolution status. |
| DL-02, DL-03, DL-04, DL-05, DL-10 | Partial | Extended | Download inventory identifies unresolved and explicitly unsupported records. Picker status is standardized benchmark evidence. System providers lack a generic storage capability, and ordinary generation success is not persisted as unified status. |
| DL-07 | Resolved | Extended | Separate app-data and model-file backups are labeled and Settings names the model-file location. |
| MX-01, MX-02, MX-03, MX-05 | Resolved | Previously inspected | Mix shows labeled endpoints, can play either source or the blend, accepts custom preview text and identifies where a saved mix appears. |
| MX-04 | Partial | Existing verified | Shared picker identifies colliding variants by installation ID. Separate engine-family and source metadata are not presented consistently in every selected summary. |
| AB-02 | Resolved | Previously inspected | A/B uses shared searchable model and voice controls and either generated side can play independently. |
| AB-01, AB-03 | Resolved | New | One model+voice interaction, two-clip listening workload, and swap preserving existing cached clips. |
| AB-04, AB-05 | Resolved | New | One model+voice interaction, two-clip listening workload, and swap preserving existing cached clips. |
| TR-01, TR-02, TR-03, TR-04, TR-05 | Resolved | Extended | Committed picks, search-stable roster, bulk selection, explicit startup criteria and successful startup through Compose. |
| TR-07, TR-08, TR-10, TR-11, TR-12, TR-14 | Resolved | Previously inspected | Tournament setup supports search, multi-select and measured RTF bulk selection. Judging has separate progress, anonymous controls and interruptible audio. Results identify the winner, document elimination ordering and can apply a voice to Home. |
| TR-15, TR-16, TR-17, TR-18 | Resolved | Previously verified | Controller and Compose coverage for startup, interruptible cached playback, voting, generation state and bracket size. Hardware timing stays in the device checklist. |
| TR-06 | Partial | Extended | The picker searches language labels. Generation handles failures individually. There is no mixed-language sample validator. |
| TR-09 | Resolved | Extended | Flag action identifies the model-level scope and results explain the review and deletion consequences. |
| TR-13 | Deferred | Optional | Crash-safe pause/resume needs durable bracket and vote state plus cache ownership and recovery policy. |
| ST-02, ST-03, ST-09 | Resolved | Previously inspected | Reader audio settings provide both speed mechanisms, scoped processing controls, a short preview and processing reset. |
| ST-01 | Partial | Extended | Audio and backup settings are grouped and automation help is linked. About and advanced navigation still use their existing grouping. |
| ST-04 | Resolved | Extended | Separate app-data and model-file backups are labeled and Settings names the model-file location. |
| ST-05, ST-08 | Partial | Existing partial | Audio settings are shared and model-file tools have a dedicated sheet. Application data and model-file backup paths remain in their existing destinations. Further Settings and support consolidation remains open. |
| ST-06, ST-07 | Resolved | New | Inline reading text-size preview and direct link to automation setup instructions. |
| SS-02, SS-04, SS-05, SS-07, SS-09, SS-10, SS-11 | Resolved | Previously inspected | Stats uses localized counts, a searchable model inventory, exact attributed benchmark histories, measured throughput, successful sample timestamps and a marker for a later failed attempt. |
| SS-06 | Resolved | Extended | Exact series, asset metadata, preserved historical rows, latest outcome and backup round trip. |
| SS-01, SS-08 | Partial | Existing partial | Counters and download outcomes are labeled. Browse and Stats read the same download diagnostics store, with different summary scopes. No original user log was available to verify the reported counts. |
| SS-03 | Resolved | New | Most-played model rows show their share of recorded plays alongside the count. |
| SS-12 | Open | Reviewed | Favorites and flags remain visible totals. Opening a route with a preselected inventory filter needs a destination argument and filtered navigation tests. |
| HP-01, HP-02, HP-04, HP-05, HP-08, HP-10, HP-12, HP-13 | Resolved | Previously inspected | Help has expandable topics, direct Browse and Downloads actions, a prominent error log and tutorial, and qualified runtime compatibility guidance. |
| HP-06, HP-07, HP-11 | Partial | Existing partial | Runtime caveats and targeted troubleshooting are documented. Engine-provided import metadata, uniformly formatted file lists and per-error contextual routing remain open. |
| HP-09 | Resolved | New | Full-text search over Help articles and structured required file descriptions per listed import. |
| HP-03 | Resolved | New | Full-text search over Help articles and structured required file descriptions per listed import. |
| AU-01, AU-02, AU-03, AU-04 | Resolved | Extended | Both screens render the same synthesis, preview, pitch-preserving playback and export processing component. |
| GL-04 | Partial | Reassessed | The leading header and major workflow controls were checked. The full app still mixes several information hierarchies. |
| GL-06, GL-08, GL-09, GL-13, GL-16, GL-17, GL-19 | Resolved | Previously inspected | New layouts progressively expose technical details, isolate catalog controls, and present workflow-appropriate progress and follow-up actions. |
| GL-01, GL-02, GL-05, GL-07, GL-10, GL-11, GL-12, GL-14, GL-15, GL-18 | Partial | Extended | Shared selectors, filtering and operation statuses cover the changed workflows. Mix, Browse, exports and other operations retain some screen-specific controls and semantics. |
| GL-03 | Partial | Existing partial | The release shares picker and sheet components in key workflows. Full component consolidation, accessibility device checks, status taxonomy and uniform progress across every operation remain open. |
| REG-01 | Resolved | New | Repository-to-picker integration, migration recovery and targeted benchmark runs. |
| REG-02 | Resolved | New | Picker callbacks mutate the canonical roster and a valid selection reaches judging. |

## Remaining engineering boundaries

- The runtime catalog distinguishes resolved models from specific import problems such as missing companions or unsupported architecture. Ordinary playback failures can be document- or language-specific. A durable cross-workflow generation-status model needs to carry that context before those failures can be used as a general compatibility filter.
- The tournament keeps an in-memory run across navigation. Process recovery needs a durable bracket format, sample-cache ownership, and a strategy for resuming an interrupted engine operation. The developer checklist covers device timing, generation look-ahead and variant compatibility.
- Installed byte totals use the model inventory. System TTS providers manage downloads separately and do not expose a uniform Android byte-count API. A new provider contract would be required for a trustworthy separate inventory and storage totals.
- Shared picker and progress patterns cover the changed entry points. Mix requires continuous blend-capable speaker vectors, Browse starts with repository-level candidates, and export and backup count different units. Further consolidation needs a common contract for those inputs and honest, operation-specific progress.
- Per-document last-read dates and collections need durable metadata and restore semantics. Existing bookmarks and resume positions remain in their original stores.

## Verification

| Check | Passed | Failed | Skipped |
| --- | ---: | ---: | ---: |
| GitHub debug APK | Built, signature verified | 0 | 0 |
| Play debug APK | Built, signature verified | 0 | 0 |
| GitHub debug unit tests | 126 | 0 | 0 |
| Play debug unit tests | 126 | 0 | 0 |
| Core tests | 907 | 0 | 0 |
| Integration tests | 6 | 0 | 7 |
| ktlint, Detekt and Git whitespace | Passed | 0 | 0 |

The verification command ran both Android debug assemblies, both unit-test flavors, `:core:test`, `:integration:test`, `ktlintCheck` and `detekt` using Java 17. Counts come from the Gradle test XML. No handset or emulator was used. Seven opt-in integrations were skipped because the required real-model fixtures and native runtimes were unavailable. They cover CosyVoice, VoXtream3, Supertonic, Piper, MeloTTS, Kokoro and KittenTTS.

The new tests cover the real preferences-to-picker and picker-to-judging flows, favorites and bulk selection across filters, duplicate display names and multi-speaker entries, replaced file identity, and backup/restore of latest failures. Existing controller tests cover interruption, pause, seek, voting during playback, caching, stale callbacks and a second tournament. Existing Home tests cover opening the shared picker during an IME resize.

The full run exposed Browse test coroutines still returning to a dispatcher after test teardown. The fixture now clears its ViewModel and joins its jobs before resetting the main dispatcher. It also supplies actual repository metadata and asserts the injected preference read was reached, so the fail-closed test exercises the current identity lookup. All four tests in that class were rerun successfully in each flavor after this test-only fix.
