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
    Queued, Resolving, Downloading, Paused, Retrying, Finalizing, Completed, Failed, Cancelled, FetchingMetadata, AwaitingFileSelection, Checking, Seeding, WaitingForNetwork
};
enum class ErrorCode {
    None, Network, Http, Tls, FileAccess, StorageFull, InvalidUrl, InvalidRange,
    ChangedRepresentation, Cancelled, Configuration, InvalidTorrent, DuplicateTorrent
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

struct TorrentSessionOptions {
    bool dht = true;
    bool pex = true;
    bool lsd = false;
    unsigned connections = 100;
    unsigned activeDownloads = 2;
    unsigned activeSeeds = 2;
    std::uint16_t listenPort = 0;
    unsigned downloadLimit = 0;
    unsigned uploadLimit = 0;
};

struct TorrentOptions {
    bool selectFiles = false;
    bool sequential = false;
    bool seed = true;
    std::optional<double> ratioLimit;
    std::optional<std::uint64_t> seedSeconds;
    unsigned downloadLimit = 0;
    unsigned uploadLimit = 0;
    unsigned connections = 40;
};

struct TorrentRequest {
    TaskId id;
    std::string source;
    std::string displayName;
    std::vector<char> metadata;
    TorrentOptions options;
};

enum class FilePriority : std::uint8_t { Skip, Low, Normal, High };

struct TorrentFile {
    int index;
    std::string path;
    std::uint64_t size;
    std::uint64_t downloaded;
    FilePriority priority;
};

struct TorrentDetails {
    std::string v1;
    std::string v2;
    std::uint64_t size = 0;
    int pieceSize = 0;
    int pieces = 0;
    bool privateTorrent = false;
    bool sequential = false;
    std::vector<TorrentFile> files;
    std::vector<std::string> trackers;
    struct Peer {
        std::string endpoint;
        std::string client;
        int downloadRate;
        int uploadRate;
        float progress;
        bool encrypted;
    };
    std::vector<Peer> peers;
};

struct EngineConfig {
    std::filesystem::path destination;
    std::string caDirectory;
    unsigned activeDownloads = 3;
    unsigned activeRequests = 12;
    std::uint64_t minimumSegmentSize = 1024 * 1024;
    TorrentSessionOptions torrent;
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
    unsigned connectedPeers = 0;
    unsigned connectedSeeds = 0;
    std::optional<double> shareRatio;
    std::uint64_t activeSeconds = 0;
    std::uint64_t seedingSeconds = 0;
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
    bool addTorrent(TorrentRequest request);
    bool configureTorrents(TorrentSessionOptions options);
    bool setNetworkAllowed(bool allowed);
    bool setFilePriorities(TaskId id, std::vector<std::pair<int, FilePriority>> priorities);
    bool recheck(TaskId id);
    bool reannounce(TaskId id);
    bool torrentOptions(TaskId id, TorrentOptions options);
    bool requestTorrentDetails(TaskId id, bool includePeers);
    [[nodiscard]] std::shared_ptr<const TorrentDetails> torrentDetails(const TaskId& id) const;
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
