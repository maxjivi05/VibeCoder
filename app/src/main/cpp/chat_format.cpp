#include "chat_format.h"

#include "chat.h"
#include "common.h"
#include "json.h"
#include "sampling.h"

#include <algorithm>
#include <stdexcept>

struct ChatFormat::State {
    const llama_model* model = nullptr;
    const llama_vocab* vocab = nullptr;
    common_chat_templates_ptr templates;
    bool tools = false;
    bool thinks = true;
    std::string prompt;
    common_chat_params params;
    common_chat_parser_params parser;
    common_chat_input output;
};

namespace {

bool thinks_by_default(const common_chat_templates* templates, const std::string& bos, const std::string& eos) {
    common_chat_templates_inputs inputs;
    common_chat_msg message;
    message.role = "user";
    message.content = "hi";
    inputs.messages = {message};
    inputs.enable_thinking = false;
    const std::string off = common_chat_templates_apply(templates, inputs).prompt.str();
    inputs.enable_thinking = true;
    if (common_chat_templates_apply(templates, inputs).prompt.str() == off) return true;

    common_chat_template source(common_chat_templates_source(templates), bos, eos);
    jinja::context context(source.source());
    common_json values = common_json::object();
    common_json user = common_json::object();
    user["role"] = "user";
    user["content"] = "hi";
    values["messages"] = common_json::array();
    values["messages"].push_back(user);
    values["bos_token"] = bos;
    values["eos_token"] = eos;
    values["add_generation_prompt"] = true;
    jinja::global_from_json(context, values, false);
    jinja::runtime runtime(context);
    const auto parts = jinja::runtime::gather_string_parts(runtime.execute(source.prog));
    std::string shown;
    for (const auto& part : parts->val_str.parts) shown += part.val;
    return shown.size() < off.size() || shown.compare(shown.size() - off.size(), off.size(), off) != 0;
}

std::string special(const llama_vocab* vocab, llama_token token) {
    return token == LLAMA_TOKEN_NULL ? std::string() : common_token_to_piece(vocab, token, true);
}

}

ChatFormat::ChatFormat(std::unique_ptr<State> state) : state_(std::move(state)) {}
ChatFormat::~ChatFormat() = default;

std::unique_ptr<ChatFormat> ChatFormat::create(const llama_model* model, const std::string& override_template) {
    try {
        auto state = std::make_unique<State>();
        state->model = model;
        state->vocab = model ? llama_model_get_vocab(model) : nullptr;
        state->templates = common_chat_templates_init(model, override_template);
        if (!common_chat_templates_was_explicit(state->templates.get())) return nullptr;
        const auto caps = common_chat_templates_get_caps(state->templates.get());
        state->tools = caps.at("supports_tools").get<bool>() && caps.at("supports_tool_calls").get<bool>();
        try {
            const std::string bos = state->vocab ? special(state->vocab, llama_vocab_bos(state->vocab)) : "";
            const std::string eos = state->vocab ? special(state->vocab, llama_vocab_eos(state->vocab)) : "";
            state->thinks = thinks_by_default(state->templates.get(), bos, eos);
        } catch (const std::exception&) {
            state->thinks = true;
        }
        return std::unique_ptr<ChatFormat>(new ChatFormat(std::move(state)));
    } catch (const std::exception&) {
        return nullptr;
    }
}

bool ChatFormat::supports_tools() const { return state_->tools; }

std::string ChatFormat::prepare(const std::string& messages, const std::string& tools, bool think) {
    state_->prompt.clear();
    common_chat_templates_inputs inputs;
    inputs.messages = common_chat_msgs_parse_oaicompat(common_json::parse(messages));
    if (!tools.empty()) inputs.tools = common_chat_tools_parse_oaicompat(common_json::parse(tools));
    inputs.reasoning_format = COMMON_REASONING_FORMAT_AUTO;
    inputs.enable_thinking = state_->thinks && think;
    inputs.parallel_tool_calls = false;
    state_->params = common_chat_templates_apply(state_->templates.get(), inputs);
    state_->prompt = state_->params.prompt.str();
    return state_->prompt;
}

bool ChatFormat::prepared(const std::string& prompt) const {
    return !state_->prompt.empty() && state_->prompt == prompt;
}

common_sampler* ChatFormat::start(const SamplingOptions& options, int max_tokens) {
    const common_chat_params& params = state_->params;
    state_->output = common_chat_input();
    state_->parser = common_chat_parser_params(params);
    state_->parser.parser = params.parser;
    if (!state_->vocab) return nullptr;
    state_->parser.generation_prompt = common_chat_input_tokenize(state_->vocab, params.generation_prompt);

    common_params_sampling sampling;
    sampling.temp = options.temp;
    sampling.top_p = options.top_p;
    sampling.top_k = options.top_k;
    sampling.min_p = 0.0f;
    sampling.penalty_repeat = 1.05f;
    sampling.generation_prompt = params.generation_prompt;
    if (!params.grammar.empty()) {
        sampling.grammar = {COMMON_GRAMMAR_TYPE_TOOL_CALLS, params.grammar};
        sampling.grammar_lazy = params.grammar_lazy;
        common_sampling_add_preserved_tokens(sampling, state_->vocab, params.preserved_tokens);
        common_sampling_add_grammar_triggers(sampling, state_->vocab, params.grammar_triggers);
    }
    if (!params.thinking_start_tag.empty() && !params.thinking_end_tags.empty()) {
        sampling.reasoning_budget_start = common_tokenize(state_->vocab, params.thinking_start_tag, false, true);
        for (const auto& tag : params.thinking_end_tags) {
            sampling.reasoning_budget_end.push_back(common_tokenize(state_->vocab, tag, false, true));
        }
        sampling.reasoning_budget_forced = sampling.reasoning_budget_end.front();
        if (max_tokens > 0) sampling.reasoning_budget_tokens = max_tokens / 2;
    }
    return common_sampler_init(state_->model, sampling);
}

void ChatFormat::append(const std::string& piece, llama_token token) { state_->output.append(piece, token); }

void ChatFormat::append_text(const std::string& text) { state_->output.append(common_chat_input(text)); }

bool ChatFormat::stopped() const {
    const std::string& text = state_->output.text;
    return std::any_of(state_->params.additional_stops.begin(), state_->params.additional_stops.end(), [&](const std::string& stop) {
        return text.size() >= stop.size() && text.compare(text.size() - stop.size(), stop.size(), stop) == 0;
    });
}

std::string ChatFormat::reply(bool partial) const {
    const common_chat_msg message = common_chat_parse(state_->output, partial, state_->parser);
    common_json calls = common_json::array();
    for (const auto& call : message.tool_calls) {
        common_json item = common_json::object();
        item["name"] = call.name;
        item["arguments"] = call.arguments;
        calls.push_back(item);
    }
    common_json reply = common_json::object();
    reply["content"] = message.content;
    reply["thinking"] = message.reasoning_content;
    reply["calls"] = calls;
    return reply.dump_safe();
}
