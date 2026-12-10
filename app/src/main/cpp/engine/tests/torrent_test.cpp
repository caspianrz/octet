#include "octet/engine.hpp"

#include <libtorrent/create_torrent.hpp>
#include <libtorrent/load_torrent.hpp>
#include <libtorrent/magnet_uri.hpp>
#include <libtorrent/session.hpp>

#include <algorithm>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <thread>
#include <unistd.h>

namespace {

namespace fs = std::filesystem;
namespace lt = libtorrent;
using namespace std::chrono_literals;
using octet::TaskState;

void require(bool condition, std::string_view message) {
    if (!condition) throw std::runtime_error(std::string(message));
}

struct Workspace {
    fs::path root;
    Workspace() {
        auto pattern = (fs::temp_directory_path() / "octet-torrent-XXXXXX").string();
        if (!mkdtemp(pattern.data())) throw std::runtime_error("Cannot create test directory");
        root = pattern;
    }
    ~Workspace() {
        std::error_code error;
        fs::remove_all(root, error);
    }
};

template <typename Predicate>
void await(Predicate predicate, std::string_view message) {
    const auto deadline = std::chrono::steady_clock::now() + 16s;
    while (std::chrono::steady_clock::now() < deadline) {
        if (predicate()) return;
        std::this_thread::sleep_for(50ms);
    }
    throw std::runtime_error(std::string(message));
}

std::string payload(unsigned salt) {
    std::string data(240000, '\0');
    for (std::size_t i = 0; i < data.size(); ++i) data[i] = static_cast<char>((i * 13 + i / 127 + salt) % 251);
    return data;
}

void write(const fs::path& path, const std::string& data) {
    fs::create_directories(path.parent_path());
    std::ofstream output(path, std::ios::binary);
    output << data;
    require(static_cast<bool>(output), "Could not write fixture");
}

std::string read(const fs::path& path) {
    std::ifstream input(path, std::ios::binary);
    return {std::istreambuf_iterator<char>(input), std::istreambuf_iterator<char>()};
}

octet::TaskSnapshot waitFor(octet::Engine& engine, const std::string& id, TaskState state) {
    octet::TaskSnapshot result;
    try {
        await([&] {
        for (const auto& task : engine.snapshot()) {
            if (task.id != id) continue;
            result = task;
            if (task.state == TaskState::Failed && state != TaskState::Failed) {
                throw std::runtime_error(id + " failed: " + std::to_string(static_cast<int>(task.error.code)));
            }
            return task.state == state;
        }
        return false;
    }, id + " did not reach " + std::string(octet::stateName(state)) +
        "");
    } catch (const std::exception&) {
        std::cerr << "Last state " << octet::stateName(result.state) << ", peers " << result.connectedPeers
                  << ", bytes " << result.downloadedBytes << "/" << result.totalBytes.value_or(0) << '\n';
        throw;
    }
    return result;
}

lt::settings_pack seedSettings() {
    lt::settings_pack settings;
    settings.set_str(lt::settings_pack::listen_interfaces, "127.0.0.1:0");
    settings.set_bool(lt::settings_pack::enable_dht, false);
    settings.set_bool(lt::settings_pack::enable_lsd, false);
    settings.set_bool(lt::settings_pack::enable_upnp, false);
    settings.set_bool(lt::settings_pack::enable_natpmp, false);
    return settings;
}

void transfer(const fs::path& root, lt::create_flags_t flags, bool multiple) {
    std::cerr << "Testing " << root.filename() << "\n";
    const auto seeding = root / "seeder";
    const auto destination = root / "downloads";
    fs::create_directories(destination);
    const auto wanted = multiple ? "fixture/nested/wanted.bin" : "fixture.bin";
    const auto unwanted = "fixture/skip.bin";
    const auto data = payload(50);
    write(seeding / wanted, data);
    lt::file_storage files;
    files.add_file(wanted, data.size());
    if (multiple) {
        auto skip = payload(99);
        write(seeding / unwanted, skip);
        files.add_file(unwanted, skip.size());
    }
    lt::create_torrent fixture(files, 16384, flags);
    lt::set_piece_hashes(fixture, seeding.string());
    const auto metadata = fixture.generate_buf();
    auto params = lt::load_torrent_buffer(metadata);
    const auto magnet = lt::make_magnet_uri(params);
    params.save_path = seeding.string();
    params.flags &= ~(lt::torrent_flags::auto_managed | lt::torrent_flags::paused);
    params.flags |= lt::torrent_flags::seed_mode;
    lt::session seeder(seedSettings());
    const auto source = seeder.add_torrent(std::move(params));
    await([&] { return seeder.listen_port() > 0 && source.status().is_seeding; }, "Seeder did not listen");

    octet::EngineConfig config;
    config.destination = destination;
    config.torrent.dht = false;
    config.torrent.pex = false;
    const auto direct = magnet + "&x.pe=127.0.0.1:" + std::to_string(seeder.listen_port());
    octet::TorrentRequest request{"fixture", direct, "Fixture", {}, {.selectFiles = true}};
    const auto saved = destination / "torrent-fixture" / "resume";
    {
        octet::Engine engine(config);
        require(engine.addTorrent({"bad", "magnet:?xt=invalid", "Invalid", {}, {}}), "Invalid command rejected synchronously");
        require(waitFor(engine, "bad", TaskState::Failed).error.code == octet::ErrorCode::InvalidTorrent,
                "Invalid magnet error mapping");
        require(engine.addTorrent(request), "Magnet command rejected");
        const auto selecting = waitFor(engine, "fixture", TaskState::AwaitingFileSelection);
        require(selecting.downloadedBytes == 0 && !fs::exists(selecting.destination / wanted), "Payload written before selection");
        require(engine.requestTorrentDetails("fixture", true), "Cannot request files");
        std::shared_ptr<const octet::TorrentDetails> detail;
        await([&] { detail = engine.torrentDetails("fixture"); return detail && !detail->files.empty(); }, "Missing file list");
        require(detail->files.size() == (multiple ? 2 : 1), "Incorrect file count");
        require(!detail->v1.empty() == (flags != lt::create_torrent::v2_only), "Incorrect v1 identity");
        require(!detail->v2.empty() == (flags != lt::create_torrent::v1_only), "Incorrect v2 identity");
        require(engine.addTorrent({"duplicate", "content://fixture", "Duplicate", metadata, {}}), "Duplicate command rejected");
        require(waitFor(engine, "duplicate", TaskState::Failed).error.code == octet::ErrorCode::DuplicateTorrent,
                "Duplicate torrent was accepted");
        require(engine.pause("fixture"), "Cannot pause");
        waitFor(engine, "fixture", TaskState::Paused);
        const auto chosen = std::ranges::find_if(detail->files, [&](const auto& file) { return file.path == wanted; });
        require(chosen != detail->files.end(), "Missing selected fixture file");
        require(engine.setFilePriorities("fixture", {{chosen->index, octet::FilePriority::High}}), "Selection command rejected");
        require(engine.resume("fixture"), "Cannot resume");
        const auto finished = waitFor(engine, "fixture", TaskState::Seeding);
        require(finished.totalBytes == data.size(), "Selected size incorrect");
        require(read(finished.destination / wanted) == data, "Verified payload differs");
        if (multiple) require(!fs::exists(finished.destination / unwanted), "Unselected file was downloaded");
        engine.shutdown();
        require(fs::file_size(saved) > 0, "Resume checkpoint missing");
    }
    {
        octet::Engine engine(config);
        request.options.seed = false;
        require(engine.addTorrent(request), "Could not restore checkpoint");
        const auto restored = waitFor(engine, "fixture", TaskState::Completed);
        require(read(restored.destination / wanted) == data, "Restored payload differs");
        require(engine.remove("fixture", false), "Cannot remove");
        await([&] { return engine.snapshot().empty(); }, "Remove did not clear task");
        require(fs::exists(restored.destination / wanted), "Remove deleted payload");
    }
}

}

int main() {
    try {
        Workspace sandbox;
        transfer(sandbox.root / "v1", lt::create_torrent::v1_only, false);
        transfer(sandbox.root / "v2", lt::create_torrent::v2_only, false);
        transfer(sandbox.root / "hybrid", {}, true);
        return 0;
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
