cmake_minimum_required(VERSION 3.22.1)
project(mixdeck_audio LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(SOUNDSTRETCH OFF CACHE BOOL "" FORCE)
set(SOUNDTOUCH_DLL OFF CACHE BOOL "" FORCE)
set(INTEGER_SAMPLES OFF CACHE BOOL "" FORCE)
set(OPENMP OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
add_subdirectory(third_party/soundtouch)

add_subdirectory(third_party/oboe)

add_library(mixdeck_audio SHARED
    pcm_mmap_source.cpp
    deck_engine.cpp
    audio_engine.cpp
    jni_bridge.cpp
)

target_compile_definitions(mixdeck_audio PRIVATE SOUNDTOUCH_FLOAT_SAMPLES)
target_include_directories(mixdeck_audio PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${CMAKE_CURRENT_SOURCE_DIR}/third_party/soundtouch/include
)
target_link_libraries(mixdeck_audio PRIVATE
    SoundTouch
    oboe
    log
    android
)
target_link_options(mixdeck_audio PRIVATE "-Wl,-z,max-page-size=16384")
