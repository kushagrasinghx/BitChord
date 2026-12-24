# Native build entry point for BitChord TV.
# Includes the shared native libraries under app/src/main/cpp unchanged and
# builds TV-only libac3enc.so when static FFmpeg prebuilts are present under
# tv/src/main/cpp/ac3enc/prebuilt/<abi>/.

cmake_minimum_required(VERSION 3.22.1)
project(bitchord_tv_native LANGUAGES C CXX)

add_subdirectory(
    "${CMAKE_CURRENT_SOURCE_DIR}/../../../../app/src/main/cpp"
    "${CMAKE_CURRENT_BINARY_DIR}/app_native"
)

if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/ac3enc/prebuilt/${ANDROID_ABI}/lib/libavcodec.a")
    add_library(ac3enc SHARED ac3enc_core.c ac3enc_jni.c)
    set(AC3_PREBUILT "${CMAKE_CURRENT_SOURCE_DIR}/ac3enc/prebuilt/${ANDROID_ABI}")
    target_include_directories(ac3enc PRIVATE "${AC3_PREBUILT}/include")
    target_link_directories(ac3enc PRIVATE "${AC3_PREBUILT}/lib")
    find_library(tv-log-lib log)
    target_link_libraries(ac3enc avfilter avcodec swresample avutil ${tv-log-lib} m)
    target_link_options(ac3enc PRIVATE "-Wl,-z,max-page-size=16384")
else()
    message(WARNING "ac3enc prebuilt libs missing for ${ANDROID_ABI} - run tools/build_ffmpeg_ac3_tv.sh; TV AC3 transcoding will be unavailable on this ABI")
endif()
