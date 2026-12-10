#include "octet/engine.hpp"
#include "http/response.hpp"

#include <csignal>
#include <fstream>
#include <functional>
#include <iostream>
#include <limits>
#include <stdexcept>
#include <thread>
#include <sys/resource.h>

using namespace std::chrono_literals;
using octet::TaskState;

namespace {

void require(bool condition, std::string_view message) {
    if (!condition) throw std::runtime_error(std::string(message));
}

octet::TaskSnapshot waitFor(
    octet::Engine& engine, const std::string& id,
    const std::function<bool(const octet::TaskSnapshot&)>& ready, bool failOnError = true) {
    const auto deadline = std::chrono::steady_clock::now() + 20s;
    do {
        for (const auto& task : engine.snapshot()) {
            if (task.id != id) continue;
            if (ready(task)) return task;
            if (failOnError && task.state == TaskState::Failed) {
                throw std::runtime_error(id + " failed with error " +
                    std::to_string(static_cast<int>(task.error.code)) +
                    " HTTP " + std::to_string(task.error.httpStatus));
            }
        }
        std::this_thread::sleep_for(15ms);
    } while (std::chrono::steady_clock::now() < deadline);
    throw std::runtime_error("Timed out waiting for " + id);
}

octet::TaskSnapshot state(octet::Engine& engine, const std::string& id, TaskState target) {
    return waitFor(engine, id, [=](const auto& task) { return task.state == target; });
}

void verify(octet::Engine& engine, const std::string& id, std::uint64_t size, unsigned shift = 0) {
    const auto task = state(engine, id, TaskState::Completed);
    require(task.totalBytes == size && task.downloadedBytes == size, "Incorrect coverage");
    require(task.destination.filename() == "fixture.bin", "Incorrect server filename");
    std::ifstream input(task.destination, std::ios::binary);
    require(input.good(), "Cannot read output");
    for (std::uint64_t i = 0; i < size; ++i) {
        const auto expected = static_cast<int>((i * 13 + 19 + shift) % 251);
        if (input.get() != expected) throw std::runtime_error(id + " byte mismatch at " + std::to_string(i));
    }
    require(input.get() == EOF, "Unexpected trailing bytes");
    require(!std::filesystem::exists(task.destination.parent_path() / ".part"), "Partial still exists");
}

void unitChecks() {
    using namespace octet::http;
    require(split(0, 4, 1).empty(), "Zero bytes should produce no segments");
    require(split(2, 4, 1).size() == 2, "More segments than bytes");
    const auto uneven = split(11, 4, 1);
    require(uneven[0].end == 2 && uneven[3].begin == 9 && uneven[3].end == 10, "Uneven segments");
    const auto large = split(std::numeric_limits<Bytes>::max(), 4, 1);
    require(large.front().begin == 0 && large.back().end == std::numeric_limits<Bytes>::max() - 1,
            "Large range overflow");
    for (std::size_t i = 1; i < large.size(); ++i) {
        require(*large[i - 1].end + 1 == large[i].begin, "Large ranges have a gap");
    }
    require(contentRange("bytes 0-0/8")->total == 8, "Valid range rejected");
    require(!contentRange("bytes 1-0/8") && !contentRange("bytes 0-8/8") &&
            !contentRange("bytes 0-0/*") && !contentRange("bytes 0-0/18446744073709551616"),
            "Invalid range accepted");
    require(safeName("../a/b\\c") == "_a_b_c", "Unsafe filename");
    require(safeName("..") == "download", "Dot filename");
    require(dispositionName("attachment; filename=\"a;b\"") == "a;b", "Quoted filename");
    require(dispositionName("attachment; filename=a; filename*=UTF-8''%C3%A9.txt") == "é.txt", "UTF-8 filename");
}

void integration(const std::string& origin, const std::filesystem::path& directory) {
    constexpr auto small = 62391;
    constexpr auto large = 1536001;
    octet::Engine engine({directory, {}, 3, 8, 128 * 1024});
    auto add = [&](std::string id, std::string path, unsigned connections = 4) {
        octet::HttpOptions options;
        options.connections = connections;
        options.maxRetries = 1;
        require(engine.add({std::move(id), origin + path, "fallback", options}), "Cannot enqueue");
    };
    add("single", "/single", 1);
    require(!engine.add({"single", origin + "/single", "duplicate", {}}), "Duplicate task accepted");
    add("range", "/range");
    octet::HttpOptions headers;
    headers.headers.emplace_back("X-Octet-Test", "test-token");
    require(engine.add({"redirect", origin + "/redirect", "fallback", headers}), "Cannot enqueue redirect");
    verify(engine, "single", small);
    verify(engine, "range", large);
    verify(engine, "redirect", large);
    add("unknown", "/unknown");
    add("chunked", "/chunked");
    add("ignored", "/ignored");
    add("empty", "/empty");
    verify(engine, "unknown", small);
    verify(engine, "chunked", small);
    verify(engine, "ignored", small);
    verify(engine, "empty", 0);
    add("invalid", "/invalid");
    add("retry", "/retry");
    add("missing", "/missing", 1);
    require(state(engine, "missing", TaskState::Failed).error.httpStatus == 404, "Incorrect HTTP error");
    verify(engine, "invalid", large);
    verify(engine, "retry", large);
    add("manual", "/manual", 1);
    require(state(engine, "manual", TaskState::Failed).error.httpStatus == 404, "Permanent error was not reported");
    require(engine.retry("manual"), "Cannot queue manual retry");
    waitFor(engine, "manual", [](const auto& task) { return task.state != TaskState::Failed; },
            false);
    verify(engine, "manual", small);
    add("interrupt", "/interrupt", 1);
    verify(engine, "interrupt", small);
    octet::HttpOptions limited;
    limited.connections = 1;
    limited.downloadSpeedLimit = 16 * 1024;
    const auto limitStart = std::chrono::steady_clock::now();
    require(engine.add({"limited", origin + "/single", "fallback", limited}), "Cannot enqueue capped transfer");
    verify(engine, "limited", small);
    require(std::chrono::steady_clock::now() - limitStart >= 1s, "Receive speed limit was ignored");
    for (const std::string id : {"resume", "changed"}) {
        add(id, "/" + id);
        auto progress = waitFor(engine, id, [&](const auto& task) {
            return task.downloadedBytes > 0 && task.downloadedBytes < large && task.downloadRate > 0;
        });
        require(progress.remainingSeconds && progress.activeSegments > 1, "Missing transfer statistics");
        require(engine.pause(id), "Cannot queue pause");
        const auto paused = state(engine, id, TaskState::Paused);
        require(paused.downloadedBytes >= progress.downloadedBytes && paused.downloadRate == 0 &&
                paused.activeSegments == 0 && !paused.remainingSeconds, "Incorrect pause counters");
        engine.retry(id);
        std::this_thread::sleep_for(100ms);
        require(state(engine, id, TaskState::Paused).downloadedBytes == paused.downloadedBytes,
                "Invalid retry changed a paused task");
        require(engine.resume(id), "Cannot queue resume");
        verify(engine, id, large, id == "changed" ? 7 : 0);
    }
    add("cancel", "/slow");
    waitFor(engine, "cancel", [](const auto& task) { return task.downloadedBytes > 0; });
    engine.cancel("cancel");
    const auto cancelled = state(engine, "cancel", TaskState::Cancelled);
    require(cancelled.destination.empty() && cancelled.activeSegments == 0, "Cancellation kept active requests");
    require(!engine.pollEvents().empty() && engine.pollEvents().empty(), "Event batch was not consumed");
    const auto completed = state(engine, "single", TaskState::Completed);
    engine.remove("single", true);
    for (int i = 0; i < 80 && std::filesystem::exists(completed.destination); ++i) {
        std::this_thread::sleep_for(15ms);
    }
    require(!std::filesystem::exists(completed.destination), "Removing the output failed");
    add("shutdown", "/slow");
    waitFor(engine, "shutdown", [](const auto& task) { return task.downloadedBytes > 0; });
    engine.shutdown();
    require(!engine.pause("shutdown"), "Stopped engine accepted a command");
    for (const auto& entry : std::filesystem::directory_iterator(directory)) {
        require(!std::filesystem::exists(entry.path() / ".part"), "Shutdown left incomplete files");
    }
    octet::Engine broken({directory / "missing", {}});
    require(broken.add({"storage", origin + "/single", "file", {}}), "Cannot enqueue storage case");
    require(state(broken, "storage", TaskState::Failed).error.code == octet::ErrorCode::FileAccess,
            "Missing storage was not detected");

    // Force pwrite to fail after a short write without filling the host disk.
    struct rlimit original{};
    require(getrlimit(RLIMIT_FSIZE, &original) == 0, "Cannot read file size limit");
    auto limit = original;
    limit.rlim_cur = 1024;
    const auto previousSignal = std::signal(SIGXFSZ, SIG_IGN);
    require(setrlimit(RLIMIT_FSIZE, &limit) == 0, "Cannot set fixture file size limit");
    {
        octet::Engine constrained({directory, {}});
        require(constrained.add({"diskwrite", origin + "/single", "file", {}}), "Cannot enqueue write failure");
        const auto failed = state(constrained, "diskwrite", TaskState::Failed);
        require(failed.error.code == octet::ErrorCode::FileAccess && failed.downloadedBytes == 1024 &&
                failed.destination.empty(), "Partial disk write was not detected");
    }
    require(setrlimit(RLIMIT_FSIZE, &original) == 0, "Cannot restore file size limit");
    std::signal(SIGXFSZ, previousSignal);
}

}

int main(int argc, char** argv) {
    try {
        require(argc == 3, "Expected origin and output directory");
        unitChecks();
        integration(argv[1], argv[2]);
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
