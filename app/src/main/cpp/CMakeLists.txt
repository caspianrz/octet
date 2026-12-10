cmake_minimum_required(VERSION 3.22)
project(octet LANGUAGES C CXX)

set(OCTET_VERSION "0.1.0" CACHE STRING "Octet engine version")
add_subdirectory(engine)

add_library(octet SHARED jni/bridge.cpp)
target_link_libraries(octet PRIVATE octet_core)
set_target_properties(octet PROPERTIES
    CXX_EXTENSIONS OFF
    CXX_VISIBILITY_PRESET hidden
    VISIBILITY_INLINES_HIDDEN ON
)
if(ANDROID)
    target_link_options(octet PRIVATE "-Wl,-z,max-page-size=16384")
endif()
