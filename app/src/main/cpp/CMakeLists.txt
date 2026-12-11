# Top-level CMake for PhoneTTS's opt-in native JNI bridges,
# each built only when Gradle passes the matching define (see app/build.gradle.kts):
#
#   -DPHONETTS_BUILD_ESPEAK=ON     (from -PwithEspeak=true)     -> the espeak-ng phonemizer, below
#   -DPHONETTS_BUILD_COSYVOICE=ON  (from -PwithCosyVoice=true)  -> the CrispASR ggml CosyVoice3 TTS
#                                                                  bridge, in cosyvoice/CMakeLists.txt
#   -DPHONETTS_BUILD_VOXTREAM3=ON (from -PwithVoXtream3=true) -> the VoXtream3 llama.cpp bridge
#
# Native dependencies are fetched by scripts that pin their source revisions.
#
# --- espeak-ng phonemization JNI bridge (Blocker 1 — the shared text frontend for
#     Piper/KittenTTS/Kokoro, spec §5.2). See docs/espeak-ng-integration.md for the full story.
#
# espeak-ng's own source (GPLv3) is NOT vendored in this repo — it's a multi-hundred-MB tree with
# generated data files, and shipping it in git would fight the "weights/generated artifacts are
# never committed" rule (CLAUDE.md). Fetch it once, pinned to the exact tag this JNI wrapper was
# written against, with:
#
#   scripts/fetch-espeak-ng.sh
#
# which runs (documented here too, so the pin is visible without leaving this file):
#
#   git clone --branch 1.52.0 --depth 1 \
#       https://github.com/espeak-ng/espeak-ng.git \
#       app/src/main/cpp/espeak-ng
#
# GUARD: if that checkout is missing, this file still configures and links successfully — it
# produces a stub libphonetts_espeak.so whose JNI entry points return a clear "not built" error
# instead of failing the Gradle/CMake configure step (spec: fail closed, never a build break —
# rule 4's spirit applied to the build system, not just inspect()).
cmake_minimum_required(VERSION 3.22.1)
project(phonetts_native_jni CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(ESPEAK_SRC_DIR "${CMAKE_CURRENT_SOURCE_DIR}/espeak-ng")

if(PHONETTS_BUILD_ESPEAK)
add_library(phonetts_espeak SHARED espeak_jni.cpp)
target_link_libraries(phonetts_espeak PRIVATE log)

if(EXISTS "${ESPEAK_SRC_DIR}/CMakeLists.txt")
    message(STATUS "phonetts: espeak-ng source found at ${ESPEAK_SRC_DIR} -- building the real engine")

    # Android-recommended flags (docs/research/espeak-ng.md §2.4):
    #  - USE_ASYNC OFF: espeak-ng's async mode is pthread-based and meant for its own event-driven
    #    audio playback, which this wrapper never uses (phoneme-only, synchronous JNI calls,
    #    serialized on the Kotlin side by EspeakPhonemizer's single-threaded dispatcher). Avoids a
    #    class of Android-specific threading gotchas for no loss of functionality here.
    #  - USE_KLATT / USE_MBROLA OFF: alternate synthesis backends we never call (phonemes only,
    #    no audio out of espeak-ng itself) — smaller .so.
    #  - USE_LIBSONIC / USE_LIBPCAUDIO OFF: audio playback/speed-change helpers, unused for the
    #    same reason.
    set(USE_ASYNC OFF CACHE BOOL "" FORCE)
    set(USE_KLATT OFF CACHE BOOL "" FORCE)
    set(USE_MBROLA OFF CACHE BOOL "" FORCE)
    set(USE_LIBSONIC OFF CACHE BOOL "" FORCE)
    set(USE_LIBPCAUDIO OFF CACHE BOOL "" FORCE)
    set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)

    add_subdirectory(${ESPEAK_SRC_DIR} espeak-ng-build)

    # BUG FIX (found compiling with a real NDK + espeak-ng 1.52.0 checkout): upstream's
    # src/CMakeLists.txt does `target_link_libraries(espeak-ng PUBLIC espeak-include)`, where
    # espeak-include exposes BOTH `include` (the real espeak-ng/*.h public API -- what we actually
    # need) AND `include/compat` (libc portability shims for espeak-ng's OWN .c files only, e.g.
    # compat/wctype.h #include_next's the real <wctype.h> then adds `#include <ucd/ucd.h>`).
    # Because -I entries always win over the toolchain's own search paths, leaving `include/compat`
    # on phonetts_espeak's PUBLIC include path shadows the NDK libc++'s <wctype.h>/<cwctype> for
    # THIS translation unit too (it only needs <mutex>/<string> plus espeak-ng/speak_lib.h) --
    # breaking the build with "ucd/ucd.h file not found", since that header is never meant to be
    # visible outside espeak-ng's own build. Re-expose only the real public headers before linking.
    set_property(TARGET espeak-ng PROPERTY INTERFACE_LINK_LIBRARIES "")
    set_target_properties(espeak-ng PROPERTIES INTERFACE_INCLUDE_DIRECTORIES "${ESPEAK_SRC_DIR}/src/include")

    target_link_libraries(phonetts_espeak PRIVATE espeak-ng)
    target_compile_definitions(phonetts_espeak PRIVATE PHONETTS_HAVE_ESPEAK=1)
else()
    message(WARNING
        "phonetts: espeak-ng source NOT found at ${ESPEAK_SRC_DIR} -- building a STUB. "
        "Real phonemization will be unavailable at runtime; EspeakPhonemizer falls back to "
        "PassthroughPhonemizer and logs a warning. Run scripts/fetch-espeak-ng.sh to fix this.")
endif()
endif() # PHONETTS_BUILD_ESPEAK

# --- CosyVoice native ggml TTS JNI bridge (spec §5.3 second, non-ONNX runtime). Its own CMakeLists
#     builds CrispASR's cosyvoice3_tts (or a fail-closed stub). See docs/COSYVOICE2.md.
if(PHONETTS_BUILD_COSYVOICE)
    add_subdirectory(cosyvoice)
endif()

if(PHONETTS_BUILD_VOXTREAM3)
    add_subdirectory(voxtream3)
endif()
