cmake_minimum_required(VERSION 3.22.1)
project(llama_jni C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Prebuilt llama.cpp + Hexagon libraries shipped in jniLibs/<abi>.
set(JNILIBS ${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI})

add_library(llama SHARED IMPORTED)
set_target_properties(llama PROPERTIES IMPORTED_LOCATION ${JNILIBS}/libllama.so)

add_library(ggml-base SHARED IMPORTED)
set_target_properties(ggml-base PROPERTIES IMPORTED_LOCATION ${JNILIBS}/libggml-base.so)

add_library(ggml SHARED IMPORTED)
set_target_properties(ggml PROPERTIES IMPORTED_LOCATION ${JNILIBS}/libggml.so)

# ------------------------------------------------------------------
# Multimodal (mtmd): vision + audio projector support for Gemma 4.
# Vendored from llama.cpp tools/mtmd — compiled against our prebuilt
# llama/ggml. Video support is left OFF (no ffmpeg/subprocess dep).
# ------------------------------------------------------------------
file(GLOB MTMD_SRCS
    ${CMAKE_CURRENT_SOURCE_DIR}/mtmd/*.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/mtmd/models/*.cpp
)
set(VENDOR ${CMAKE_CURRENT_SOURCE_DIR}/vendor)
set_source_files_properties(${VENDOR}/hash/sha1/sha1.c PROPERTIES LANGUAGE CXX)
add_library(mtmd STATIC
    ${MTMD_SRCS}
    ${VENDOR}/hash/hash.cpp
    ${VENDOR}/hash/xxhash/xxhash.c
    ${VENDOR}/hash/sha1/sha1.c
    ${VENDOR}/hash/sha256/sha256.c
    ${VENDOR}/wuffs/wuffs-image.c
    ${VENDOR}/wuffs/wuffs-v0.4-impl.c
)
target_include_directories(mtmd PRIVATE ${VENDOR}/hash)
target_include_directories(mtmd PUBLIC
    ${CMAKE_CURRENT_SOURCE_DIR}/mtmd
    ${CMAKE_CURRENT_SOURCE_DIR}/include
    ${CMAKE_CURRENT_SOURCE_DIR}/vendor
)
# clip runs on CPU here; keep it optimized even in debug builds.
target_compile_options(mtmd PRIVATE -O3 -fexceptions -fvisibility=hidden -ffunction-sections -fdata-sections)
set_target_properties(mtmd PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_link_libraries(mtmd PUBLIC llama ggml ggml-base)

file(GLOB CHAT_SRCS
    ${CMAKE_CURRENT_SOURCE_DIR}/common/*.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/common/jinja/*.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/common/parsers/*.cpp
)
add_library(chat STATIC ${CHAT_SRCS} chat_format.cpp)
target_include_directories(chat PUBLIC
    ${CMAKE_CURRENT_SOURCE_DIR}/common
    ${CMAKE_CURRENT_SOURCE_DIR}/include
    ${CMAKE_CURRENT_SOURCE_DIR}/vendor
)
target_compile_options(chat PRIVATE -Oz -g0 -fexceptions -frtti -fvisibility=hidden -ffunction-sections -fdata-sections)
set_target_properties(chat PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_link_libraries(chat PUBLIC llama ggml ggml-base)

add_library(llama_jni SHARED llama_jni.cpp idle_memory.cpp memory_speed.cpp)

target_include_directories(llama_jni PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/include
    ${CMAKE_CURRENT_SOURCE_DIR}/mtmd
)

find_library(log-lib log)
target_link_libraries(llama_jni chat mtmd llama ggml ggml-base ${log-lib} android)
target_link_options(llama_jni PRIVATE -Wl,-z,max-page-size=16384 -Wl,--gc-sections -Wl,--exclude-libs,ALL)

add_library(speech_jni SHARED speech_jni.cpp whisper/whisper.cpp whisper/aneforge/whisper-aneforge.cpp)
target_include_directories(speech_jni PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/include
    ${CMAKE_CURRENT_SOURCE_DIR}/whisper
)
target_compile_definitions(speech_jni PRIVATE WHISPER_VERSION="1.9.6")
target_compile_options(speech_jni PRIVATE -O3 -g0 -fexceptions -fvisibility=hidden -ffunction-sections -fdata-sections)
target_link_libraries(speech_jni ggml ggml-base ${log-lib})
target_link_options(speech_jni PRIVATE -Wl,-z,max-page-size=16384 -Wl,--gc-sections -Wl,--exclude-libs,ALL)
