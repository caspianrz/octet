#include "octet/engine.hpp"

namespace octet {

std::string_view Engine::version() const noexcept {
    return OCTET_VERSION;
}

}
