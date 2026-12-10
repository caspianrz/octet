#pragma once

#include "octet/engine.hpp"

#include <functional>

namespace octet::torrent {

enum class Action { Pause, Resume, Cancel, Retry, Remove, Recheck, Reannounce };

class Backend {
public:
    using Publish = std::function<void(const TaskSnapshot&)>;

    using Forget = std::function<void(const TaskId&)>;

    Backend(const EngineConfig& config, Publish publish, Forget forget, bool networkAllowed);
    ~Backend();

    void add(TorrentRequest request);
    void networkAllowed(bool allowed);
    void configure(TorrentSessionOptions options);
    bool command(const TaskId& id, Action action, bool deleteFiles);
    void priorities(const TaskId& id, const std::vector<std::pair<int, FilePriority>>& priorities);
    void options(const TaskId& id, TorrentOptions options);
    std::shared_ptr<const TorrentDetails> details(const TaskId& id, bool includePeers);
    unsigned tick(unsigned activeHttp);
    void shutdown();

private:
    class Session;
    std::unique_ptr<Session> session_;
};

}
