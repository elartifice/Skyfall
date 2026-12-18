cmake_minimum_required(VERSION 3.22.1)
project(skyfall_llama)

if(NOT LLAMA_SRC)
    message(FATAL_ERROR "LLAMA_SRC must point at a llama.cpp checkout")
endif()

set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
if(ANDROID AND ANDROID_ABI STREQUAL "arm64-v8a")
    # Pixel 8 Tensor G3: dotprod and i8mm. Older cores without i8mm will not run this binary.
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+i8mm" CACHE STRING "" FORCE)
endif()

# Keep CPU kernels optimized when running real model tests on a debug APK.
add_compile_options("$<$<CONFIG:Debug>:-O3>")
add_subdirectory(${LLAMA_SRC} llama_build EXCLUDE_FROM_ALL)

add_library(skyfall_llama SHARED skyfall_llama.cpp)
find_library(ANDROID_LOG log)
target_link_libraries(skyfall_llama llama ${ANDROID_LOG})
target_compile_features(skyfall_llama PRIVATE cxx_std_17)
