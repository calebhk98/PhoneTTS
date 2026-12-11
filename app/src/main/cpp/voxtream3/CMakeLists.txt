cmake_minimum_required(VERSION 3.22)
project(phonetts_voxtream3 LANGUAGES C CXX)

set(LLAMA_SOURCE "${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp" CACHE PATH "Pinned llama.cpp checkout")
if(NOT EXISTS "${LLAMA_SOURCE}/include/llama.h")
    message(FATAL_ERROR "Run scripts/fetch-voxtream3-llama.sh before building VoXtream3")
endif()
set(BUILD_SHARED_LIBS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(LLAMA_BUILD_TESTS OFF)
set(LLAMA_BUILD_EXAMPLES OFF)
set(LLAMA_BUILD_TOOLS OFF)
set(LLAMA_BUILD_SERVER OFF)
set(LLAMA_BUILD_COMMON OFF)
set(GGML_NATIVE OFF)
set(GGML_OPENMP OFF)
set(GGML_CPU_KLEIDIAI OFF)

add_library(phonetts_voxtream3 SHARED llama_jni.cpp)
target_compile_features(phonetts_voxtream3 PRIVATE cxx_std_17)
if(TARGET ggml)
    # CosyVoice builds its own ggml revision. Keep the CMake targets and ELF symbols isolated.
    include(ExternalProject)
    set(LLAMA_BUILD "${CMAKE_CURRENT_BINARY_DIR}/isolated-llama")
    set(LLAMA_ARCHIVES
        "${LLAMA_BUILD}/src/libllama.a"
        "${LLAMA_BUILD}/ggml/src/libggml.a"
        "${LLAMA_BUILD}/ggml/src/libggml-cpu.a"
        "${LLAMA_BUILD}/ggml/src/libggml-base.a")
    ExternalProject_Add(voxtream_llama
        SOURCE_DIR "${LLAMA_SOURCE}"
        BINARY_DIR "${LLAMA_BUILD}"
        CMAKE_ARGS
            "-DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}"
            "-DCMAKE_BUILD_TYPE=${CMAKE_BUILD_TYPE}"
            "-DANDROID_ABI=${ANDROID_ABI}" "-DANDROID_PLATFORM=${ANDROID_PLATFORM}" "-DANDROID_STL=${ANDROID_STL}"
            -DCMAKE_POSITION_INDEPENDENT_CODE=ON -DBUILD_SHARED_LIBS=OFF
            -DLLAMA_BUILD_COMMON=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF
            -DLLAMA_BUILD_TOOLS=OFF -DLLAMA_BUILD_SERVER=OFF
            -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_CPU_KLEIDIAI=OFF
        BUILD_COMMAND "${CMAKE_COMMAND}" --build <BINARY_DIR> --target llama
        BUILD_BYPRODUCTS ${LLAMA_ARCHIVES}
        INSTALL_COMMAND "")
    add_dependencies(phonetts_voxtream3 voxtream_llama)
    target_include_directories(phonetts_voxtream3 PRIVATE "${LLAMA_SOURCE}/include" "${LLAMA_SOURCE}/ggml/include")
    target_link_libraries(phonetts_voxtream3 PRIVATE ${LLAMA_ARCHIVES} ${CMAKE_DL_LIBS})
else()
    add_subdirectory("${LLAMA_SOURCE}" llama-build EXCLUDE_FROM_ALL)
    target_link_libraries(phonetts_voxtream3 PRIVATE llama)
endif()
if(ANDROID)
    target_link_options(phonetts_voxtream3 PRIVATE "LINKER:-z,max-page-size=16384")
endif()
# Keep the llama/ggml implementation private when another TTS runtime links its own ggml.
if(ANDROID OR CMAKE_SYSTEM_NAME STREQUAL "Linux")
    target_link_options(phonetts_voxtream3 PRIVATE "LINKER:--exclude-libs,ALL")
endif()
if(NOT ANDROID)
    find_package(JNI REQUIRED)
    target_include_directories(phonetts_voxtream3 PRIVATE ${JNI_INCLUDE_DIRS})
endif()
