cmake_minimum_required(VERSION 3.22.1)
project(llama_jni CXX)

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
file(GLOB MTMD_MODEL_SRCS ${CMAKE_CURRENT_SOURCE_DIR}/mtmd/models/*.cpp)
add_library(mtmd STATIC
    ${CMAKE_CURRENT_SOURCE_DIR}/mtmd/mtmd.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/mtmd/mtmd-audio.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/mtmd/mtmd-image.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/mtmd/mtmd-helper.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/mtmd/clip.cpp
    ${MTMD_MODEL_SRCS}
)
target_include_directories(mtmd PUBLIC
    ${CMAKE_CURRENT_SOURCE_DIR}/mtmd
    ${CMAKE_CURRENT_SOURCE_DIR}/include
    ${CMAKE_CURRENT_SOURCE_DIR}/vendor
)
# clip runs on CPU here; keep it optimized even in debug builds.
target_compile_options(mtmd PRIVATE -O3 -fexceptions)
set_target_properties(mtmd PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_link_libraries(mtmd PUBLIC llama ggml ggml-base)

add_library(llama_jni SHARED llama_jni.cpp idle_memory.cpp)

target_include_directories(llama_jni PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/include
    ${CMAKE_CURRENT_SOURCE_DIR}/mtmd
)

find_library(log-lib log)
target_link_libraries(llama_jni mtmd llama ggml ggml-base ${log-lib} android)
