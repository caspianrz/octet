#pragma once

#include <algorithm>
#include <charconv>
#include <chrono>
#include <cstdint>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace octet::http {

using Bytes = std::uint64_t;

inline std::string_view trim(std::string_view value) {
    constexpr std::string_view whitespace = " \t\r\n";
    const auto first = value.find_first_not_of(whitespace);
    return first == value.npos ? std::string_view{} :
        value.substr(first, value.find_last_not_of(whitespace) - first + 1);
}

inline std::string lower(std::string_view value) {
    std::string result(value);
    for (auto& ch : result) {
        if (ch >= 'A' && ch <= 'Z') ch += 'a' - 'A';
    }
    return result;
}

inline std::optional<Bytes> number(std::string_view value) {
    if (value.empty()) return std::nullopt;
    Bytes result{};
    const auto [end, error] = std::from_chars(value.data(), value.data() + value.size(), result);
    if (error != std::errc{} || end != value.data() + value.size()) return std::nullopt;
    return result;
}

struct Range {
    Bytes begin;
    Bytes end;
    Bytes total;
};

inline std::optional<Range> contentRange(std::string_view value) {
    if (!value.starts_with("bytes ")) return std::nullopt;
    value.remove_prefix(6);
    const auto dash = value.find('-');
    const auto slash = value.find('/');
    if (dash == value.npos || slash == value.npos || slash <= dash) return std::nullopt;
    const auto begin = number(value.substr(0, dash));
    const auto end = number(value.substr(dash + 1, slash - dash - 1));
    const auto total = number(value.substr(slash + 1));
    if (!begin || !end || !total || *begin > *end || *end >= *total) return std::nullopt;
    return Range{*begin, *end, *total};
}

struct Segment {
    Bytes begin;
    std::optional<Bytes> end;
    Bytes downloaded = 0;
    unsigned retries = 0;
    bool complete = false;
    std::chrono::steady_clock::time_point readyAt{};
};

inline std::vector<Segment> split(Bytes total, unsigned connections, Bytes minimum) {
    if (total == 0) return {};
    const auto count = std::min<Bytes>(std::max(1u, connections),
                                      std::max<Bytes>(1, total / std::max<Bytes>(1, minimum)));
    const Bytes width = total / count;
    const Bytes extra = total % count;
    std::vector<Segment> segments;
    Bytes begin = 0;
    for (Bytes i = 0; i < count; ++i) {
        const Bytes length = width + (i < extra);
        segments.push_back({begin, begin + (length - 1)});
        begin += length;
    }
    return segments;
}

inline std::string safeName(std::string_view name, std::string_view fallback = "download") {
    constexpr std::size_t limit = 180;
    std::string result;
    name = trim(name);
    while (!name.empty() && result.size() < limit) {
        const auto first = static_cast<unsigned char>(name.front());
        if (first < 128) {
            result += first < 32 || first == 127 || first == '/' || first == '\\' || first == ':' ?
                '_' : static_cast<char>(first);
            name.remove_prefix(1);
            continue;
        }
        // Keep only valid UTF-8 so the published name round-trips through JNI.
        const std::size_t width = first >= 0xc2 && first <= 0xdf ? 2 :
            first >= 0xe0 && first <= 0xef ? 3 : first >= 0xf0 && first <= 0xf4 ? 4 : 0;
        bool valid = width != 0 && name.size() >= width;
        if (valid) {
            auto second = static_cast<unsigned char>(name[1]);
            valid = !(first == 0xe0 && second < 0xa0) && !(first == 0xed && second >= 0xa0) &&
                    !(first == 0xf0 && second < 0x90) && !(first == 0xf4 && second >= 0x90) &&
                    std::ranges::all_of(name.substr(1, width - 1), [](unsigned char ch) {
                        return ch >= 0x80 && ch <= 0xbf;
                    });
        }
        if (!valid) {
            result += '_';
            name.remove_prefix(1);
        } else {
            if (width > limit - result.size()) break;
            result += name.substr(0, width);
            name.remove_prefix(width);
        }
    }
    while (!result.empty() && (result.front() == '.' || result.front() == ' ')) {
        result.erase(result.begin());
    }
    if (result.empty()) return std::string(fallback);
    return result;
}

inline std::string dispositionName(std::string_view value) {
    std::string plain;
    std::string extended;
    while (true) {
        const auto separator = value.find(';');
        if (separator == value.npos) break;
        value = trim(value.substr(separator + 1));
        const auto equals = value.find('=');
        if (equals == value.npos || value.substr(0, equals).find(';') != value.npos) continue;
        const auto key = lower(trim(value.substr(0, equals)));
        value = trim(value.substr(equals + 1));
        std::string parameter;
        if (value.starts_with('"')) {
            value.remove_prefix(1);
            while (!value.empty() && value.front() != '"') {
                if (value.front() == '\\' && value.size() > 1) value.remove_prefix(1);
                parameter += value.front();
                value.remove_prefix(1);
            }
            if (value.empty()) break;
            value.remove_prefix(1);
        } else {
            const auto next = value.find(';');
            parameter = trim(value.substr(0, next));
            value.remove_prefix(next == value.npos ? value.size() : next);
        }
        if (key == "filename") plain = parameter;
        if (key == "filename*" && lower(parameter).starts_with("utf-8'")) {
            const auto start = parameter.find('\'', 6);
            if (start == parameter.npos) continue;
            std::string decoded;
            for (std::size_t i = start + 1; i < parameter.size(); ++i) {
                if (parameter[i] == '%' && i + 2 < parameter.size()) {
                    unsigned byte{};
                    const auto end = parameter.data() + i + 3;
                    const auto [after, error] = std::from_chars(end - 2, end, byte, 16);
                    if (error == std::errc{} && after == end) {
                        decoded += static_cast<char>(byte);
                        i += 2;
                        continue;
                    }
                }
                decoded += parameter[i];
            }
            extended = decoded;
        }
    }
    return extended.empty() ? plain : extended;
}

}
