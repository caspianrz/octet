#pragma once

#include <chrono>
#include <cstdint>
#include <filesystem>
#include <memory>
#include <optional>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace octet {

using TaskId = std::string;

enum class Protocol { Http, BitTorrent };
enum class TaskState {
    Queued, Resolving, Downloading, Paused, Retrying, Finalizing, Completed, Failed, Cancelled
};
enum class ErrorCode {
    None, Network, Http, Tls, FileAccess, StorageFull, InvalidUrl, InvalidRange,
    ChangedRepresentation, Cancelled, Configuration
};

struct TransferError {
    ErrorCode code = ErrorCode::None;
    long httpStatus = 0;
};

struct HttpOptions {
    unsigned connections = 4;
    unsigned maxRetries = 3;
    unsigned maxRedirects = 8;
    bool followRedirects = true;
    bool allowResume = true;
    std::string userAgent = "Octet/0.1";
    std::chrono::seconds connectTimeout{15};
    std::chrono::seconds lowSpeedTimeout{30};
    unsigned lowSpeedBytesPerSecond = 1;
    std::vector<std::pair<std::string, std::string>> headers;
    std::optional<std::uint64_t> downloadSpeedLimit;
};

struct EngineConfig {
    std::filesystem::path destination;
    std::string caDirectory;
    unsigned activeDownloads = 3;
    unsigned activeRequests = 12;
    std::uint64_t minimumSegmentSize = 1024 * 1024;
};

struct DownloadRequest {
    TaskId id;
    std::string url;
    std::string displayName;
    HttpOptions http;
};

struct ResponseMetadata {
    std::string effectiveUrl;
    long status = 0;
    std::string contentType;
    std::string contentDisposition;
    std::string etag;
    std::string lastModified;
    bool acceptsRanges = false;
};

struct TaskSnapshot {
    TaskId id;
    std::string sourceUrl;
    std::string displayName;
    std::filesystem::path destination;
    Protocol protocol = Protocol::Http;
    TaskState state = TaskState::Queued;
    std::optional<std::uint64_t> totalBytes;
    std::uint64_t downloadedBytes = 0;
    std::uint64_t uploadedBytes = 0;
    std::uint64_t downloadRate = 0;
    std::uint64_t uploadRate = 0;
    std::uint64_t averageDownloadRate = 0;
    std::optional<std::uint64_t> remainingSeconds;
    unsigned activeSegments = 0;
    TransferError error;
    ResponseMetadata response;
};

std::string_view stateName(TaskState state) noexcept;

class Engine final {
public:
    // The destination is an existing, application-owned directory. Construction
    // and shutdown may block. The worker exclusively owns transfers and files.
    explicit Engine(EngineConfig config);
    ~Engine();

    Engine(const Engine&) = delete;
    Engine& operator=(const Engine&) = delete;

    [[nodiscard]] static std::string_view version() noexcept;

    // Commands return whether they were queued. Invalid transitions are ignored
    // by the worker. IDs must be unique until removed. Errors appear in snapshots.
    bool add(DownloadRequest request);
    bool pause(TaskId id);
    bool resume(TaskId id);
    bool cancel(TaskId id);
    bool retry(TaskId id);
    bool remove(TaskId id, bool deleteFiles);

    [[nodiscard]] std::vector<TaskSnapshot> snapshot() const;
    // Returns the latest changed snapshot per task since the previous poll.
    [[nodiscard]] std::vector<TaskSnapshot> pollEvents();
    [[nodiscard]] std::uint64_t aggregateDownloadRate() const;
    void shutdown();

private:
    class Worker;
    std::unique_ptr<Worker> worker_;
};

}
