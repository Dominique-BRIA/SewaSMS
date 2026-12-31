cmake_minimum_required(VERSION 3.22)
project(sewacodec C CXX)

if(NOT EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/aom/CMakeLists.txt")
  message(FATAL_ERROR "Lancez d'abord scripts/telecharger-aom.sh")
endif()

foreach(o ENABLE_TESTS ENABLE_TESTDATA ENABLE_EXAMPLES ENABLE_TOOLS ENABLE_DOCS CONFIG_WEBM_IO CONFIG_LIBYUV CONFIG_AV1_HIGHBITDEPTH)
  set(${o} 0 CACHE BOOL "" FORCE)
endforeach()
set(CONFIG_PIC 1 CACHE BOOL "" FORCE)
set(ENABLE_NASM 1 CACHE BOOL "" FORCE)
# Une image reçue ne peut pas réclamer une mémoire démesurée.
set(DECODE_WIDTH_LIMIT 2048 CACHE STRING "" FORCE)
set(DECODE_HEIGHT_LIMIT 2048 CACHE STRING "" FORCE)
add_subdirectory(aom EXCLUDE_FROM_ALL)
add_subdirectory(voix EXCLUDE_FROM_ALL)

add_library(sewacodec SHARED sewacodec.cpp voix_jni.cpp)
target_compile_features(sewacodec PRIVATE cxx_std_17)
target_compile_options(sewacodec PRIVATE -O2 -Wall -fvisibility=hidden)
target_include_directories(sewacodec PRIVATE aom "${CMAKE_CURRENT_BINARY_DIR}")
target_link_libraries(sewacodec aom sewavoix)
