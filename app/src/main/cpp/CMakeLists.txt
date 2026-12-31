cmake_minimum_required(VERSION 3.22.1)
project(clipforge_native LANGUAGES C CXX)

add_library(tinyasr STATIC IMPORTED)
set_target_properties(tinyasr PROPERTIES
    IMPORTED_LOCATION
    ${CMAKE_CURRENT_SOURCE_DIR}/libtinyasr.a
)

add_library(clipforge_native SHARED native-lib.cpp)

target_include_directories(clipforge_native PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
)

target_compile_features(clipforge_native PRIVATE cxx_std_17)

target_link_libraries(clipforge_native
    tinyasr
    log
    android
    dl
    m
)
