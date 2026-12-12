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
