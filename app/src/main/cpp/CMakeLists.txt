cmake_minimum_required(VERSION 3.18.1)
project(tripmic_native C)
add_library(rnnoise_jni SHARED
    rnnoise_jni.c
    rnnoise/src/denoise.c rnnoise/src/kiss_fft.c rnnoise/src/pitch.c
    rnnoise/src/celt_lpc.c rnnoise/src/rnn.c rnnoise/src/rnn_data.c)
target_include_directories(rnnoise_jni PRIVATE rnnoise/include rnnoise/src)
target_compile_options(rnnoise_jni PRIVATE -O3 -ffast-math -DNDEBUG)
target_link_libraries(rnnoise_jni m)
