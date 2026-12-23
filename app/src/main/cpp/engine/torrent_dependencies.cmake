include(FetchContent)

function(octet_archive output url)
    if(DEFINED ENV{OCTET_NATIVE_ARCHIVES})
        get_filename_component(filename "${url}" NAME)
        set(url "$ENV{OCTET_NATIVE_ARCHIVES}/${filename}")
    endif()
    set(${output} "${url}" PARENT_SCOPE)
endfunction()

octet_archive(boost_archive "https://archives.boost.io/release/1.89.0/source/boost_1_89_0.tar.bz2")
octet_archive(torrent_archive "https://github.com/arvidn/libtorrent/releases/download/v2.0.11/libtorrent-rasterbar-2.0.11.tar.gz")

set(boost_headers "${CMAKE_BINARY_DIR}/boost")
if(NOT EXISTS "${boost_headers}/boost/version.hpp")
    set(boost_sha256 85a33fa22621b4f314f8e85e1a5e2a9363d22e4f4992925d4bb3bc631b5a0c7a)
    if(EXISTS "${boost_archive}")
        file(SHA256 "${boost_archive}" actual)
        if(NOT actual STREQUAL boost_sha256)
            message(FATAL_ERROR "Unexpected Boost archive digest")
        endif()
    else()
        set(boost_url "${boost_archive}")
        set(boost_archive "${CMAKE_BINARY_DIR}/boost_1_89_0.tar.bz2")
        file(DOWNLOAD "${boost_url}" "${boost_archive}" EXPECTED_HASH "SHA256=${boost_sha256}")
    endif()
    file(ARCHIVE_EXTRACT INPUT "${boost_archive}" DESTINATION "${CMAKE_BINARY_DIR}"
        PATTERNS "boost_1_89_0/boost/*")
    file(RENAME "${CMAKE_BINARY_DIR}/boost_1_89_0" "${boost_headers}")
endif()
list(PREPEND CMAKE_MODULE_PATH "${CMAKE_CURRENT_LIST_DIR}/cmake")

if(ANDROID)
    # LibreSSL builds its OpenSSL-compatible SSL/Crypto libraries from source
    # with CMake and the Android NDK on every host, including Windows.
    # Keep the regular libtorrent encryption/TLS features enabled.
    octet_archive(libressl_archive "https://ftp.openbsd.org/pub/OpenBSD/LibreSSL/libressl-4.4.1.tar.gz")
    set(BUILD_SHARED_LIBS OFF)
    set(CMAKE_POSITION_INDEPENDENT_CODE ON)
    set(LIBRESSL_APPS OFF CACHE BOOL "" FORCE)
    set(LIBRESSL_TESTS OFF CACHE BOOL "" FORCE)
    set(LIBRESSL_SKIP_INSTALL ON CACHE BOOL "" FORCE)
    FetchContent_Declare(libressl URL "${libressl_archive}"
        URL_HASH SHA256=290cdf1b53c086255dc302f118b98602a444e9ae6d11e9bfdd8c9b1b60aa3a22
        DOWNLOAD_EXTRACT_TIMESTAMP TRUE EXCLUDE_FROM_ALL)
    FetchContent_MakeAvailable(libressl)
    # libtorrent emits an install/export package even as a subproject. Keep
    # its expected dependency names as imported interfaces, while still
    # linking the ordinary in-tree CMake targets and building them on demand.
    add_library(OpenSSL::Crypto INTERFACE IMPORTED GLOBAL)
    target_link_libraries(OpenSSL::Crypto INTERFACE crypto)
    add_library(OpenSSL::SSL INTERFACE IMPORTED GLOBAL)
    target_link_libraries(OpenSSL::SSL INTERFACE ssl OpenSSL::Crypto)
    set(CMAKE_DISABLE_FIND_PACKAGE_OpenSSL ON)
else()
    find_package(OpenSSL REQUIRED)
endif()

set(BUILD_SHARED_LIBS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(build_tests OFF CACHE BOOL "" FORCE)
set(build_examples OFF CACHE BOOL "" FORCE)
set(build_tools OFF CACHE BOOL "" FORCE)
set(python-bindings OFF CACHE BOOL "" FORCE)
set(logging OFF CACHE BOOL "" FORCE)
set(deprecated-functions OFF CACHE BOOL "" FORCE)
FetchContent_Declare(libtorrent URL "${torrent_archive}"
    URL_HASH SHA256=f0db58580f4f29ade6cc40fa4ba80e2c9a70c90265cd77332d3cdec37ecf1e6d
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE)
FetchContent_MakeAvailable(libtorrent)
execute_process(COMMAND "${CMAKE_COMMAND}" -P "${CMAKE_CURRENT_LIST_DIR}/patch_libtorrent.cmake"
    WORKING_DIRECTORY "${libtorrent_SOURCE_DIR}" COMMAND_ERROR_IS_FATAL ANY)
