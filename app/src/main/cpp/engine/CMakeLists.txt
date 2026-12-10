cmake_minimum_required(VERSION 3.22)
if(CMAKE_SOURCE_DIR STREQUAL CMAKE_CURRENT_SOURCE_DIR)
    project(octet_engine_tests LANGUAGES CXX)
    set(OCTET_VERSION "0.1.0")
    include(CTest)
endif()

if(ANDROID)
    include(dependencies.cmake)
else()
    find_package(CURL 8.13 REQUIRED)
    find_package(Threads REQUIRED)
endif()

include(torrent_dependencies.cmake)

add_library(octet_core STATIC src/engine.cpp src/http/backend.cpp src/torrent/backend.cpp)
target_compile_features(octet_core PUBLIC cxx_std_20)
target_include_directories(octet_core PUBLIC include)
target_compile_definitions(octet_core PRIVATE OCTET_VERSION="${OCTET_VERSION}" _FILE_OFFSET_BITS=64)
target_link_libraries(octet_core PRIVATE CURL::libcurl torrent-rasterbar)
if(NOT ANDROID)
    target_link_libraries(octet_core PRIVATE Threads::Threads)
endif()
set_target_properties(octet_core PROPERTIES
    CXX_EXTENSIONS OFF
    CXX_VISIBILITY_PRESET hidden
    POSITION_INDEPENDENT_CODE ON
)

if(NOT ANDROID AND BUILD_TESTING)
    find_package(Python3 REQUIRED COMPONENTS Interpreter)
    add_executable(octet_engine_test tests/engine_test.cpp)
    target_link_libraries(octet_engine_test PRIVATE octet_core)
    target_include_directories(octet_engine_test PRIVATE src)
    add_test(NAME octet_http_engine COMMAND Python3::Interpreter
        "${CMAKE_CURRENT_SOURCE_DIR}/tests/http_server.py" "$<TARGET_FILE:octet_engine_test>")
    set_tests_properties(octet_http_engine PROPERTIES TIMEOUT 120)
    add_executable(octet_torrent_test tests/torrent_test.cpp)
    target_link_libraries(octet_torrent_test PRIVATE octet_core torrent-rasterbar)
    add_test(NAME octet_torrent_engine COMMAND octet_torrent_test)
    set_tests_properties(octet_torrent_engine PROPERTIES TIMEOUT 120)
endif()
