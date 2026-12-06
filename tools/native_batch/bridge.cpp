// SPDX-License-Identifier: GPL-3.0-only
// Experimental addon for the exact, pinned Fcitx5 Android 0.1.3 runtime.
// PinyinState's definition comes from the matching upstream source, never a
// guessed memory offset. Do not use against another runtime revision.
#include <algorithm>
#include <array>
#include <chrono>
#include <cstdint>
#include <string>
#include <string_view>
#include <fcitx/addonfactory.h>
#include <fcitx/addonmanager.h>
#include <fcitx/event.h>
#include <fcitx/inputcontextmanager.h>
#include <fcitx/instance.h>
#include "pinyin.h"

namespace {
fcitx::Instance *engine = nullptr;
std::array<int64_t, 7> counters{}; // attempts, hits, letters, type ns, UI ns, errors, unsupported
int64_t now() {
    return std::chrono::duration_cast<std::chrono::nanoseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
}
class BatchAddon final : public fcitx::AddonInstance {
public:
    explicit BatchAddon(fcitx::AddonManager *manager) {engine=manager->instance();}
    ~BatchAddon() override {engine=nullptr;}
};
class BatchFactory final : public fcitx::AddonFactory {
public:
    fcitx::AddonInstance *create(fcitx::AddonManager *manager) override {return new BatchAddon(manager);}
};
}

extern "C" __attribute__((visibility("default"))) fcitx::AddonFactory *fcitx_addon_factory_instance_kongyebatch() {
    static BatchFactory factory;
    return &factory;
}

// Called exclusively from the same native owner thread as all Fcitx access.
// 0 = unsupported, untouched. 1 = appended. -1 = caller must reset/replay.
extern "C" __attribute__((visibility("default"))) int kongye_batch_append(const char *before, const char *suffix) noexcept {
    counters[0]++;
    bool changed=false;
    try {
        if(!engine || !before || !suffix) {counters[6]++;return 0;}
        const std::string old(before), append(suffix);
        auto *ic=engine->inputContextManager().lastFocusedInputContext();
        if(!ic || !ic->hasFocus() || (ic->program()!="com.kongye.keyboard.batchlab" && ic->program()!="com.kongye.keyboard")) {counters[6]++;return 0;}
        auto *state=ic->propertyAs<fcitx::PinyinState>("pinyinState");
        if(!state || state->mode_!=fcitx::PinyinMode::Normal || append.size()<2 || old.size()+append.size()>128 ||
           !std::all_of(append.begin(),append.end(),[](char c){return c>='a'&&c<='z';}) ||
           old.empty() && std::string_view("iuv").find(append.front())!=std::string_view::npos) {
            counters[6]++;return 0;
        }
        auto &context=state->context_;
        if(context.useShuangpin() || context.selectedLength()!=0 || context.cursor()!=context.size() || context.userInput()!=old) {
            counters[6]++;return 0;
        }
        const auto start=now();changed=true;
        if(!context.type(std::string_view(append)) || context.userInput()!=old+append) {counters[5]++;return -1;}
        const auto typed=now();
        // End is a standard no-text-change event. The unmodified pinyin engine
        // refreshes its own preedit/candidate objects through its usual path.
        fcitx::KeyEvent event(ic,fcitx::Key(FcitxKey_End));
        ic->keyEvent(event);
        const auto finished=now();
        if(!event.accepted() || context.userInput()!=old+append || context.cursor()!=context.size()) {counters[5]++;return -1;}
        counters[1]++;counters[2]+=append.size();counters[3]+=typed-start;counters[4]+=finished-typed;
        return 1;
    }catch(...) {counters[5]++;return changed ? -1 : 0;}
}

extern "C" __attribute__((visibility("default"))) const int64_t *kongye_batch_stats() noexcept {return counters.data();}

extern "C" __attribute__((visibility("default"))) int kongye_batch_abi() noexcept {return 1;}
