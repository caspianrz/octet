#include "backend.hpp"

#include <libtorrent/alert_types.hpp>
#include <libtorrent/extensions.hpp>
#include <libtorrent/hex.hpp>
#include <libtorrent/load_torrent.hpp>
#include <libtorrent/magnet_uri.hpp>
#include <libtorrent/peer_info.hpp>
#include <libtorrent/read_resume_data.hpp>
#include <libtorrent/session.hpp>
#include <libtorrent/write_resume_data.hpp>

#include <algorithm>
#include <deque>
#include <fstream>
#include <limits>
#include <map>
#include <set>

namespace octet::torrent {
namespace lt = libtorrent;
namespace fs = std::filesystem;
using Clock = std::chrono::steady_clock;
using namespace std::chrono_literals;

namespace {

constexpr std::size_t metadataLimit = 8 * 1024 * 1024;
constexpr std::size_t resumeLimit = 24 * 1024 * 1024;
constexpr int fileLimit = 10000;
constexpr lt::download_priority_t priorityValues[] = {
    lt::dont_download, lt::low_priority, lt::default_priority, lt::top_priority
};

int limit(unsigned value) {
    return static_cast<int>(std::min(value, static_cast<unsigned>(std::numeric_limits<int>::max())));
}

std::uint64_t bytes(std::int64_t value) {
    return static_cast<std::uint64_t>(std::max<std::int64_t>(0, value));
}

bool matching(const lt::info_hash_t& a, const lt::info_hash_t& b) {
    return (a.has_v1() && b.has_v1() && a.v1 == b.v1) ||
           (a.has_v2() && b.has_v2() && a.v2 == b.v2);
}

bool validId(std::string_view id) {
    return !id.empty() && id.size() <= 128 &&
        id.find_first_not_of("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-") == id.npos;
}

bool safeMetadata(const lt::torrent_info& info) {
    const auto& files = info.files();
    if (files.num_files() > fileLimit) return false;
    std::set<fs::path> paths;
    for (const auto i : files.file_range()) {
        if (files.file_flags(i) & lt::file_storage::flag_symlink) return false;
        fs::path path(files.file_path(i));
        if (path.empty() || path.has_root_path() || path.native().size() > 4096 ||
            path.native().find('\0') != std::string::npos) return false;
        for (const auto& part : path) {
            if (part.empty() || part == "." || part == "..") return false;
        }
        if (!paths.insert(std::move(path)).second) return false;
    }
    for (const auto& path : paths) {
        for (auto parent = path.parent_path(); !parent.empty(); parent = parent.parent_path()) {
            if (paths.contains(parent)) return false;
        }
    }
    return true;
}

bool safeStorage(const fs::path& path) {
    if (!fs::is_directory(fs::symlink_status(path))) return false;
    for (const auto& file : fs::recursive_directory_iterator(path)) {
        const auto status = file.symlink_status();
        if (!fs::is_directory(status) &&
            (!fs::is_regular_file(status) || fs::hard_link_count(file.path()) != 1)) return false;
    }
    return true;
}

lt::settings_pack settings(const TorrentSessionOptions& options, bool online) {
    auto result = lt::min_memory_usage();
    result.set_bool(lt::settings_pack::enable_dht, online && options.dht);
    result.set_bool(lt::settings_pack::enable_lsd, online && options.lsd);
    result.set_bool(lt::settings_pack::enable_incoming_tcp, online);
    result.set_bool(lt::settings_pack::enable_incoming_utp, online);
    result.set_bool(lt::settings_pack::enable_outgoing_tcp, online);
    result.set_bool(lt::settings_pack::enable_outgoing_utp, online);
    result.set_bool(lt::settings_pack::enable_upnp, false);
    result.set_bool(lt::settings_pack::enable_natpmp, false);
    result.set_bool(lt::settings_pack::validate_https_trackers, true);
    result.set_bool(lt::settings_pack::ssrf_mitigation, true);
    result.set_int(lt::settings_pack::connections_limit, std::clamp(limit(options.connections), 1, 1000));
    result.set_int(lt::settings_pack::download_rate_limit, limit(options.downloadLimit));
    result.set_int(lt::settings_pack::upload_rate_limit, limit(options.uploadLimit));
    result.set_int(lt::settings_pack::max_metadata_size, metadataLimit);
    result.set_int(lt::settings_pack::min_reconnect_time, 5);
    result.set_int(lt::settings_pack::alert_queue_size, 4096);
    result.set_int(lt::settings_pack::alert_mask, static_cast<int>(static_cast<std::uint32_t>(
        lt::alert_category::error | lt::alert_category::status | lt::alert_category::storage)));
    const auto port = std::to_string(options.listenPort);
    result.set_str(lt::settings_pack::listen_interfaces, online ? "0.0.0.0:" + port + ",[::]:" + port : "");
    return result;
}

lt::add_torrent_params sourceParams(const TorrentRequest& request) {
    if (!request.metadata.empty()) {
        return lt::load_torrent_buffer(request.metadata, {
            static_cast<int>(metadataLimit), 0x200000, 64, 500000
        });
    }
    if (!request.source.starts_with("magnet:?") || request.source.size() > 32768 ||
        request.source.find('\0') != std::string::npos) {
        throw std::invalid_argument("Invalid magnet");
    }
    auto params = lt::parse_magnet_uri(request.source);
    if (!params.info_hashes.has_v1() && !params.info_hashes.has_v2()) {
        throw std::invalid_argument("Missing torrent identity");
    }
    return params;
}

lt::add_torrent_params restore(const fs::path& path, lt::add_torrent_params original) {
    std::error_code error;
    if (!fs::is_regular_file(fs::symlink_status(path, error))) return original;
    const auto size = fs::file_size(path, error);
    if (error || size > resumeLimit) return original;
    std::vector<char> buffer(size);
    std::ifstream input(path, std::ios::binary);
    if (!input.read(buffer.data(), static_cast<std::streamsize>(size))) return original;
    lt::error_code parseError;
    auto restored = lt::read_resume_data(buffer, parseError);
    const auto expected = original.ti ? original.ti->info_hashes() : original.info_hashes;
    const auto saved = restored.ti ? restored.ti->info_hashes() : restored.info_hashes;
    if (parseError || (expected.has_v1() && expected.v1 != saved.v1) ||
        (expected.has_v2() && expected.v2 != saved.v2) ||
        (restored.ti && !safeMetadata(*restored.ti))) return original;

    if (original.ti) restored.ti = std::move(original.ti);
    restored.info_hashes = saved;
    restored.renamed_files.clear();
    restored.peers.clear();
    restored.banned_peers.clear();
    if (!original.trackers.empty()) {
        restored.trackers = std::move(original.trackers);
        restored.tracker_tiers = std::move(original.tracker_tiers);
    }
    return restored;
}

ErrorCode storageError(const lt::error_code& error) {
    return error == boost::system::errc::no_space_on_device
        ? ErrorCode::StorageFull : ErrorCode::FileAccess;
}

}

class Backend::Session {
public:
    struct Task {
        TorrentOptions options;
        TaskSnapshot view;
        fs::path directory;
        lt::info_hash_t hashes;
        lt::torrent_handle handle;
        std::shared_ptr<const lt::torrent_info> metadata;
        std::vector<lt::download_priority_t> selected;
        bool wantsRun = true;
        bool running = false;
        bool awaitingSelection = false;
        bool guarded = false;
        bool pendingAdd = true;
        bool pendingRemove = false;
        bool deleteFiles = false;
        bool removingHandle = false;
        bool removedHandle = false;
        bool deletedFiles = false;
        ErrorCode deleteError = ErrorCode::None;
        unsigned resumeRequests = 0;
        bool finished = false;
        bool applyingPriorities = false;
        Clock::time_point reannounced{};
    };

    EngineConfig config;
    Publish publish;
    Forget forget;
    lt::session session;
    std::map<TaskId, Task> tasks;
    std::deque<TaskId> order;
    Clock::time_point sampled{};
    Clock::time_point checkpointed = Clock::now();
    unsigned pendingSaves = 0;
    bool online;

    Session(const EngineConfig& config, Publish publish, Forget forget, bool allowed)
        : config(config), publish(std::move(publish)), forget(std::move(forget)),
          session(settings(config.torrent, allowed)), online(allowed) {
        if (!online) session.pause();
    }

    Task* find(const lt::torrent_handle& handle) {
        if (handle == lt::torrent_handle{}) return nullptr;
        for (auto& [id, task] : tasks) {
            if (task.handle == handle) return &task;
        }
        return nullptr;
    }

    bool duplicate(const Task& adding, const lt::info_hash_t& hashes) {
        return std::ranges::any_of(tasks, [&](const auto& entry) {
            const auto& other = entry.second;
            return &adding != &other && other.view.state != TaskState::Failed &&
                other.view.state != TaskState::Cancelled && matching(other.hashes, hashes);
        });
    }

    void state(Task& task, TaskState next, ErrorCode error = ErrorCode::None) {
        task.view.state = next;
        task.view.error.code = error;
        if (next != TaskState::Downloading) task.view.downloadRate = 0;
        if (next != TaskState::Downloading && next != TaskState::Seeding) task.view.uploadRate = 0;
        if (next != TaskState::Downloading) task.view.remainingSeconds.reset();
        if (!task.pendingRemove) publish(task.view);
    }

    void setRunning(Task& task, bool running) {
        if (task.running == running) return;
        task.running = running;
        if (running) task.handle.resume();
        else task.handle.pause();
    }

    void fail(Task& task, ErrorCode code) {
        task.wantsRun = false;
        setRunning(task, false);
        state(task, TaskState::Failed, code);
    }

    void checkpoint(Task& task, bool flush = false) {
        if (!task.metadata || task.removingHandle || !task.handle.is_valid()) return;
        auto flags = lt::torrent_handle::save_info_dict;
        if (flush) flags |= lt::torrent_handle::flush_disk_cache;
        task.handle.save_resume_data(flags);
        ++pendingSaves;
        ++task.resumeRequests;
    }

    void writeCheckpoint(Task& task, const lt::add_torrent_params& params) {
        auto safe = params;
        safe.peers.clear();
        safe.banned_peers.clear();
        auto data = lt::write_resume_data_buf(safe);
        if (data.size() > resumeLimit) return;
        const auto temporary = task.directory / "resume.tmp";
        std::error_code error;
        fs::remove(temporary, error);
        if (error) return;
        std::ofstream output(temporary, std::ios::binary | std::ios::trunc);
        output.write(data.data(), static_cast<std::streamsize>(data.size()));
        output.close();
        if (output) fs::rename(temporary, task.directory / "resume", error);
    }

    void metadata(Task& task, std::shared_ptr<const lt::torrent_info> info) {
        if (!info || task.metadata || task.view.state == TaskState::Failed) return;
        const auto hashes = info->info_hashes();
        const bool safe = safeMetadata(*info);
        if (!safe || duplicate(task, hashes)) {
            const auto error = safe ? ErrorCode::DuplicateTorrent : ErrorCode::InvalidTorrent;
            fail(task, error);
            session.remove_torrent(task.handle);
            task.handle = {};
            return;
        }
        task.hashes = hashes;
        task.metadata = std::move(info);
        task.view.displayName = task.metadata->name();
        const auto& files = task.metadata->files();
        task.selected = task.handle.get_file_priorities();
        task.selected.resize(files.num_files(), lt::default_priority);
        for (const auto index : files.file_range()) {
            auto& priority = task.selected[static_cast<int>(index)];
            if (files.file_flags(index) & lt::file_storage::flag_pad_file) priority = lt::dont_download;
            else if (task.guarded && !task.awaitingSelection) priority = lt::default_priority;
        }
        if (task.awaitingSelection) {
            std::ranges::fill(task.selected, lt::dont_download);
            setRunning(task, false);
            state(task, TaskState::AwaitingFileSelection);
        } else if (task.guarded) {
            applyPriorities(task);
        }
        checkpoint(task);
    }

    void applyPriorities(Task& task) {
        setRunning(task, false);
        task.applyingPriorities = true;
        task.handle.prioritize_files(task.selected);
    }

    void reconcilePriorities(Task& task) {
        if (!task.applyingPriorities || task.handle.get_file_priorities() != task.selected) return;
        task.applyingPriorities = false;
        if (!task.awaitingSelection) {
            task.guarded = false;
            task.handle.unset_flags(lt::torrent_flags::upload_mode | lt::torrent_flags::default_dont_download);
        }
        checkpoint(task);
    }

    void update(Task& task, const lt::torrent_status& status) {
        if (task.pendingRemove || task.view.state == TaskState::Failed ||
            task.view.state == TaskState::Cancelled || task.view.state == TaskState::Completed) return;
        if (status.has_metadata && !task.metadata) metadata(task, task.handle.torrent_file());
        if (!task.handle.is_valid()) return;
        if (status.errc) {
            fail(task, storageError(status.errc));
            return;
        }
        if (task.metadata && !task.awaitingSelection && status.total_wanted > 0) {
            task.view.totalBytes = bytes(status.total_wanted);
        } else {
            task.view.totalBytes.reset();
        }
        task.view.downloadedBytes = bytes(status.total_wanted_done);
        task.view.uploadedBytes = bytes(status.all_time_upload);
        task.view.downloadRate = bytes(status.download_payload_rate);
        task.view.uploadRate = bytes(status.upload_payload_rate);
        task.view.connectedPeers = std::max(status.num_peers, 0);
        task.view.connectedSeeds = std::max(status.num_seeds, 0);
        task.view.activeSeconds = bytes(status.active_duration.count());
        task.view.seedingSeconds = bytes(status.finished_duration.count());
        task.view.shareRatio = status.all_time_download > 0
            ? std::optional<double>(static_cast<double>(status.all_time_upload) / status.all_time_download)
            : std::nullopt;

        if (!task.wantsRun) {
            state(task, TaskState::Paused);
        } else if (task.awaitingSelection && task.metadata) {
            state(task, TaskState::AwaitingFileSelection);
        } else if (!online) {
            state(task, TaskState::WaitingForNetwork);
        } else if (!task.running) {
            state(task, TaskState::Queued);
        } else if (!task.metadata) {
            state(task, TaskState::FetchingMetadata);
        } else if (status.state == lt::torrent_status::checking_files ||
                   status.state == lt::torrent_status::checking_resume_data) {
            state(task, TaskState::Checking);
        } else if (status.is_finished && status.total_wanted > 0 &&
                   status.total_wanted_done >= status.total_wanted) {
            task.finished = true;
            const auto& options = task.options;
            if (!options.seed ||
                (options.ratioLimit && task.view.shareRatio >= options.ratioLimit) ||
                (options.seedSeconds && task.view.seedingSeconds >= *options.seedSeconds)) {
                task.wantsRun = false;
                setRunning(task, false);
                checkpoint(task, true);
                state(task, TaskState::Completed);
            } else {
                state(task, TaskState::Seeding);
            }
        } else {
            task.finished = false;
            if (task.view.downloadRate && task.view.totalBytes &&
                task.view.downloadedBytes < *task.view.totalBytes) {
                task.view.remainingSeconds = 1 + (*task.view.totalBytes - task.view.downloadedBytes - 1) /
                    task.view.downloadRate;
            } else {
                task.view.remainingSeconds.reset();
            }
            state(task, TaskState::Downloading);
        }
    }

    void onAdded(const lt::add_torrent_alert& alert) {
        const auto* id = alert.params.userdata.get<TaskId>();
        if (!id) return;
        const auto entry = tasks.find(*id);
        if (entry == tasks.end()) return;
        auto& task = entry->second;
        task.pendingAdd = false;
        if (alert.error) {
            if (!task.pendingRemove && task.view.state != TaskState::Cancelled) {
                fail(task, alert.error == lt::errors::duplicate_torrent
                    ? ErrorCode::DuplicateTorrent : ErrorCode::InvalidTorrent);
            }
            return;
        }
        task.handle = alert.handle;
        if (!task.pendingRemove) metadata(task, task.handle.torrent_file());
    }

    void alerts() {
        std::vector<lt::alert*> batch;
        session.pop_alerts(&batch);
        for (const auto* alert : batch) {
            if (const auto* added = lt::alert_cast<lt::add_torrent_alert>(alert)) {
                onAdded(*added);
            } else if (const auto* updates = lt::alert_cast<lt::state_update_alert>(alert)) {
                for (const auto& status : updates->status) {
                    if (auto* task = find(status.handle)) update(*task, status);
                }
            } else if (const auto* saved = lt::alert_cast<lt::save_resume_data_alert>(alert)) {
                if (pendingSaves) --pendingSaves;
                if (auto* task = find(saved->handle)) {
                    if (task->resumeRequests) --task->resumeRequests;
                    if (!task->deleteFiles) writeCheckpoint(*task, saved->params);
                }
            } else if (const auto* failed = lt::alert_cast<lt::save_resume_data_failed_alert>(alert)) {
                if (pendingSaves) --pendingSaves;
                if (auto* task = find(failed->handle); task && task->resumeRequests) --task->resumeRequests;
            } else if (const auto* removed = lt::alert_cast<lt::torrent_removed_alert>(alert)) {
                if (auto* task = find(removed->handle)) task->removedHandle = true;
            } else if (const auto* deleted = lt::alert_cast<lt::torrent_deleted_alert>(alert)) {
                if (auto* task = find(deleted->handle)) task->deletedFiles = true;
            } else if (const auto* error = lt::alert_cast<lt::torrent_delete_failed_alert>(alert)) {
                if (auto* task = find(error->handle)) task->deleteError = storageError(error->error);
            } else if (const auto* received = lt::alert_cast<lt::metadata_received_alert>(alert)) {
                if (auto* task = find(received->handle); task && !task->pendingRemove) {
                    metadata(*task, task->handle.torrent_file());
                }
            } else if (const auto* error = lt::alert_cast<lt::file_error_alert>(alert)) {
                if (auto* task = find(error->handle); task && !task->pendingRemove) {
                    fail(*task, storageError(error->error));
                }
            } else if (const auto* finished = lt::alert_cast<lt::torrent_finished_alert>(alert)) {
                if (auto* task = find(finished->handle)) checkpoint(*task, true);
            }
        }
        for (auto i = tasks.begin(); i != tasks.end();) {
            auto& task = i->second;
            if (!task.pendingRemove || task.pendingAdd || task.resumeRequests) {
                ++i;
                continue;
            }
            if (!task.removingHandle && task.handle.is_valid()) {
                task.removingHandle = true;
                // With no metadata libtorrent has no known payload to delete.
                task.deletedFiles = !task.metadata;
                session.remove_torrent(task.handle, task.deleteFiles && task.metadata
                    ? lt::session::delete_files : lt::remove_flags_t{});
            }
            if (task.removingHandle && (!task.removedHandle ||
                (task.deleteFiles && !task.deletedFiles && task.deleteError == ErrorCode::None))) {
                ++i;
                continue;
            }
            if (task.deleteFiles && task.deleteError == ErrorCode::None && !task.directory.empty()) {
                std::error_code error;
                // Remove only the task-owned directory, after libtorrent has stopped using it.
                fs::remove_all(task.directory, error);
                if (error) task.deleteError = ErrorCode::FileAccess;
            }
            if (task.deleteError != ErrorCode::None) {
                task.pendingRemove = false;
                task.handle = {};
                task.removingHandle = false;
                fail(task, task.deleteError);
                ++i;
                continue;
            }
            std::erase(order, i->first);
            forget(i->first);
            i = tasks.erase(i);
        }
    }
};

Backend::Backend(const EngineConfig& config, Publish publish, Forget forget, bool allowed)
    : session_(std::make_unique<Session>(config, std::move(publish), std::move(forget), allowed)) {}

Backend::~Backend() = default;

void Backend::add(TorrentRequest request) {
    auto& owner = *session_;
    auto& task = owner.tasks.try_emplace(request.id).first->second;
    task.view.id = request.id;
    task.view.protocol = Protocol::BitTorrent;
    task.view.sourceUrl = request.source;
    task.view.displayName = request.displayName;
    task.options = request.options;
    task.awaitingSelection = request.options.selectFiles;
    auto errorCode = ErrorCode::InvalidTorrent;
    try {
        if (!validId(request.id) || request.metadata.size() > metadataLimit) {
            throw std::invalid_argument("Invalid torrent request");
        }
        auto params = sourceParams(request);
        if (params.ti && !safeMetadata(*params.ti)) throw std::invalid_argument("Unsafe torrent paths");
        task.hashes = params.ti ? params.ti->info_hashes() : params.info_hashes;
        if (owner.duplicate(task, task.hashes)) {
            errorCode = ErrorCode::DuplicateTorrent;
            throw std::invalid_argument("Duplicate torrent");
        }

        errorCode = ErrorCode::FileAccess;
        const auto directory = owner.config.destination / ("torrent-" + request.id);
        fs::create_directory(directory);
        if (!fs::is_directory(fs::symlink_status(directory))) throw std::runtime_error("Unsafe directory");
        const auto payload = directory / "data";
        fs::create_directory(payload);
        if (!safeStorage(payload)) throw std::runtime_error("Unsafe storage");
        task.directory = directory;
        task.view.destination = payload;
        params = restore(task.directory / "resume", std::move(params));
        if (params.ti && owner.duplicate(task, params.ti->info_hashes())) {
            errorCode = ErrorCode::DuplicateTorrent;
            throw std::invalid_argument("Duplicate torrent");
        }

        if (params.ti && !params.file_priorities.empty()) {
            task.awaitingSelection = !std::ranges::any_of(params.file_priorities, [](auto p) {
                return p > lt::dont_download;
            });
        }
        task.guarded = !params.ti || task.awaitingSelection;
        if (!params.name.empty()) task.view.displayName = params.name;
        if (params.ti) task.view.displayName = params.ti->name();
        params.save_path = payload.string();
        params.userdata = &task.view.id;
        params.flags = lt::torrent_flags::paused | lt::torrent_flags::update_subscribe |
            lt::torrent_flags::duplicate_is_error | lt::torrent_flags::apply_ip_filter;
        if (task.guarded) params.flags |= lt::torrent_flags::upload_mode | lt::torrent_flags::default_dont_download;
        if (task.awaitingSelection && params.ti) params.file_priorities.assign(params.ti->num_files(), lt::dont_download);
        if (task.options.sequential) params.flags |= lt::torrent_flags::sequential_download;
        if (!owner.config.torrent.pex) params.flags |= lt::torrent_flags::disable_pex;
        params.max_connections = std::clamp(limit(task.options.connections), 1, 1000);
        params.download_limit = limit(task.options.downloadLimit);
        params.upload_limit = limit(task.options.uploadLimit);
        owner.order.push_back(request.id);
        owner.session.async_add_torrent(std::move(params));
        owner.state(task, owner.online ? TaskState::Queued : TaskState::WaitingForNetwork);
    } catch (const std::exception&) {
        task.pendingAdd = false;
        owner.fail(task, errorCode);
    }
}

void Backend::networkAllowed(bool allowed) {
    auto& owner = *session_;
    if (owner.online == allowed) return;
    owner.online = allowed;
    if (!allowed) owner.session.pause();
    owner.session.apply_settings(settings(owner.config.torrent, allowed));
    if (allowed) owner.session.resume();
    for (auto& [id, task] : owner.tasks) {
        if (!allowed) owner.setRunning(task, false);
        if (!task.pendingRemove && task.wantsRun && (!task.awaitingSelection || !task.metadata)) {
            owner.state(task, allowed ? TaskState::Queued : TaskState::WaitingForNetwork);
        }
    }
}

void Backend::configure(TorrentSessionOptions options) {
    auto& owner = *session_;
    owner.config.torrent = options;
    owner.session.apply_settings(settings(options, owner.online));
    const auto flag = lt::torrent_flags::disable_pex;
    for (auto& [id, task] : owner.tasks) {
        if (task.handle.is_valid()) task.handle.set_flags(options.pex ? lt::torrent_flags_t{} : flag, flag);
    }
}

bool Backend::command(const TaskId& id, Action action, bool deleteFiles) {
    auto& owner = *session_;
    const auto entry = owner.tasks.find(id);
    if (entry == owner.tasks.end()) return false;
    auto& task = entry->second;
    if (task.pendingRemove) return true;
    const auto state = task.view.state;
    switch (action) {
        case Action::Pause:
            if (state == TaskState::Failed || state == TaskState::Completed || state == TaskState::Cancelled) break;
            task.wantsRun = false;
            owner.setRunning(task, false);
            owner.checkpoint(task, true);
            owner.state(task, TaskState::Paused);
            break;
        case Action::Resume:
            if (state != TaskState::Paused) break;
            task.wantsRun = true;
            owner.state(task, TaskState::Queued);
            break;
        case Action::Retry:
            if (state != TaskState::Failed || !task.handle.is_valid()) break;
            task.handle.clear_error();
            task.wantsRun = true;
            owner.state(task, TaskState::Queued);
            break;
        case Action::Cancel:
            if (state == TaskState::Completed) break;
            task.wantsRun = false;
            owner.setRunning(task, false);
            owner.checkpoint(task, true);
            owner.state(task, TaskState::Cancelled, ErrorCode::Cancelled);
            break;
        case Action::Remove:
            task.wantsRun = false;
            owner.setRunning(task, false);
            task.pendingRemove = true;
            task.deleteFiles = deleteFiles;
            task.deleteError = ErrorCode::None;
            if (!deleteFiles) owner.checkpoint(task, true);
            break;
        case Action::Recheck:
            if (task.metadata && task.handle.is_valid() && state != TaskState::Cancelled) task.handle.force_recheck();
            break;
        case Action::Reannounce:
            if (task.running && Clock::now() - task.reannounced >= 60s) {
                task.handle.force_reannounce();
                task.reannounced = Clock::now();
            }
            break;
    }
    return true;
}

void Backend::priorities(const TaskId& id, const std::vector<std::pair<int, FilePriority>>& changes) {
    auto& owner = *session_;
    const auto entry = owner.tasks.find(id);
    if (entry == owner.tasks.end()) return;
    auto& task = entry->second;
    if (!task.metadata || !task.handle.is_valid() || task.pendingRemove ||
        task.view.state == TaskState::Cancelled) return;
    const auto& files = task.metadata->files();
    for (const auto& [index, priority] : changes) {
        if (index < 0 || index >= files.num_files() || static_cast<unsigned>(priority) >= std::size(priorityValues) ||
            (files.file_flags(lt::file_index_t(index)) & lt::file_storage::flag_pad_file)) return;
    }
    for (const auto& [index, priority] : changes) {
        task.selected[index] = priorityValues[static_cast<unsigned>(priority)];
    }
    task.awaitingSelection = true;
    for (const auto index : files.file_range()) {
        if (!(files.file_flags(index) & lt::file_storage::flag_pad_file) &&
            task.selected[static_cast<int>(index)] > lt::dont_download) {
            task.awaitingSelection = false;
            break;
        }
    }
    owner.applyPriorities(task);
    if (task.awaitingSelection) {
        task.handle.set_flags(lt::torrent_flags::upload_mode);
        owner.setRunning(task, false);
        owner.state(task, TaskState::AwaitingFileSelection);
    } else {
        task.finished = false;
        owner.state(task, task.wantsRun ? TaskState::Queued : TaskState::Paused);
    }
}

void Backend::options(const TaskId& id, TorrentOptions options) {
    const auto entry = session_->tasks.find(id);
    if (entry == session_->tasks.end()) return;
    auto& task = entry->second;
    if (!task.handle.is_valid() || task.pendingRemove) return;
    task.options = options;
    task.handle.set_flags(options.sequential ? lt::torrent_flags::sequential_download : lt::torrent_flags_t{},
                          lt::torrent_flags::sequential_download);
    task.handle.set_download_limit(limit(options.downloadLimit));
    task.handle.set_upload_limit(limit(options.uploadLimit));
    task.handle.set_max_connections(std::clamp(limit(options.connections), 1, 1000));
}

std::shared_ptr<const TorrentDetails> Backend::details(const TaskId& id, bool includePeers) {
    const auto entry = session_->tasks.find(id);
    if (entry == session_->tasks.end()) return {};
    auto& task = entry->second;
    auto detail = std::make_shared<TorrentDetails>();
    if (task.hashes.has_v1()) detail->v1 = lt::aux::to_hex({task.hashes.v1.data(), 20});
    if (task.hashes.has_v2()) detail->v2 = lt::aux::to_hex({task.hashes.v2.data(), 32});
    if (!task.handle.is_valid() || task.pendingRemove) return detail;
    if (task.metadata) {
        const auto& info = *task.metadata;
        detail->size = bytes(info.total_size());
        detail->pieces = info.num_pieces();
        detail->pieceSize = info.piece_length();
        detail->privateTorrent = info.priv();
        detail->sequential = task.options.sequential;
        const auto& files = info.files();
        std::vector<std::int64_t> progress;
        task.handle.file_progress(progress, lt::torrent_handle::piece_granularity);
        for (const auto index : files.file_range()) {
            if (files.file_flags(index) & lt::file_storage::flag_pad_file) continue;
            const auto i = static_cast<int>(index);
            const auto selected = task.selected[i];
            const auto priority = selected == lt::dont_download ? FilePriority::Skip :
                selected < lt::default_priority ? FilePriority::Low :
                selected > lt::default_priority ? FilePriority::High : FilePriority::Normal;
            detail->files.push_back({i, files.file_path(index), bytes(files.file_size(index)),
                i < static_cast<int>(progress.size()) ? bytes(progress[i]) : 0, priority});
        }
    }
    if (includePeers) {
        for (const auto& tracker : task.handle.trackers()) {
            // Path, query, credentials and fragments can contain passkeys.
            const auto scheme = tracker.url.find("://");
            if (scheme == std::string::npos) continue;
            const auto begin = scheme + 3;
            const auto end = tracker.url.find_first_of("/?#", begin);
            const auto host = tracker.url.substr(begin, end - begin);
            if (!host.empty() && host.find('@') == std::string::npos) {
                detail->trackers.push_back(tracker.url.substr(0, begin) + host);
            }
            if (detail->trackers.size() == 128) break;
        }
        std::vector<lt::peer_info> peers;
        task.handle.get_peer_info(peers);
        for (const auto& peer : peers) {
            detail->peers.push_back({peer.ip.address().to_string(), peer.client.substr(0, 256),
                peer.payload_down_speed, peer.payload_up_speed, peer.progress,
                bool(peer.flags & (lt::peer_info::rc4_encrypted | lt::peer_info::plaintext_encrypted))});
            if (detail->peers.size() == 128) break;
        }
    }
    return detail;
}

unsigned Backend::tick(unsigned activeHttp) {
    auto& owner = *session_;
    owner.alerts();
    unsigned active = 0;
    unsigned seeds = 0;
    const auto total = owner.config.activeDownloads;
    const auto capacity = total - std::min(activeHttp, total);
    const auto downloads = std::min({capacity, owner.config.torrent.activeDownloads, total > 1 ? total - 1 : total});
    for (const auto& id : owner.order) {
        auto& task = owner.tasks.at(id);
        if (!task.handle.is_valid() || task.pendingRemove) continue;
        owner.reconcilePriorities(task);
        const bool eligible = owner.online && task.wantsRun && !task.applyingPriorities && (!task.awaitingSelection || !task.metadata);
        const bool run = eligible && (task.finished ? seeds < owner.config.torrent.activeSeeds : active < downloads);
        owner.setRunning(task, run);
        if (!run) continue;
        if (task.finished) ++seeds;
        else ++active;
    }

    const auto now = Clock::now();
    if (now - owner.sampled >= 250ms) {
        owner.session.post_torrent_updates(lt::status_flags_t{});
        owner.sampled = now;
    }
    if (now - owner.checkpointed >= 30s) {
        for (auto& [id, task] : owner.tasks) {
            if (task.running) owner.checkpoint(task);
        }
        owner.checkpointed = now;
    }
    return active;
}

void Backend::shutdown() {
    auto& owner = *session_;
    for (auto& [id, task] : owner.tasks) {
        owner.setRunning(task, false);
        owner.checkpoint(task, true);
    }
    const auto deadline = Clock::now() + 2s;
    while (owner.pendingSaves && Clock::now() < deadline) {
        owner.session.wait_for_alert(50ms);
        owner.alerts();
    }
}

}
