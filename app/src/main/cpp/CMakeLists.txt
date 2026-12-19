cmake_minimum_required(VERSION 3.22.1)
project(kugou_seamless LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    add_library(kugou_seamless SHARED
        arm64_hook.cpp
        seamless_engine.cpp
    )
    target_compile_definitions(kugou_seamless PRIVATE KUGOU_SEAMLESS_ARM64=1)
else()
    add_library(kugou_seamless SHARED
        seamless_stub.cpp
    )
    target_compile_definitions(kugou_seamless PRIVATE KUGOU_SEAMLESS_ARM64=0)
endif()

target_compile_options(kugou_seamless PRIVATE
    -O2
    -fvisibility=hidden
    -Wall
    -Wextra
    -Wno-unused-parameter
)

target_link_libraries(kugou_seamless
    log
    dl
)
