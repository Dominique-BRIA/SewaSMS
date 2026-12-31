# La voix : une petite partie d'Opus (DRED pour comprimer, FARGAN pour reconstruire).
cmake_minimum_required(VERSION 3.22)
project(sewavoix C)

set(OPUS "${CMAKE_CURRENT_SOURCE_DIR}/opus")
if(NOT EXISTS "${OPUS}/dnn/fargan.c")
  message(FATAL_ERROR "Lancez d'abord scripts/telecharger-opus.sh")
endif()

set(SOURCES sewavoix.c)
foreach(f
    fargan fargan_data freq burg lpcnet_enc lpcnet_tables nnet nnet_default parse_lpcnet_weights pitchdnn pitchdnn_data
    dred_rdovae_enc dred_rdovae_enc_data dred_rdovae_dec dred_rdovae_dec_data dred_rdovae_stats_data)
  list(APPEND SOURCES "${OPUS}/dnn/${f}.c")
endforeach()
foreach(f celt celt_lpc entcode entdec entenc kiss_fft laplace mathops pitch)
  list(APPEND SOURCES "${OPUS}/celt/${f}.c")
endforeach()

add_library(sewavoix STATIC ${SOURCES})
set_target_properties(sewavoix PROPERTIES POSITION_INDEPENDENT_CODE ON C_STANDARD 11)
target_compile_definitions(sewavoix PRIVATE OPUS_BUILD VAR_ARRAYS HAVE_LRINT HAVE_LRINTF ENABLE_DEEP_PLC ENABLE_DRED ENABLE_HARDENING)
target_compile_options(sewavoix PRIVATE -O3 -fvisibility=hidden -ffunction-sections -fdata-sections)
target_include_directories(sewavoix PRIVATE "${OPUS}/include" "${OPUS}/celt" "${OPUS}/silk" "${OPUS}/dnn" "${OPUS}")
target_include_directories(sewavoix INTERFACE "${CMAKE_CURRENT_SOURCE_DIR}")
if(NOT WIN32)
  target_link_libraries(sewavoix PUBLIC m)
endif()

if(ESSAI)
  add_executable(essai essai.c)
  target_link_libraries(essai sewavoix)
endif()
