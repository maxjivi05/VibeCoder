#pragma once

#include "llama.h"

#include <memory>
#include <string>

struct common_sampler;

struct SamplingOptions {
    float temp;
    float top_p;
    int top_k;
};

class ChatFormat {
public:
    static std::unique_ptr<ChatFormat> create(const llama_model* model, const std::string& override_template = "");
    ~ChatFormat();

    bool supports_tools() const;
    std::string prepare(const std::string& messages, const std::string& tools, bool think = true);
    bool prepared(const std::string& prompt) const;
    common_sampler* start(const SamplingOptions& options, int max_tokens = 0);
    void append(const std::string& piece, llama_token token);
    void append_text(const std::string& text);
    bool stopped() const;
    std::string reply(bool partial) const;

private:
    struct State;
    explicit ChatFormat(std::unique_ptr<State> state);
    std::unique_ptr<State> state_;
};
