cmake_minimum_required(VERSION 3.22.1)
project("zeroadblock")

add_library(zeroadblock SHARED
    adblock_jni.cpp
)

find_library(log-lib log)

target_link_libraries(zeroadblock
    ${log-lib}
)
