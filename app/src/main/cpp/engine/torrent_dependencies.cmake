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
    # Android libraries built on Linux can be linked on any developer host.
    get_filename_component(octet_default_openssl_root
        "${CMAKE_CURRENT_LIST_DIR}/../../../../../third_party/openssl-android" ABSOLUTE)
    set(OCTET_OPENSSL_ROOT "" CACHE PATH "Directory containing prebuilt Android OpenSSL installations, one per ABI")
    if(NOT OCTET_OPENSSL_ROOT AND DEFINED ENV{OCTET_OPENSSL_ROOT})
        set(OCTET_OPENSSL_ROOT "$ENV{OCTET_OPENSSL_ROOT}")
    endif()
    if(NOT OCTET_OPENSSL_ROOT AND IS_DIRECTORY "${octet_default_openssl_root}")
        set(OCTET_OPENSSL_ROOT "${octet_default_openssl_root}")
    endif()
    if(OCTET_OPENSSL_ROOT)
        set(openssl_install "${OCTET_OPENSSL_ROOT}/${ANDROID_ABI}")
        foreach(required IN ITEMS include/openssl/ssl.h include/openssl/opensslv.h
                include/openssl/configuration.h lib/libssl.a lib/libcrypto.a)
            if(NOT EXISTS "${openssl_install}/${required}")
                message(FATAL_ERROR "Incomplete Android OpenSSL bundle for ${ANDROID_ABI}: missing ${openssl_install}/${required}. See third_party/README.md.")
            endif()
        endforeach()
        if(NOT EXISTS "${OCTET_OPENSSL_ROOT}/octet-openssl-manifest.txt")
            message(FATAL_ERROR "Android OpenSSL bundle is missing octet-openssl-manifest.txt. Generate it using tools/build-android-openssl.sh.")
        endif()
        file(STRINGS "${OCTET_OPENSSL_ROOT}/octet-openssl-manifest.txt" openssl_manifest)
        if(NOT "version=3.5.6" IN_LIST openssl_manifest OR NOT "api=26" IN_LIST openssl_manifest
                OR NOT "source_sha256=deae7c80cba99c4b4f940ecadb3c3338b13cb77418409238e57d7f31f2a3b736" IN_LIST openssl_manifest)
            message(FATAL_ERROR "Expected an Android OpenSSL 3.5.6 bundle targeting API 26.")
        endif()
        if(EXISTS "${CMAKE_ANDROID_NDK}/source.properties")
            file(STRINGS "${CMAKE_ANDROID_NDK}/source.properties" ndk_revision_line REGEX "^Pkg[.]Revision[ ]*=")
            string(REGEX REPLACE "^Pkg[.]Revision[ ]*=[ ]*" "" ndk_revision "${ndk_revision_line}")
            if(ndk_revision AND NOT "ndk=${ndk_revision}" IN_LIST openssl_manifest)
                message(FATAL_ERROR "Android OpenSSL bundle must use the same NDK revision (${ndk_revision}). Rebuild with tools/build-android-openssl.sh.")
            endif()
        endif()
        message(STATUS "Using prebuilt Android OpenSSL: ${openssl_install}")
    elseif(CMAKE_HOST_WIN32)
        message(FATAL_ERROR "Windows requires the Android OpenSSL bundle under third_party/openssl-android or OCTET_OPENSSL_ROOT. See third_party/README.md (no GNU Make or Perl required).")
    else()
        include(ExternalProject)
        octet_archive(openssl_archive "https://github.com/openssl/openssl/releases/download/openssl-3.5.6/openssl-3.5.6.tar.gz")
        find_program(OCTET_MAKE NAMES gmake make REQUIRED)
        find_package(Perl REQUIRED)
        if(ANDROID_ABI STREQUAL "arm64-v8a")
            set(openssl_platform android-arm64)
        elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
            set(openssl_platform android-arm)
        elseif(ANDROID_ABI STREQUAL "x86_64")
            set(openssl_platform android-x86_64)
        else()
            message(FATAL_ERROR "Unsupported OpenSSL ABI: ${ANDROID_ABI}")
        endif()
        get_filename_component(ndk_bin "${CMAKE_C_COMPILER}" DIRECTORY)
        string(REGEX REPLACE "^android-" "" openssl_api "${ANDROID_PLATFORM}")
        set(openssl_environment "${CMAKE_COMMAND}" -E env
            "ANDROID_NDK_ROOT=${CMAKE_ANDROID_NDK}" "PATH=${ndk_bin}:$ENV{PATH}")
        set(openssl_prefix "${CMAKE_CURRENT_BINARY_DIR}/octet-openssl")
        set(openssl_install "${openssl_prefix}/install")
        file(MAKE_DIRECTORY "${openssl_install}/include")
        ExternalProject_Add(octet_openssl
            PREFIX "${openssl_prefix}"
            URL "${openssl_archive}"
            URL_HASH SHA256=deae7c80cba99c4b4f940ecadb3c3338b13cb77418409238e57d7f31f2a3b736
            DOWNLOAD_EXTRACT_TIMESTAMP TRUE
            CONFIGURE_COMMAND ${openssl_environment}
                "${PERL_EXECUTABLE}" <SOURCE_DIR>/Configure "${openssl_platform}"
                "-D__ANDROID_API__=${openssl_api}"
                "--prefix=${openssl_install}" --libdir=lib
                no-shared no-tests no-apps no-module -fPIC -fvisibility=hidden
            BUILD_COMMAND ${openssl_environment} "${OCTET_MAKE}" -j2 build_libs
            INSTALL_COMMAND ${openssl_environment} "${OCTET_MAKE}" install_dev
            INSTALL_BYPRODUCTS "${openssl_install}/lib/libssl.a" "${openssl_install}/lib/libcrypto.a"
        )
    endif()
    foreach(component IN ITEMS Crypto SSL)
        string(TOLOWER "${component}" archive)
        add_library(OpenSSL::${component} STATIC IMPORTED GLOBAL)
        set_target_properties(OpenSSL::${component} PROPERTIES
            IMPORTED_LOCATION "${openssl_install}/lib/lib${archive}.a"
            INTERFACE_INCLUDE_DIRECTORIES "${openssl_install}/include")
        if(TARGET octet_openssl)
            add_dependencies(OpenSSL::${component} octet_openssl)
        endif()
    endforeach()
    target_link_libraries(OpenSSL::SSL INTERFACE OpenSSL::Crypto)
    target_link_libraries(OpenSSL::Crypto INTERFACE ${CMAKE_DL_LIBS})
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
