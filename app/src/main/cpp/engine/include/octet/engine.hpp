#pragma once

#include <string_view>

namespace octet {

class Engine final {
public:
    [[nodiscard]] std::string_view version() const noexcept;
};

}
