# libtorrent uses only Boost headers with this version of Boost.Asio.
if(NOT TARGET Boost::headers)
    add_library(Boost::headers INTERFACE IMPORTED)
    set_property(TARGET Boost::headers PROPERTY INTERFACE_SYSTEM_INCLUDE_DIRECTORIES "${boost_headers}")
    set_property(TARGET Boost::headers PROPERTY INTERFACE_INCLUDE_DIRECTORIES "${boost_headers}")
endif()
set(Boost_FOUND TRUE)
set(Boost_MAJOR_VERSION 1)
set(Boost_MINOR_VERSION 89)
