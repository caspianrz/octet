#include "octet/engine.hpp"

namespace octet {

std::string_view Engine::version() noexcept {
    return OCTET_VERSION;
}

std::string_view stateName(TaskState state) noexcept {
    switch (state) {
        case TaskState::FetchingMetadata: return "FETCHING_METADATA";
        case TaskState::AwaitingFileSelection: return "AWAITING_FILE_SELECTION";
        case TaskState::Checking: return "CHECKING";
        case TaskState::Seeding: return "SEEDING";
        case TaskState::WaitingForNetwork: return "WAITING_FOR_NETWORK";
        case TaskState::Queued: return "QUEUED";
        case TaskState::Resolving: return "RESOLVING";
        case TaskState::Downloading: return "DOWNLOADING";
        case TaskState::Paused: return "PAUSED";
        case TaskState::Retrying: return "RETRYING";
        case TaskState::Finalizing: return "FINALIZING";
        case TaskState::Completed: return "COMPLETED";
        case TaskState::Failed: return "FAILED";
        case TaskState::Cancelled: return "CANCELLED";
    }
    return "FAILED";
}

}
