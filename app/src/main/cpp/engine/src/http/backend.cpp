#include "octet/engine.hpp"
#include "response.hpp"
#include "storage.hpp"
#include "../torrent/backend.hpp"

#include <curl/curl.h>

#include <ctime>
#include <deque>
#include <limits>
#include <map>
#include <mutex>
#include <random>
#include <stdexcept>
#include <thread>
#include <unordered_map>
#include <utility>

namespace octet {
namespace {

using Clock = std::chrono::steady_clock;
using namespace std::chrono_literals;
using http::Bytes;
using http::Segment;

template <auto cleanup>
struct CurlDeleter {
    template <class T>
    void operator()(T* resource) const { cleanup(resource); }
};

using Multi = std::unique_ptr<CURLM, CurlDeleter<curl_multi_cleanup>>;
using Easy = std::unique_ptr<CURL, CurlDeleter<curl_easy_cleanup>>;
using Headers = std::unique_ptr<curl_slist, CurlDeleter<curl_slist_free_all>>;
using Url = std::unique_ptr<CURLU, CurlDeleter<curl_url_cleanup>>;
using CurlString = std::unique_ptr<char, CurlDeleter<curl_free>>;

struct CurlRuntime {
    CurlRuntime() {
        if (curl_global_init(CURL_GLOBAL_DEFAULT) != CURLE_OK) {
            throw std::runtime_error("libcurl initialization failed");
        }
    }
    ~CurlRuntime() { curl_global_cleanup(); }
};

std::shared_ptr<const CurlRuntime> curlRuntime() {
    static const auto runtime = std::make_shared<const CurlRuntime>();
    return runtime;
}

Multi makeMulti() {
    Multi result(curl_multi_init());
    if (!result) throw std::runtime_error("libcurl multi initialization failed");
    return result;
}

bool validUrl(const std::string& value) {
    if (value.find_first_of("\r\n") != value.npos || value.find('\0') != value.npos) return false;
    Url url(curl_url());
    if (!url || curl_url_set(url.get(), CURLUPART_URL, value.c_str(), CURLU_DISALLOW_USER) != CURLUE_OK) {
        return false;
    }
    char* scheme = nullptr;
    if (curl_url_get(url.get(), CURLUPART_SCHEME, &scheme, 0) != CURLUE_OK) return false;
    const CurlString protocol(scheme);
    return std::string_view(scheme) == "http" || std::string_view(scheme) == "https";
}

std::optional<std::string> redirectTarget(const std::string& base, const std::string& location) {
    if (location.empty() || location.find_first_of("\r\n") != location.npos ||
        location.find('\0') != location.npos) return std::nullopt;
    Url url(curl_url());
    if (!url || curl_url_set(url.get(), CURLUPART_URL, base.c_str(), CURLU_DISALLOW_USER) != CURLUE_OK ||
        curl_url_set(url.get(), CURLUPART_URL, location.c_str(), CURLU_DISALLOW_USER) != CURLUE_OK) {
        return std::nullopt;
    }
    char* value = nullptr;
    if (curl_url_get(url.get(), CURLUPART_URL, &value, 0) != CURLUE_OK) return std::nullopt;
    const CurlString target(value);
    if (!validUrl(value) || (http::lower(base).starts_with("https:") &&
                             !std::string_view(value).starts_with("https:"))) return std::nullopt;
    return std::string(value);
}

bool validHeader(const std::pair<std::string, std::string>& header) {
    const auto& [name, value] = header;
    constexpr std::string_view token = "!#$%&'*+-.^`_|~0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    if (name.empty() || name.find_first_not_of(token) != name.npos ||
        std::ranges::any_of(value, [](unsigned char ch) { return (ch < 32 && ch != '\t') || ch == 127; })) {
        return false;
    }
    const auto key = http::lower(name);
    return key != "range" && !key.starts_with("if-") && key != "accept-encoding" &&
        key != "transfer-encoding" && key != "content-length" && key != "host" &&
        key != "connection";
}

struct Response {
    long status = 0;
    std::optional<Bytes> length;
    std::optional<http::Range> range;
    std::string contentType;
    std::string disposition;
    std::string etag;
    std::string modified;
    std::string date;
    std::string encoding;
    std::string retryAfter;
    std::string location;
    bool chunked = false;
    bool malformed = false;

    void header(std::string_view line) {
        const auto colon = line.find(':');
        if (colon == line.npos) return;
        const auto key = http::lower(line.substr(0, colon));
        const auto value = http::trim(line.substr(colon + 1));
        if (key == "content-length") {
            const auto parsed = http::number(value);
            malformed |= !parsed || (length && parsed != length);
            length = parsed;
        } else if (key == "content-range") {
            malformed |= range.has_value();
            range = http::contentRange(value);
            malformed |= !range && !value.starts_with("bytes */");
        } else if (key == "content-type") contentType = value;
        else if (key == "content-disposition") disposition = value;
        else if (key == "etag") etag = value;
        else if (key == "last-modified") modified = value;
        else if (key == "date") date = value;
        else if (key == "content-encoding") {
            malformed |= !encoding.empty();
            encoding = http::lower(value);
        } else if (key == "transfer-encoding") {
            malformed |= chunked || http::lower(value) != "chunked";
            chunked = true;
        }
        else if (key == "retry-after") retryAfter = value;
        else if (key == "location") location = value;
    }
};

struct Validator {
    std::string value;
    bool etag = true;

    bool matches(const Response& response) const {
        return value == (etag ? response.etag : response.modified);
    }
};

Validator validatorFor(const Response& response) {
    const auto& tag = response.etag;
    if (tag.size() >= 2 && tag.front() == '"' && tag.back() == '"' &&
        std::ranges::none_of(std::string_view(tag).substr(1, tag.size() - 2),
                             [](unsigned char ch) { return ch <= 32 || ch == '"' || ch == 127; })) {
        return {tag, true};
    }
    // A client can treat Last-Modified as strong when its cached Date
    // is at least 60 seconds later and the origin has supplied no ETag.
    const auto date = curl_getdate(response.date.c_str(), nullptr);
    const auto modified = curl_getdate(response.modified.c_str(), nullptr);
    if (tag.empty() && date >= 0 && modified >= 0 && std::difftime(date, modified) >= 60) {
        return {response.modified, false};
    }
    return {};
}

// In-memory checkpoint. Offsets and validators can be serialized in a later
// milestone once storage has durable ownership and reconciliation.
struct Checkpoint {
    static constexpr unsigned version = 1;
    Validator validator;
    std::vector<Segment> segments;
};

struct Task {
    explicit Task(DownloadRequest request)
        : options(std::move(request.http)), initialName(http::safeName(request.displayName)) {
        view.id = std::move(request.id);
        view.sourceUrl = std::move(request.url);
        view.displayName = initialName;
    }

    HttpOptions options;
    std::string initialName;
    TaskSnapshot view;
    http::Storage file;
    Checkpoint checkpoint;
    bool probe = true;
    bool rangeMode = false;
    bool fellBack = false;
    std::string representationUrl;
    Clock::time_point readyAt{};
    Clock::time_point sampledAt{};
    Clock::duration activeTime{};
    Bytes wireBytes = 0;
    Bytes sampledBytes = 0;
    unsigned probeRetries = 0;
};

struct Request {
    Task& task;
    std::size_t index;
    std::string url;
    bool customHeaders = true;
    unsigned redirects = 0;
    bool probe = false;
    bool ranged = false;
    bool headerComplete = false;
    bool accepted = false;
    Bytes begin = 0;
    std::optional<Bytes> end;
    std::optional<Bytes> expected;
    Bytes received = 0;
    ErrorCode problem = ErrorCode::None;
    Response response;
    std::string rangeOption;
    Headers headers;
    Easy easy;
    CURLM* multi = nullptr;

    Request(Task& owner, std::size_t segment, std::string target, bool sendHeaders, unsigned hops)
        : task(owner), index(segment), url(std::move(target)), customHeaders(sendHeaders), redirects(hops) {}

    ~Request() {
        if (multi) curl_multi_remove_handle(multi, easy.get());
    }

    template <class T>
    void option(CURLoption key, T value) {
        if (curl_easy_setopt(easy.get(), key, value) != CURLE_OK) {
            throw std::runtime_error("libcurl option failed");
        }
    }

    void addHeader(const std::string& value) {
        auto* list = curl_slist_append(headers.get(), value.c_str());
        if (!list) throw std::bad_alloc();
        headers.release();
        headers.reset(list);
    }

    void validate() {
        const auto status = response.status;
        if (status < 200 || status >= 300 || probe) return;
        if (response.malformed || (!response.encoding.empty() && response.encoding != "identity")) {
            problem = ranged ? ErrorCode::InvalidRange : ErrorCode::Http;
            return;
        }
        if (ranged) {
            if (status == 200) {
                problem = ErrorCode::ChangedRepresentation;
                return;
            }
            const auto& range = response.range;
            if (status != 206 || !range || range->begin != begin || range->end != end ||
                range->total != task.view.totalBytes || (response.chunked && response.length) ||
                (response.length && *response.length != range->end - range->begin + 1)) {
                problem = ErrorCode::InvalidRange;
                return;
            }
            if (!task.checkpoint.validator.matches(response) || url != task.representationUrl) {
                problem = ErrorCode::ChangedRepresentation;
                return;
            }
            expected = range->end - range->begin + 1;
        } else {
            if ((status != 200 && status != 204 && status != 205) || response.range ||
                (response.chunked && response.length)) {
                problem = ErrorCode::Http;
                return;
            }
            expected = status == 204 || status == 205 ? std::optional<Bytes>(0) : response.length;
            if (expected && *expected > http::Storage::maxSize) {
                problem = ErrorCode::FileAccess;
                return;
            }
            task.view.totalBytes = expected;
            task.checkpoint.validator = validatorFor(response);
            task.representationUrl = url;
            task.checkpoint.segments[index].end = expected && *expected > 0 ?
                std::optional<Bytes>(*expected - 1) : std::nullopt;
        }
        accepted = true;
    }

    static std::size_t readHeader(char* data, std::size_t size, std::size_t count, void* context) noexcept {
        auto& self = *static_cast<Request*>(context);
        const std::string_view line(data, size * count);
        try {
            if (line.starts_with("HTTP/")) {
                self.headerComplete = false;
                self.accepted = false;
                self.problem = ErrorCode::None;
                self.response = {};
                const auto space = line.find(' ');
                if (space != line.npos) {
                    const auto status = http::number(line.substr(space + 1, 3));
                    self.response.status = static_cast<long>(status.value_or(0));
                }
            } else if (!self.headerComplete && http::trim(line).empty()) {
                self.headerComplete = true;
                self.validate();
            } else if (!self.headerComplete) {
                self.response.header(line);
            }
            return line.size();
        } catch (...) {
            self.problem = ErrorCode::Configuration;
            return 0;
        }
    }

    static std::size_t writeBody(char* data, std::size_t size, std::size_t count, void* context) noexcept {
        auto& self = *static_cast<Request*>(context);
        const auto bytes = size * count;
        // Abort probes and rejected responses on their first body buffer.
        if (!self.accepted) return 0;
        if (self.expected && bytes > *self.expected - self.received) {
            self.problem = self.ranged ? ErrorCode::InvalidRange : ErrorCode::Http;
            return 0;
        }
        auto& segment = self.task.checkpoint.segments[self.index];
        const auto before = segment.downloaded;
        self.problem = self.task.file.write(data, bytes, segment.begin + before, segment.downloaded);
        const auto written = segment.downloaded - before;
        self.received += written;
        self.task.wireBytes += written;
        return self.problem == ErrorCode::None ? bytes : 0;
    }
};

bool transient(CURLcode code, long status) {
    if (status >= 300) {
        return status == 408 || status == 429 || status == 500 || status == 502 ||
               status == 503 || status == 504;
    }
    return code == CURLE_COULDNT_RESOLVE_HOST || code == CURLE_COULDNT_CONNECT ||
        code == CURLE_SEND_ERROR || code == CURLE_RECV_ERROR || code == CURLE_OPERATION_TIMEDOUT ||
        code == CURLE_GOT_NOTHING || code == CURLE_PARTIAL_FILE || code == CURLE_HTTP2 ||
        code == CURLE_HTTP2_STREAM;
}

ErrorCode curlError(CURLcode code, long status) {
    if (code == CURLE_URL_MALFORMAT || code == CURLE_UNSUPPORTED_PROTOCOL) return ErrorCode::InvalidUrl;
    if (code == CURLE_PEER_FAILED_VERIFICATION || code == CURLE_SSL_CONNECT_ERROR ||
        code == CURLE_SSL_CACERT_BADFILE) return ErrorCode::Tls;
    if (status >= 300) return ErrorCode::Http;
    return ErrorCode::Network;
}

std::chrono::seconds retryDelay(std::string_view retryAfter, unsigned attempt) {
    constexpr auto maxDelay = 24h;
    if (const auto seconds = http::number(retryAfter)) {
        return std::chrono::seconds(std::min<Bytes>(*seconds, 86400));
    }
    const auto when = curl_getdate(std::string(retryAfter).c_str(), nullptr);
    const auto now = std::time(nullptr);
    if (when > now && now >= 0) {
        return std::min(std::chrono::seconds(when - now),
                        std::chrono::duration_cast<std::chrono::seconds>(maxDelay));
    }
    return std::chrono::seconds(1u << std::min(attempt - 1, 6u));
}

bool active(TaskState state) {
    return state == TaskState::Resolving || state == TaskState::Downloading ||
           state == TaskState::Retrying || state == TaskState::Finalizing;
}

enum class Action {
    Add, Pause, Resume, Cancel, Retry, Remove, AddTorrent, FilePriorities,
    Recheck, Reannounce, TorrentOptions, TorrentDetails, TorrentSession, Network
};

struct Command {
    Action action;
    TaskId id;
    DownloadRequest request;
    bool deleteFiles = false;
    TorrentRequest torrent;
    std::vector<std::pair<int, FilePriority>> priorities;
    TorrentOptions options;
    TorrentSessionOptions sessionOptions;
};

}

class Engine::Worker {
public:
    explicit Worker(EngineConfig config)
        : config_(std::move(config)), runtime_(curlRuntime()), multi_(makeMulti()) {
        config_.activeDownloads = std::clamp(config_.activeDownloads, 1u, 32u);
        config_.activeRequests = std::clamp(config_.activeRequests, 1u, 128u);
        config_.minimumSegmentSize = std::max<Bytes>(1, config_.minimumSegmentSize);
        thread_ = std::jthread([this] { run(); });
    }

    ~Worker() { shutdown(); }

    bool post(Command command) {
        if (command.id.empty() || command.id.size() > 128) return false;
        std::lock_guard lock(mutex_);
        if (stopped_) return false;
        const bool add = command.action == Action::Add || command.action == Action::AddTorrent;
        if (add && !ids_.try_emplace(command.id).second) return false;
        try {
            commands_.push_back(std::move(command));
        } catch (...) {
            if (add) ids_.erase(command.id);
            throw;
        }
        curl_multi_wakeup(multi_.get());
        return true;
    }

    void shutdown() {
        std::lock_guard joining(joinMutex_);
        {
            std::lock_guard lock(mutex_);
            if (!stopped_) {
                stopped_ = true;
                curl_multi_wakeup(multi_.get());
            }
        }
        if (thread_.joinable()) thread_.join();
        multi_.reset();
    }

    std::vector<TaskSnapshot> snapshots(bool changedOnly) {
        std::lock_guard lock(mutex_);
        std::vector<TaskSnapshot> result;
        for (auto& [id, entry] : ids_) {
            if (entry.view && (!changedOnly || entry.changed)) result.push_back(*entry.view);
        }
        if (changedOnly) {
            for (auto& [id, entry] : ids_) entry.changed = false;
        }
        return result;
    }

    std::shared_ptr<const TorrentDetails> details(const TaskId& id) {
        std::lock_guard lock(mutex_);
        const auto entry = ids_.find(id);
        return entry == ids_.end() ? nullptr : entry->second.details;
    }

private:
    struct Published {
        std::optional<TaskSnapshot> view;
        bool changed = false;
        std::shared_ptr<const TorrentDetails> details;
    };

    EngineConfig config_;
    std::shared_ptr<const CurlRuntime> runtime_;
    Multi multi_;
    std::mutex mutex_;
    std::mutex joinMutex_;
    bool stopped_ = false;
    bool networkAllowed_ = true;
    std::deque<Command> commands_;
    std::map<TaskId, Published> ids_;
    std::map<TaskId, Task> tasks_;
    std::deque<TaskId> queue_;
    std::unordered_map<CURL*, std::unique_ptr<Request>> requests_;
    std::mt19937 random_{std::random_device{}()};
    std::unique_ptr<torrent::Backend> torrents_;
    std::jthread thread_;

    void publish(const TaskSnapshot& view) {
        std::lock_guard lock(mutex_);
        const auto entry = ids_.find(view.id);
        if (entry == ids_.end()) return;
        entry->second.view = view;
        entry->second.changed = true;
    }

    void forget(const TaskId& id) {
        std::lock_guard lock(mutex_);
        ids_.erase(id);
    }

    void publish(Task& task) {
        auto& view = task.view;
        view.downloadedBytes = 0;
        for (const auto& segment : task.checkpoint.segments) view.downloadedBytes += segment.downloaded;
        view.activeSegments = 0;
        for (const auto& [key, request] : requests_) {
            if (&request->task == &task && !request->probe) ++view.activeSegments;
        }
        view.remainingSeconds.reset();
        if (view.state == TaskState::Downloading && view.downloadRate && view.totalBytes &&
            view.downloadedBytes < *view.totalBytes) {
            view.remainingSeconds = 1 + (*view.totalBytes - view.downloadedBytes - 1) / view.downloadRate;
        }
        publish(view);
    }

    void state(Task& task, TaskState next, TransferError error = {}) {
        task.view.state = next;
        task.view.error = error;
        if (next != TaskState::Downloading) task.view.downloadRate = 0;
        publish(task);
    }

    void stop(Task& task) {
        std::erase_if(requests_, [&](const auto& entry) { return &entry.second->task == &task; });
    }

    void fail(Task& task, ErrorCode error, long status = 0) {
        stop(task);
        state(task, TaskState::Failed, {error, status});
    }

    void queue(Task& task) {
        task.readyAt = {};
        queue_.push_back(task.view.id);
        state(task, networkAllowed_ ? TaskState::Queued : TaskState::WaitingForNetwork);
    }

    void process(Command command) {
        if (command.action == Action::Network) {
            if (networkAllowed_ == command.deleteFiles) return;
            networkAllowed_ = command.deleteFiles;
            if (torrents_) torrents_->networkAllowed(networkAllowed_);
            for (auto& [id, task] : tasks_) {
                const auto current = task.view.state;
                if (networkAllowed_ && current == TaskState::WaitingForNetwork) {
                    state(task, TaskState::Queued);
                } else if (!networkAllowed_ && active(current)) {
                    stop(task);
                    queue(task);
                } else if (!networkAllowed_ && current == TaskState::Queued) {
                    state(task, TaskState::WaitingForNetwork);
                }
            }
            return;
        }
        if (command.action == Action::TorrentSession) {
            config_.torrent = command.sessionOptions;
            if (torrents_) torrents_->configure(config_.torrent);
            return;
        }
        if (command.action == Action::AddTorrent) {
            try {
                if (!torrents_) {
                    torrents_ = std::make_unique<torrent::Backend>(config_,
                        [this](const TaskSnapshot& view) { publish(view); },
                        [this](const TaskId& id) { forget(id); }, networkAllowed_);
                }
                torrents_->add(std::move(command.torrent));
            } catch (const std::exception&) {
                TaskSnapshot failure;
                failure.id = command.id;
                failure.protocol = Protocol::BitTorrent;
                failure.displayName = command.torrent.displayName;
                failure.state = TaskState::Failed;
                failure.error.code = ErrorCode::Configuration;
                publish(failure);
            }
            return;
        }
        if (torrents_) {
            using TorrentAction = torrent::Action;
            switch (command.action) {
                case Action::Pause:
                    if (torrents_->command(command.id, TorrentAction::Pause, false)) return;
                    break;
                case Action::Resume:
                    if (torrents_->command(command.id, TorrentAction::Resume, false)) return;
                    break;
                case Action::Cancel:
                    if (torrents_->command(command.id, TorrentAction::Cancel, false)) return;
                    break;
                case Action::Retry:
                    if (torrents_->command(command.id, TorrentAction::Retry, false)) return;
                    break;
                case Action::Remove:
                    if (torrents_->command(command.id, TorrentAction::Remove, command.deleteFiles)) return;
                    break;
                case Action::Recheck:
                    torrents_->command(command.id, TorrentAction::Recheck, false);
                    return;
                case Action::Reannounce:
                    torrents_->command(command.id, TorrentAction::Reannounce, false);
                    return;
                case Action::TorrentOptions:
                    torrents_->options(command.id, command.options);
                    return;
                case Action::FilePriorities:
                    torrents_->priorities(command.id, command.priorities);
                    return;
                case Action::TorrentDetails: {
                    auto detail = torrents_->details(command.id, command.deleteFiles);
                    std::lock_guard lock(mutex_);
                    if (const auto i = ids_.find(command.id); i != ids_.end()) {
                        i->second.details = std::move(detail);
                    }
                    return;
                }
                case Action::Add:
                case Action::AddTorrent:
                case Action::TorrentSession:
                case Action::Network:
                    break;
            }
        }
        if (command.action == Action::Add) {
            auto& task = tasks_.try_emplace(command.id, std::move(command.request)).first->second;
            if (!validUrl(task.view.sourceUrl)) {
                fail(task, ErrorCode::InvalidUrl);
                return;
            }
            auto& options = task.options;
            if (!std::ranges::all_of(options.headers, validHeader) ||
                options.connectTimeout.count() <= 0 ||
                options.connectTimeout.count() > std::numeric_limits<long>::max() ||
                options.lowSpeedTimeout.count() < 0 ||
                options.lowSpeedTimeout.count() > std::numeric_limits<long>::max() ||
                !std::in_range<long>(options.lowSpeedBytesPerSecond) ||
                options.userAgent.find_first_of("\r\n") != options.userAgent.npos ||
                (options.downloadSpeedLimit && (*options.downloadSpeedLimit == 0 ||
                                               *options.downloadSpeedLimit > http::Storage::maxSize))) {
                fail(task, ErrorCode::Configuration);
                return;
            }
            options.connections = std::clamp(options.connections, 1u, 16u);
            options.maxRetries = std::min(options.maxRetries, 12u);
            options.maxRedirects = std::min(options.maxRedirects, 32u);
            task.probe = options.allowResume && options.connections > 1;
            queue(task);
            return;
        }

        const auto entry = tasks_.find(command.id);
        if (entry == tasks_.end()) {
            if (command.action == Action::Remove) forget(command.id);
            return;
        }
        auto& task = entry->second;
        const auto current = task.view.state;
        switch (command.action) {
            case Action::Pause:
                if (active(current) || current == TaskState::Queued || current == TaskState::WaitingForNetwork) {
                    sample(task, Clock::now());
                    stop(task);
                    std::erase(queue_, command.id);
                    state(task, TaskState::Paused);
                }
                break;
            case Action::Resume:
                if (current == TaskState::Paused) {
                    task.fellBack = false;
                    queue(task);
                }
                break;
            case Action::Cancel:
                if (active(current) || current == TaskState::Queued || current == TaskState::Paused ||
                    current == TaskState::WaitingForNetwork) {
                    stop(task);
                    std::erase(queue_, command.id);
                    task.file.discard();
                    task.view.destination.clear();
                    task.checkpoint = {};
                    state(task, TaskState::Cancelled, {ErrorCode::Cancelled});
                }
                break;
            case Action::Retry:
                if (current == TaskState::Failed && task.view.error.code != ErrorCode::InvalidUrl &&
                    task.view.error.code != ErrorCode::Configuration) {
                    for (auto& segment : task.checkpoint.segments) {
                        segment.retries = 0;
                        segment.readyAt = {};
                    }
                    task.fellBack = false;
                    task.probeRetries = 0;
                    queue(task);
                }
                break;
            case Action::Remove:
                stop(task);
                std::erase(queue_, command.id);
                if (command.deleteFiles && current == TaskState::Completed) {
                    std::error_code error;
                    std::filesystem::remove(task.view.destination, error);
                    if (error) {
                        state(task, TaskState::Completed, {ErrorCode::FileAccess});
                        return;
                    }
                    std::filesystem::remove(task.view.destination.parent_path(), error);
                }
                tasks_.erase(entry);
                {
                    std::lock_guard lock(mutex_);
                    ids_.erase(command.id);
                }
                break;
            default:
                break;
        }
    }

    bool nextCommands() {
        std::deque<Command> commands;
        {
            std::lock_guard lock(mutex_);
            if (stopped_) return false;
            commands.swap(commands_);
        }
        for (auto& command : commands) process(std::move(command));
        return true;
    }

    void sample(Task& task, Clock::time_point now) {
        if (task.sampledAt == Clock::time_point{} || !active(task.view.state)) return;
        const auto interval = now - task.sampledAt;
        const auto elapsed = std::chrono::duration<double>(interval).count();
        if (elapsed < 0.001) return;
        if (task.view.state != TaskState::Retrying) task.activeTime += interval;
        const auto instant = static_cast<Bytes>((task.wireBytes - task.sampledBytes) / elapsed);
        if (task.view.state == TaskState::Downloading) {
            task.view.downloadRate = task.view.downloadRate == 0 ? instant :
                (task.view.downloadRate * 3 + instant) / 4;
        }
        const auto total = std::chrono::duration<double>(task.activeTime).count();
        task.view.averageDownloadRate = total > 0 ? static_cast<Bytes>(task.wireBytes / total) : 0;
        task.sampledAt = now;
        task.sampledBytes = task.wireBytes;
    }

    bool reset(Task& task) {
        const auto result = task.file.reset();
        if (result != ErrorCode::None) {
            fail(task, result);
            return false;
        }
        task.checkpoint = {};
        task.rangeMode = false;
        task.view.totalBytes.reset();
        task.view.response = {};
        task.view.displayName = task.initialName;
        task.representationUrl.clear();
        return true;
    }

    bool prepare(Task& task) {
        if (task.probe) return true;
        const auto result = task.file.open(config_.destination);
        if (result != ErrorCode::None) {
            fail(task, result);
            return false;
        }
        if (!task.rangeMode && !task.checkpoint.segments.empty()) {
            auto& segment = task.checkpoint.segments.front();
            if (segment.downloaded && (!task.options.allowResume || !segment.end ||
                task.checkpoint.validator.value.empty() || segment.downloaded > *segment.end)) {
                const auto retries = segment.retries;
                const auto readyAt = segment.readyAt;
                if (!reset(task)) return false;
                task.checkpoint.segments.push_back({0, std::nullopt, 0, retries, false, readyAt});
            }
        }
        if (task.checkpoint.segments.empty()) task.checkpoint.segments.push_back({0, std::nullopt});
        return true;
    }

    void start(Task& task, std::size_t index, const std::string& url, bool headers = true, unsigned hops = 0) {
        auto request = std::make_unique<Request>(task, index, url, headers, hops);
        request->easy.reset(curl_easy_init());
        if (!request->easy) throw std::bad_alloc();
        request->probe = task.probe;
        request->ranged = task.probe || task.rangeMode;
        if (task.probe) {
            request->end = 0;
        } else {
            auto& segment = task.checkpoint.segments[index];
            if (segment.end && segment.downloaded > *segment.end - segment.begin) {
                segment.downloaded = 0;
            }
            if (!task.rangeMode && segment.downloaded == 0) {
                const auto error = task.file.reset();
                if (error != ErrorCode::None) {
                    fail(task, error);
                    return;
                }
            }
            request->begin = segment.begin + segment.downloaded;
            request->end = segment.end;
            request->ranged |= segment.downloaded != 0;
        }
        auto& r = *request;
        r.option(CURLOPT_URL, r.url.c_str());
        r.option(CURLOPT_PROTOCOLS_STR, "http,https");
        r.option(CURLOPT_REDIR_PROTOCOLS_STR, "http,https");
        r.option(CURLOPT_NOSIGNAL, 1L);
        r.option(CURLOPT_HTTP_CONTENT_DECODING, 0L);
        r.option(CURLOPT_ACCEPT_ENCODING, "identity");
        r.option(CURLOPT_SSLVERSION, static_cast<long>(CURL_SSLVERSION_TLSv1_2));
        r.option(CURLOPT_SSL_VERIFYPEER, 1L);
        r.option(CURLOPT_SSL_VERIFYHOST, 2L);
        r.option(CURLOPT_DISALLOW_USERNAME_IN_URL, 1L);
        r.option(CURLOPT_SUPPRESS_CONNECT_HEADERS, 1L);
        if (!config_.caDirectory.empty()) r.option(CURLOPT_CAPATH, config_.caDirectory.c_str());
        r.option(CURLOPT_CONNECTTIMEOUT, static_cast<long>(task.options.connectTimeout.count()));
        r.option(CURLOPT_LOW_SPEED_TIME, static_cast<long>(task.options.lowSpeedTimeout.count()));
        const auto count = task.rangeMode ? task.checkpoint.segments.size() : 1;
        auto lowSpeed = static_cast<curl_off_t>(task.options.lowSpeedBytesPerSecond);
        if (task.options.downloadSpeedLimit) {
            const auto perRequest = *task.options.downloadSpeedLimit / count;
            r.option(CURLOPT_MAX_RECV_SPEED_LARGE, static_cast<curl_off_t>(std::max<Bytes>(1, perRequest)));
            lowSpeed = std::min(lowSpeed, static_cast<curl_off_t>(perRequest));
        }
        r.option(CURLOPT_LOW_SPEED_LIMIT, static_cast<long>(lowSpeed));
        r.option(CURLOPT_USERAGENT, task.options.userAgent.c_str());
        r.option(CURLOPT_HEADERFUNCTION, &Request::readHeader);
        r.option(CURLOPT_HEADERDATA, &r);
        r.option(CURLOPT_WRITEFUNCTION, &Request::writeBody);
        r.option(CURLOPT_WRITEDATA, &r);
        if (r.ranged) {
            r.rangeOption = std::to_string(r.begin) + "-" + std::to_string(*r.end);
            r.option(CURLOPT_RANGE, r.rangeOption.c_str());
            if (!task.probe && r.url == task.representationUrl) {
                r.addHeader("If-Range: " + task.checkpoint.validator.value);
            }
        }
        if (r.customHeaders) {
            for (const auto& [name, value] : task.options.headers) {
                r.addHeader(value.empty() ? name + ";" : name + ": " + value);
            }
        }
        r.option(CURLOPT_HTTPHEADER, r.headers.get());
        auto* easy = r.easy.get();
        if (curl_multi_add_handle(multi_.get(), easy) != CURLM_OK) {
            throw std::runtime_error("libcurl could not schedule request");
        }
        r.multi = multi_.get();
        requests_.emplace(easy, std::move(request));
    }

    void schedule(unsigned activeTorrents) {
        const auto now = Clock::now();
        auto running = static_cast<unsigned>(std::ranges::count_if(tasks_, [](const auto& entry) {
            return active(entry.second.view.state);
        }));
        while (networkAllowed_ && running + activeTorrents < config_.activeDownloads && !queue_.empty()) {
            auto& task = tasks_.at(queue_.front());
            queue_.pop_front();
            task.sampledAt = now;
            task.sampledBytes = task.wireBytes;
            state(task, task.probe ? TaskState::Resolving : TaskState::Downloading);
            ++running;
        }
        for (auto& [id, task] : tasks_) {
            if (requests_.size() >= config_.activeRequests) break;
            if (!active(task.view.state) || now < task.readyAt) continue;
            try {
                const bool hasRequests = std::ranges::any_of(requests_, [&](const auto& entry) {
                    return &entry.second->task == &task;
                });
                if (!hasRequests && !prepare(task)) continue;
                if (!task.probe && std::ranges::all_of(task.checkpoint.segments, &Segment::complete)) {
                    finish(task);
                    continue;
                }
                bool started = false;
                const auto count = task.probe ? 1 : task.checkpoint.segments.size();
                for (std::size_t i = 0; i < count && requests_.size() < config_.activeRequests; ++i) {
                    if (!task.probe && (task.checkpoint.segments[i].complete ||
                                        task.checkpoint.segments[i].readyAt > now)) continue;
                    if (std::ranges::any_of(requests_, [&](const auto& entry) {
                        return &entry.second->task == &task && entry.second->index == i;
                    })) continue;
                    start(task, i, task.view.sourceUrl);
                    if (task.view.state == TaskState::Failed) break;
                    started = true;
                }
                if (started && task.view.state == TaskState::Retrying) {
                    sample(task, now);
                    state(task, task.probe ? TaskState::Resolving : TaskState::Downloading);
                } else if (!started && !hasRequests && task.view.state == TaskState::Downloading &&
                    std::ranges::any_of(task.checkpoint.segments, [now](const Segment& segment) {
                        return !segment.complete && segment.readyAt > now;
                    })) {
                    sample(task, now);
                    state(task, TaskState::Retrying);
                }
            } catch (const std::exception&) {
                fail(task, ErrorCode::Configuration);
            }
        }
    }

    void metadata(Task& task, const Request& request, bool ranges) {
        const auto& response = request.response;
        task.view.response = {request.url, response.status, response.contentType,
                              response.disposition, response.etag, response.modified, ranges};
        task.view.displayName = http::safeName(http::dispositionName(response.disposition), task.initialName);
    }

    void finish(Task& task) {
        sample(task, Clock::now());
        state(task, TaskState::Finalizing);
        if (task.view.totalBytes && task.view.downloadedBytes != *task.view.totalBytes) {
            fail(task, ErrorCode::InvalidRange);
            return;
        }
        const auto path = task.file.directory() / task.view.displayName;
        const auto result = task.file.finish(path, task.view.downloadedBytes);
        if (result != ErrorCode::None) {
            fail(task, result);
            return;
        }
        if (!task.view.totalBytes) task.view.totalBytes = task.view.downloadedBytes;
        task.view.destination = path;
        task.file.discard();
        state(task, TaskState::Completed);
    }

    void complete(Request& request, CURLcode result) {
        auto& task = request.task;
        const auto& response = request.response;
        const auto status = response.status;
        if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
            const auto redirect = redirectTarget(request.url, response.location);
            if (!task.options.followRedirects || request.redirects >= task.options.maxRedirects || !redirect) {
                fail(task, ErrorCode::Http, status);
                return;
            }
            // Drop custom headers on every hop. This also covers arbitrary
            // application-defined credentials with names unknown to libcurl.
            start(task, request.index, *redirect, false, request.redirects + 1);
            return;
        }
        const bool ended = result == CURLE_OK || result == CURLE_WRITE_ERROR;
        if (request.probe && ended && request.headerComplete && (status == 200 || status == 204 ||
            status == 205 || status == 206 || status == 416)) {
            const bool ranges = status == 206 && !response.malformed && response.range &&
                response.range->begin == 0 && response.range->end == 0 &&
                response.range->total <= http::Storage::maxSize &&
                (!response.length || *response.length == 1) && !(response.chunked && response.length) &&
                (response.encoding.empty() || response.encoding == "identity");
            metadata(task, request, ranges);
            task.probe = false;
            task.checkpoint.validator = validatorFor(response);
            const auto count = task.options.downloadSpeedLimit ?
                static_cast<unsigned>(std::min<Bytes>(task.options.connections, *task.options.downloadSpeedLimit)) :
                task.options.connections;
            if (ranges && !task.checkpoint.validator.value.empty()) {
                auto segments = http::split(response.range->total, count, config_.minimumSegmentSize);
                if (segments.size() > 1) {
                    task.view.totalBytes = response.range->total;
                    task.checkpoint.segments = std::move(segments);
                    task.representationUrl = request.url;
                    task.rangeMode = true;
                }
            }
            state(task, TaskState::Downloading);
            return;
        }
        if (!request.probe && !request.ranged && request.accepted) metadata(task, request, false);
        if (request.ranged && !request.probe && (request.problem == ErrorCode::InvalidRange ||
            request.problem == ErrorCode::ChangedRepresentation || status == 416)) {
            if (!task.fellBack) {
                stop(task);
                task.fellBack = true;
                const auto retries = task.checkpoint.segments[request.index].retries;
                if (reset(task)) {
                    task.checkpoint.segments.push_back({0, std::nullopt, 0, retries});
                    state(task, TaskState::Downloading);
                }
            } else {
                fail(task, status == 416 ? ErrorCode::InvalidRange : request.problem, status);
            }
            return;
        }
        if (request.problem != ErrorCode::None) {
            fail(task, request.problem, status);
            return;
        }
        if (!request.probe && request.accepted) {
            auto& segment = task.checkpoint.segments[request.index];
            if (result == CURLE_OK && (!request.expected || request.received == *request.expected)) {
                segment.complete = true;
                if (std::ranges::all_of(task.checkpoint.segments, &Segment::complete)) finish(task);
                else publish(task);
                return;
            }
            if (result == CURLE_OK) result = CURLE_PARTIAL_FILE;
            // A stream that supplied all bytes but failed framing validation
            // must be re-requested. There is no non-empty missing suffix.
            if (segment.end && segment.downloaded > *segment.end - segment.begin) {
                segment.downloaded = 0;
            }
        }
        auto& retries = request.probe ? task.probeRetries : task.checkpoint.segments[request.index].retries;
        if (transient(result, status) && retries < task.options.maxRetries) {
            sample(task, Clock::now());
            auto delay = retryDelay(response.retryAfter, ++retries);
            const auto jitter = std::chrono::milliseconds(std::uniform_int_distribution<int>(0, 250)(random_));
            auto& readyAt = request.probe ? task.readyAt : task.checkpoint.segments[request.index].readyAt;
            readyAt = Clock::now() + delay + jitter;
            const auto running = std::ranges::any_of(requests_, [&](const auto& entry) {
                return &entry.second->task == &task;
            });
            if (!running) state(task, TaskState::Retrying);
            return;
        }
        fail(task, curlError(result, status), status);
    }

    void drain() {
        int pending = 0;
        while (auto* message = curl_multi_info_read(multi_.get(), &pending)) {
            if (message->msg != CURLMSG_DONE) continue;
            const auto result = message->data.result;
            auto entry = requests_.extract(message->easy_handle);
            if (entry.empty()) continue;
            auto& request = *entry.mapped();
            curl_multi_remove_handle(multi_.get(), request.easy.get());
            request.multi = nullptr;
            try {
                complete(request, result);
            } catch (const std::exception&) {
                fail(request.task, ErrorCode::Configuration);
            }
        }
    }

    void run() noexcept {
        try {
            while (nextCommands()) {
                unsigned activeTorrents = 0;
                if (torrents_) {
                    const auto activeHttp = std::ranges::count_if(tasks_, [](const auto& entry) {
                        return active(entry.second.view.state);
                    });
                    const auto demand = std::min<std::size_t>(config_.activeDownloads, activeHttp + queue_.size());
                    activeTorrents = torrents_->tick(static_cast<unsigned>(demand));
                }
                schedule(activeTorrents);
                int running = 0;
                if (curl_multi_perform(multi_.get(), &running) != CURLM_OK) {
                    throw std::runtime_error("libcurl multi failed");
                }
                drain();
                const auto now = Clock::now();
                long wait = 250;
                for (auto& [id, task] : tasks_) {
                    if (!active(task.view.state)) continue;
                    if (now - task.sampledAt >= 250ms) {
                        sample(task, now);
                        publish(task);
                    }
                    if (task.readyAt > now) {
                        wait = std::min(wait, 1L + static_cast<long>(
                            std::chrono::duration_cast<std::chrono::milliseconds>(task.readyAt - now).count()));
                    }
                }
                if (curl_multi_poll(multi_.get(), nullptr, 0, static_cast<int>(wait), nullptr) != CURLM_OK) {
                    throw std::runtime_error("libcurl poll failed");
                }
            }
        } catch (...) {
            try {
                for (auto& [id, task] : tasks_) {
                    if (active(task.view.state) || task.view.state == TaskState::Queued) {
                        fail(task, ErrorCode::Configuration);
                    }
                }
            } catch (...) {
                // Allocation failure can prevent publishing the final snapshots.
            }
            std::lock_guard lock(mutex_);
            stopped_ = true;
        }
        requests_.clear();
        try {
            for (auto& [id, task] : tasks_) {
                if (active(task.view.state) || task.view.state == TaskState::Paused ||
                    task.view.state == TaskState::Queued || task.view.state == TaskState::WaitingForNetwork) {
                    task.checkpoint = {};
                    state(task, TaskState::Cancelled, {ErrorCode::Cancelled});
                }
            }
        } catch (...) {
            // Incomplete files are still removed by task destruction.
        }
        tasks_.clear();
        if (torrents_) {
            try {
                torrents_->shutdown();
            } catch (...) {
                // Still destroy the session when a checkpoint fails.
            }
            torrents_.reset();
        }
    }
};

Engine::Engine(EngineConfig config) : worker_(std::make_unique<Worker>(std::move(config))) {}
Engine::~Engine() = default;

bool Engine::add(DownloadRequest request) {
    auto id = request.id;
    return worker_->post({Action::Add, std::move(id), std::move(request)});
}

bool Engine::addTorrent(TorrentRequest request) {
    Command command{Action::AddTorrent, request.id, {}};
    command.torrent = std::move(request);
    return worker_->post(std::move(command));
}

bool Engine::setNetworkAllowed(bool allowed) {
    return worker_->post({Action::Network, "network", {}, allowed});
}

bool Engine::configureTorrents(TorrentSessionOptions options) {
    Command command{Action::TorrentSession, "session", {}};
    command.sessionOptions = options;
    return worker_->post(std::move(command));
}

bool Engine::setFilePriorities(TaskId id, std::vector<std::pair<int, FilePriority>> priorities) {
    Command command{Action::FilePriorities, std::move(id), {}};
    command.priorities = std::move(priorities);
    return worker_->post(std::move(command));
}

bool Engine::torrentOptions(TaskId id, TorrentOptions options) {
    Command command{Action::TorrentOptions, std::move(id), {}};
    command.options = options;
    return worker_->post(std::move(command));
}

bool Engine::requestTorrentDetails(TaskId id, bool includePeers) {
    return worker_->post({Action::TorrentDetails, std::move(id), {}, includePeers});
}

std::shared_ptr<const TorrentDetails> Engine::torrentDetails(const TaskId& id) const {
    return worker_->details(id);
}

bool Engine::recheck(TaskId id) { return worker_->post({Action::Recheck, std::move(id), {}}); }
bool Engine::reannounce(TaskId id) { return worker_->post({Action::Reannounce, std::move(id), {}}); }

bool Engine::pause(TaskId id) { return worker_->post({Action::Pause, std::move(id), {}}); }
bool Engine::resume(TaskId id) { return worker_->post({Action::Resume, std::move(id), {}}); }
bool Engine::cancel(TaskId id) { return worker_->post({Action::Cancel, std::move(id), {}}); }
bool Engine::retry(TaskId id) { return worker_->post({Action::Retry, std::move(id), {}}); }
bool Engine::remove(TaskId id, bool deleteFiles) {
    return worker_->post({Action::Remove, std::move(id), {}, deleteFiles});
}

std::vector<TaskSnapshot> Engine::snapshot() const { return worker_->snapshots(false); }
std::vector<TaskSnapshot> Engine::pollEvents() { return worker_->snapshots(true); }

std::uint64_t Engine::aggregateDownloadRate() const {
    Bytes rate = 0;
    for (const auto& task : snapshot()) rate += task.downloadRate;
    return rate;
}

void Engine::shutdown() { worker_->shutdown(); }

}
