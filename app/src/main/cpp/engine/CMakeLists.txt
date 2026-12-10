add_library(octet_core STATIC src/engine.cpp)
target_compile_features(octet_core PUBLIC cxx_std_20)
target_include_directories(octet_core PUBLIC include)
target_compile_definitions(octet_core PRIVATE OCTET_VERSION="${OCTET_VERSION}")
set_target_properties(octet_core PROPERTIES
    CXX_EXTENSIONS OFF
    CXX_VISIBILITY_PRESET hidden
    POSITION_INDEPENDENT_CODE ON
)
