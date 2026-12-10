#pragma once

#include "octet/engine.hpp"

#include <cerrno>
#include <cstdio>
#include <fcntl.h>
#include <limits>
#include <sys/stat.h>
#include <unistd.h>

namespace octet::http {

inline ErrorCode fileError() {
    return errno == ENOSPC || errno == EDQUOT ? ErrorCode::StorageFull : ErrorCode::FileAccess;
}

class Storage {
public:
    Storage() = default;
    Storage(const Storage&) = delete;
    Storage& operator=(const Storage&) = delete;
    ~Storage() { discard(); }

    ErrorCode open(const std::filesystem::path& root) {
        if (fd_ >= 0) return ErrorCode::None;
        if (!root.is_absolute()) return ErrorCode::FileAccess;
        discard();
        auto pattern = (root / "transfer-XXXXXX").string();
        if (!::mkdtemp(pattern.data())) return fileError();
        directory_ = pattern;
        partial_ = directory_ / ".part";
        fd_ = ::open(partial_.c_str(), O_WRONLY | O_CLOEXEC | O_CREAT | O_EXCL | O_NOFOLLOW, 0600);
        return fd_ >= 0 ? ErrorCode::None : fileError();
    }

    ErrorCode reset() const {
        int result;
        do {
            result = ::ftruncate(fd_, 0);
        } while (result < 0 && errno == EINTR);
        return result == 0 ? ErrorCode::None : fileError();
    }

    ErrorCode write(const char* data, std::size_t count, std::uint64_t offset,
                    std::uint64_t& downloaded) const {
        if (offset > maxSize || count > maxSize - offset) return ErrorCode::FileAccess;
        while (count != 0) {
            const auto written = ::pwrite(fd_, data, count, static_cast<off_t>(offset));
            if (written < 0 && errno == EINTR) continue;
            if (written <= 0) return fileError();
            data += written;
            count -= written;
            offset += written;
            downloaded += written;
        }
        return ErrorCode::None;
    }

    ErrorCode finish(const std::filesystem::path& destination, std::uint64_t expected) const {
        struct stat info{};
        if (::fstat(fd_, &info) != 0) return fileError();
        if (static_cast<std::uint64_t>(info.st_size) != expected) return ErrorCode::FileAccess;
        int result;
        do {
            result = ::fsync(fd_);
        } while (result < 0 && errno == EINTR);
        if (result != 0) return fileError();
        // Android app domains can be prohibited from creating hard links.
        // This directory was created exclusively for this task and this worker
        // is its sole writer. Refuse an unexpected existing name before renaming.
        if (::lstat(destination.c_str(), &info) == 0) return ErrorCode::FileAccess;
        if (errno != ENOENT) return fileError();
        do {
            result = ::rename(partial_.c_str(), destination.c_str());
        } while (result < 0 && errno == EINTR);
        return result == 0 ? ErrorCode::None : fileError();
    }

    void discard() noexcept {
        if (fd_ >= 0) {
            ::close(fd_);
            fd_ = -1;
        }
        if (!partial_.empty()) ::unlink(partial_.c_str());
        if (!directory_.empty()) ::rmdir(directory_.c_str());
        partial_.clear();
        directory_.clear();
    }

    const std::filesystem::path& directory() const { return directory_; }

    static constexpr auto maxSize = static_cast<std::uint64_t>(std::numeric_limits<off_t>::max());
    static_assert(sizeof(off_t) >= 8);

private:
    int fd_ = -1;
    std::filesystem::path directory_;
    std::filesystem::path partial_;
};

}
